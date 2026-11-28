package com.highwayscan.utils;

import com.highwayscan.HighwayScanAddon;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.function.Predicate;

/**
 * A block put in the way of a shot that is about to arrive, and a pause while it is in the air.
 *
 * Written for the regear -- a minute of standing at a chest with an inventory open, the one part
 * of a run that cannot dodge. The caller says what it will not have a block put on (the chest, the
 * placed box) and what in its hotbar may not be used as a shield (a shulker box).
 *
 * The block is put down the air-place way (see {@link #airPlace}), so the spot in the shot's path
 * needs no neighbour to be placed against: it may hang in the air between the account and the shot.
 */
public final class ProjectileShield {
    public static final int SHIELD_REACH = 3;
    public static final int SHIELD_INTERVAL_TICKS = 10;

    private final String who;
    private final ChatLog chat;
    private int lastShieldAt = -100;

    /** who names the caller in the messages; the warning goes out through the caller's chat switches. */
    public ProjectileShield(String who, ChatLog chat) {
        this.who = who;
        this.chat = chat;
    }

    public void reset() {
        lastShieldAt = -100;
    }

    /**
     * True while a shot is on its way to the account, which is the caller's cue to hold its tick.
     * Puts a block in the way when there is a spot and a block for it, at most once every
     * SHIELD_INTERVAL_TICKS.
     */
    public boolean hold(int tick, double range, double miss, Predicate<BlockPos> keepClear, Predicate<ItemStack> goodBlock) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return false;

        ProjectileEntity shot = incoming(mc, range, miss);
        if (shot == null) return false;

        if (tick - lastShieldAt < SHIELD_INTERVAL_TICKS) return true;

        BlockPos where = spot(mc, shot, keepClear);
        if (where == null) return true;

        FindItemResult block = InvUtils.findInHotbar(goodBlock);
        if (!block.found()) return true;

        String what = shot.getType().getName().getString();
        chat.important(who + ": " + what + " incoming -- blocking at " + where.toShortString());
        HighwayScanAddon.LOG.info("{}: {} incoming from {} -- blocking at {}", who, what, shot.getBlockPos().toShortString(), where.toShortString());

        airPlace(mc, where, block);
        lastShieldAt = tick;
        return true;
    }

    /**
     * Places a block at a spot the way the old AutoPortal did, which the anticheat on the highway
     * servers lets through where an ordinary placement into the air is refused: the block is
     * selected in the hotbar, swapped into the offhand with a packet, placed from the offhand
     * against the spot itself (the hit on the face that looks at the account, so no neighbour is
     * needed), swapped back with a second packet, and the main hand swung as for any placement.
     * The account is turned towards the spot first; the sequence runs once the rotation has been
     * sent.
     */
    public static void airPlace(MinecraftClient mc, BlockPos where, FindItemResult block) {
        Vec3d center = Vec3d.ofCenter(where);
        Direction face = Direction.getFacing(mc.player.getEyePos().subtract(center));
        BlockHitResult hit = new BlockHitResult(center, face, where, false);

        InvUtils.swap(block.slot(), true);

        Rotations.rotate(Rotations.getYaw(center), Rotations.getPitch(center), 50, () -> {
            if (mc.player == null || mc.world == null) return;

            mc.player.networkHandler.sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            //the sequence number the game gives every block interaction, by the vanilla client's own
            //method (opened up by the access widener)
            mc.interactionManager.sendSequencedPacket(mc.world, sequence -> new PlayerInteractBlockC2SPacket(Hand.OFF_HAND, hit, sequence));
            mc.player.networkHandler.sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            mc.player.swingHand(Hand.MAIN_HAND);

            InvUtils.swapBack();
        });
    }

    /** Anything in the air that is going to arrive, or null. */
    public static ProjectileEntity incoming(MinecraftClient mc, double range, double miss) {
        Vec3d at = mc.player.getEntityPos().add(0, mc.player.getHeight() / 2, 0);

        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof ProjectileEntity shot)) continue;
            if (shot.getOwner() == mc.player) continue;

            Vec3d velocity = shot.getVelocity();
            if (velocity.lengthSquared() < 0.01) continue;

            Vec3d toPlayer = at.subtract(shot.getEntityPos());
            if (toPlayer.length() > range) continue;

            double along = toPlayer.dotProduct(velocity);
            if (along <= 0) continue;

            Vec3d nearest = shot.getEntityPos().add(velocity.multiply(along / velocity.lengthSquared()));
            if (nearest.distanceTo(at) > miss) continue;

            return shot;
        }

        return null;
    }

    //the first place in the shot's way, a block or so out from the account, that a block can go
    public static BlockPos spot(MinecraftClient mc, ProjectileEntity shot, Predicate<BlockPos> keepClear) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d towards = shot.getEntityPos().subtract(eye);
        if (towards.lengthSquared() < 1) return null;
        towards = towards.normalize();

        for (int i = 1; i <= SHIELD_REACH; i++) {
            BlockPos at = BlockPos.ofFloored(eye.add(towards.multiply(i)));
            if (at.equals(mc.player.getBlockPos()) || at.equals(mc.player.getBlockPos().up())) continue;
            if (keepClear.test(at)) continue;
            if (!BlockUtils.canPlace(at, true)) continue;
            return at;
        }

        return null;
    }

    /** Any block the hotbar has -- but never a shulker box, which is the account's own stock. */
    public static boolean notAShulker(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return false;
        return !(item.getBlock() instanceof ShulkerBoxBlock);
    }
}
