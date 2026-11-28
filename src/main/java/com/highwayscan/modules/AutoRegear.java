package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.pathing.Pathing;
import com.highwayscan.modules.elytrafly.AddonElytraFly;
import com.highwayscan.utils.ProjectileShield;
import meteordevelopment.meteorclient.events.packets.InventoryEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.KillAura;
import meteordevelopment.meteorclient.systems.modules.misc.AutoReconnect;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.mob.ZombifiedPiglinEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.s2c.common.DisconnectS2CPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.CloseScreenS2CPacket;
import net.minecraft.network.packet.s2c.play.OpenScreenS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Regears the account from its ender chest: brakes and lands, places the ender chest beside it,
 * takes a shulker box of supplies out, places the box above its head, swaps the whole inventory with
 * the box's contents, mines the box, picks it up and puts it back into the ender chest, and hands the
 * account back to the hunt.
 *
 * What the account has to carry is this module's business alone: the items of regear-items, and food
 * with regear-food. A regear is due when one of them is missing from the inventory, the armour and
 * the offhand, or every copy of it is worn down to min-item-durability. Any colour of shulker box is
 * taken except the ones listed in excluded-shulkers: the first one that holds everything the regear
 * is looking for -- what the account is short of, or everything it has to carry -- else the one
 * holding the most of it. With swap-elytra a worn elytra is swapped for a fresh one from the inventory.
 * Once a regear is over the hotbar is put back the way the account had it: each regear item, and food,
 * goes to the hotbar slot it lived in before it ran out.
 *
 * Monsters within mob-pause-radius pause the regear -- a zombified piglin or an enderman only once it
 * has turned on something, since both are passive until provoked: kill aura goes on, and once they
 * are gone it goes off again and the regear carries on where it left off -- back to the box or the
 * chest, which is reopened, and on from the inventory slot it had got to.
 */
public class AutoRegear extends Module {
    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();
    private final SettingGroup sgMobs = this.settings.createGroup("Mobs");
    private final SettingGroup sgProjectiles = this.settings.createGroup("Projectiles");

    // General

    private final Setting<List<Item>> excludedShulkers = sgGeneral.add(new ItemListSetting.Builder()
        .name("excluded-shulkers")
        .description("Shulker boxes that are never taken out of the ender chest. Every other shulker box colour is a candidate.")
        .filter(item -> item instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock)
        .build()
    );

    public final Setting<List<Item>> regearItems = sgGeneral.add(new ItemListSetting.Builder()
        .name("regear-items")
        .description("What the account has to carry. A regear starts when one of these is missing from the inventory, the armour and the offhand, or when every one of it the account has is worn down to min-item-durability. The first allowed shulker box holding what is missing is taken.")
        .defaultValue(Items.ELYTRA, Items.DIAMOND_PICKAXE, Items.ENCHANTED_GOLDEN_APPLE, Items.ENDER_CHEST, Items.TOTEM_OF_UNDYING)
        .build()
    );

    public final Setting<Boolean> regearFood = sgGeneral.add(new BoolSetting.Builder()
        .name("regear-food")
        .description("Food is something to carry too: a regear starts when there is no food at all in the inventory, and any food item in a shulker box counts towards it.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> gapplesAreFood = sgGeneral.add(new BoolSetting.Builder()
        .name("gapples-are-food")
        .description("Whether enchanted golden apples count as food for regear-food. Off, they are left out: having only gapples to eat is being out of food.")
        .defaultValue(true)
        .visible(regearFood::get)
        .build()
    );

    public final Setting<Integer> minItemDurability = sgGeneral.add(new IntSetting.Builder()
        .name("min-item-durability")
        .description("A damageable regear item with at most this much durability left is worn out, the elytra included: a worn elytra is swapped (swap-elytra), and an item the account only has worn copies of is regeared for.")
        .defaultValue(11)
        .min(1)
        .sliderRange(1, 25)
        .build()
    );

    public final Setting<Boolean> swapElytra = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-elytra")
        .description("Swap a worn elytra for a fresh one from the inventory, held and used. Nothing more: which box is taken is the regear-items list's business.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> replenishHotbar = sgGeneral.add(new BoolSetting.Builder()
        .name("replenish-hotbar")
        .description("Keep every regear item but the totem and the elytra in the hotbar, and food before them with replenish-food: one missing from the hotbar that the account carries elsewhere in the inventory is moved into it -- to the slot it lived in, else an empty slot, else one holding nothing the account has to carry -- as upkeep, before anything counts as a shortage.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> replenishFood = sgGeneral.add(new BoolSetting.Builder()
        .name("replenish-food")
        .description("Food is kept in the hotbar too, considered before the regear items. Food is what regear-food counts: any food item, enchanted golden apples only with gapples-are-food.")
        .defaultValue(true)
        .visible(() -> replenishHotbar.get() && regearFood.get())
        .build()
    );

    public final Setting<Boolean> forceReplenish = sgGeneral.add(new BoolSetting.Builder()
        .name("force-replenish")
        .description("With every hotbar slot holding something the account has to carry, food or a regear item still gets one: a slot held by anything not entitled to one is taken over, and what was there goes where the item came from. Entitled are food, with replenish-food, and then the list's first regear items, the totem and the elytra aside, as many as the hotbar holds.")
        .defaultValue(true)
        .visible(replenishHotbar::get)
        .build()
    );

    private final Setting<List<Item>> junkItems = sgGeneral.add(new ItemListSetting.Builder()
        .name("junk-items")
        .description("What may be thrown out to make room for the mined shulker box when the inventory is full: one stack of these goes and the box takes its slot. A regear item or food is never thrown, listed or not. Nothing to throw, or a box that still does not come in, logs off.")
        .defaultValue(Items.NETHERRACK, Items.SOUL_SAND, Items.SOUL_SOIL, Items.BASALT, Items.SMOOTH_BASALT, Items.BLACKSTONE,
            Items.MAGMA_BLOCK, Items.GRAVEL, Items.NETHER_BRICKS, Items.NETHER_QUARTZ_ORE, Items.NETHER_GOLD_ORE,
            Items.CRIMSON_NYLIUM, Items.WARPED_NYLIUM, Items.NETHER_WART_BLOCK, Items.WARPED_WART_BLOCK, Items.SHROOMLIGHT,
            Items.BONE_BLOCK, Items.GLOWSTONE, Items.CRIMSON_STEM, Items.WARPED_STEM, Items.CRIMSON_ROOTS, Items.WARPED_ROOTS,
            Items.CRIMSON_FUNGUS, Items.WARPED_FUNGUS, Items.WEEPING_VINES, Items.TWISTING_VINES, Items.NETHER_SPROUTS,
            Items.QUARTZ, Items.GOLD_NUGGET, Items.ROTTEN_FLESH, Items.COBBLESTONE, Items.STONE, Items.DIRT)
        .build()
    );

    private final Setting<Integer> tickDelay = sgGeneral.add(new IntSetting.Builder()
        .name("tick-delay")
        .description("Ticks between two steps.")
        .defaultValue(5)
        .sliderRange(1, 10)
        .min(1)
        .build()
    );

    private final Setting<Integer> exchangeInventoryTickDelay = sgGeneral.add(new IntSetting.Builder()
        .name("exchange-inventory-tick-delay")
        .description("Ticks between two inventory clicks while the inventory is swapped with the box.")
        .defaultValue(2)
        .sliderRange(1, 10)
        .min(1)
        .build()
    );

    private final Setting<Integer> swapHotbarSlot = sgGeneral.add(new IntSetting.Builder()
        .name("swap-hotbar-slot")
        .description("Hotbar slot used as scratch space when swapping the inventory with a shulker. Vanilla's swap action always goes via the hotbar, so one slot has to be borrowed; it holds nothing of its own by the end of each swap.")
        .defaultValue(8)
        .sliderRange(0, 8)
        .build()
    );

    private final Setting<Double> maxPing = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-ping")
        .description("Pause the steps while the server has not ticked for this many seconds.")
        .defaultValue(1000)
        .min(0)
        .sliderRange(0, 10)
        .build()
    );


    // Mobs

    private final Setting<Boolean> pauseForMobs = sgMobs.add(new BoolSetting.Builder()
        .name("pause-for-mobs")
        .description("Pause the regear and switch kill aura on while monsters are within mob-pause-radius -- a zombified piglin or an enderman only once it has turned aggressive; switch it off and carry on where it left off once they are gone.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> mobPauseRadius = sgMobs.add(new DoubleSetting.Builder()
        .name("mob-pause-radius")
        .description("How near, in blocks, a monster has to come to pause the regear.")
        .defaultValue(3)
        .min(1)
        .sliderRange(1, 10)
        .visible(pauseForMobs::get)
        .build()
    );

    // Projectiles

    private final Setting<Boolean> blockProjectiles = sgProjectiles.add(new BoolSetting.Builder()
        .name("block-projectiles")
        .description("Hold the regear while anything is in the air on its way to the account, and put a block in its way.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> projectileRange = sgProjectiles.add(new DoubleSetting.Builder()
        .name("projectile-range")
        .description("How far away a shot still counts, in blocks.")
        .defaultValue(24)
        .min(4)
        .sliderMax(64)
        .visible(blockProjectiles::get)
        .build()
    );

    private final Setting<Double> projectileMiss = sgProjectiles.add(new DoubleSetting.Builder()
        .name("projectile-miss")
        .description("How near a shot has to pass the account to count as aimed at it, in blocks.")
        .defaultValue(1.5)
        .min(0.5)
        .sliderMax(8)
        .visible(blockProjectiles::get)
        .build()
    );

    private final ChatLog chat = ChatLog.both(this);

    public AutoRegear() {
        super(HighwayScanAddon.CATEGORY, "auto-regear", "Regears the account's supplies from a shulker box in its ender chest.");
    }

    //--- state ---------------------------------------------------------------------------------------------

    private int currentStep = 0;
    public boolean currentlyRegearing = false;

    /** Something the account has to carry: its name, the item it is (null for food), and what in a stack is a usable copy of it. */
    public record Need(String name, Item item, Predicate<ItemStack> matches) {}

    //the name of the food need
    private static final String FOOD = "food";

    /**
     * What this regear is for: the needs the account is short of when it starts -- what a box has
     * to hold -- or, short of nothing in particular, everything it has to carry.
     */
    private final List<Need> lookingFor = new ArrayList<>();

    private final ProjectileShield shield = new ProjectileShield("Regear", chat);

    //with nowhere within two blocks to put the box above the account, how far around to look for
    //somewhere to stand under such a spot; and the crouching for a container that will not open
    private static final int SHULKER_WALK_RADIUS = 8;
    private static final int CROUCH_AFTER_REQUESTS = 2;
    private static final int CROUCH_COUNT = 3;

    //how near the eyes have to get to a chest or a box to use it
    private static final double USE_REACH = 4.0;

    private int tickCounter = 0;
    private int waitTicks = 0;
    private boolean exchangingInventory = false;

    private BlockPos echestPos;
    private BlockPos shulkerPos;

    //whether the elytra fly module was on when the regear began, so it comes back on after
    private boolean eflyWasActive = false;

    @Override
    public void onActivate() {
        if (!Pathing.require(this, chat)) return;

        AddonElytraFly efly = Modules.get().get(AddonElytraFly.class);
        eflyWasActive = efly != null && efly.isActive();
        if (eflyWasActive) efly.toggle();

        lookingFor.clear();
        lookingFor.addAll(missingNeeds());
        if (lookingFor.isEmpty()) lookingFor.addAll(needs());

        noteHotbar();
        restoreMoves = 0;

        currentStep = 0;
        tickCounter = 0;
        waitTicks = 0;
        currentlyRegearing = true;
        exchangingInventory = false;
        echestPos = null;
        shulkerPos = null;
        shulkerSpot = null;
        standSpot = null;
        standWalkStartedAt = -1;
        miningAbove = null;
        digFromY = Integer.MIN_VALUE;
        clearingSince = -1;
        wayCleared = false;
        shield.reset();

        openRequestedAt = -1;
        openRequests = 0;
        staleSyncId = -1;
        filledSyncId = -1;
        aimedAt = null;
        crouchTicksLeft = 0;
        crouchedAfter = -1;

        foundShulkerIndex = -1;
        takeShulkerProgress = -1;
        takenFromChestSlot = -1;
        regearFromShulkProgress = -1;
        regearFromShulkSlot = 0;
        shulkerItemsBefore = -1;
        shulkerMissingSince = -1;
        pickupStartedAt = -1;
        breakStartedAt = -1;
        thrownOutAt = -1;
        walkingTo = null;
        walkRequestedAt = -1;
        perchSaid = null;
        capSaid = null;

        pausedForMobs = false;
        killAuraByUs = false;

        if (mc.player != null) {
            setPressed(mc.options.jumpKey, false);
            setPressed(mc.options.forwardKey, false);
            setPressed(mc.options.attackKey, false);
            setPressed(mc.options.sneakKey, false);
        }
    }

    @Override
    public void onDeactivate() {
        currentlyRegearing = false;
        lookingFor.clear();
        stopWalking();

        KillAura killAura = Modules.get().get(KillAura.class);
        if (killAuraByUs && killAura != null && killAura.isActive()) killAura.toggle();
        killAuraByUs = false;
        pausedForMobs = false;

        if (mc.player != null) setPressed(mc.options.sneakKey, false);
    }

    //--- shulker boxes and elytras -----------------------------------------------------------------------------

    private boolean allowedShulkerItem(Item item) {
        return item instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock
            && !excludedShulkers.get().contains(item);
    }

    private boolean allowedShulkerBlock(Block block) {
        return block instanceof ShulkerBoxBlock && !excludedShulkers.get().contains(block.asItem());
    }

    /** Whether a damageable stack has at most min-item-durability left. */
    public boolean wornOut(ItemStack stack) {
        return stack.isDamageable() && stack.getMaxDamage() - stack.getDamage() <= minItemDurability.get();
    }

    /** Whether a stack is an elytra with more than min-item-durability left. */
    public boolean freshElytra(ItemStack stack) {
        return stack.getItem() == Items.ELYTRA && !wornOut(stack);
    }

    /** Whether a stack is food for regear-food: anything edible, enchanted golden apples only with gapples-are-food. */
    private boolean isFood(ItemStack stack) {
        if (!stack.contains(DataComponentTypes.FOOD)) return false;
        return gapplesAreFood.get() || stack.getItem() != Items.ENCHANTED_GOLDEN_APPLE;
    }

    /**
     * Everything the account has to carry: each item of regear-items -- a usable copy is one not
     * worn down to min-item-durability -- and, with regear-food, food of any kind.
     */
    public List<Need> needs() {
        List<Need> needs = new ArrayList<>();
        for (Item item : regearItems.get()) {
            needs.add(new Need(item.getName().getString(), item, stack -> stack.getItem() == item && !wornOut(stack)));
        }
        if (regearFood.get()) needs.add(new Need(FOOD, null, this::isFood));
        return needs;
    }

    /**
     * The needs the account is short of: nothing in the inventory, the armour or the offhand is a
     * usable copy -- the item is not there at all, or every one of it is worn out.
     */
    public List<Need> missingNeeds() {
        List<Need> missing = new ArrayList<>();
        if (mc.player == null) return missing;

        for (Need need : needs()) {
            boolean held = false;
            for (int i = 0; i < mc.player.getInventory().size() && !held; i++) {
                ItemStack stack = mc.player.getInventory().getStack(i);
                held = !stack.isEmpty() && need.matches().test(stack);
            }
            if (!held) missing.add(need);
        }

        return missing;
    }

    /**
     * Swaps the worn elytra for a fresh one out of the main inventory: the fresh one is moved into
     * hotbar slot 1, held and used, which equips it and puts the worn one into the hand slot. True
     * when a swap was made.
     */
    public boolean swapInFreshElytra() {
        if (mc.player == null) return false;

        for (int i = 9; i < 36; i++) {
            if (!freshElytra(mc.player.getInventory().getStack(i))) continue;

            InvUtils.move().from(i).toHotbar(1);
            InvUtils.swap(1, true);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            InvUtils.swapBack();
            return true;
        }

        return false;
    }

    //down first: the glide ends and the account lands before anything is placed
    private boolean regearStep0() {
        if (mc.player.isOnGround()) {
            currentStep = 1;
            return true;
        }

        if (mc.player.isGliding()) mc.player.stopGliding();
        return false;
    }

    //--- placing blocks ------------------------------------------------------------------------------------------

    //air, lava and water make way for a block
    private boolean treatedAsAir(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return state.isAir() || state.isOf(Blocks.LAVA) || state.isOf(Blocks.WATER);
    }

    private boolean solid(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return !state.getCollisionShape(mc.world, pos).isEmpty() && state.getFluidState().isEmpty();
    }

    //whether a block can go here: replaceable, nothing standing in it, and a neighbour to place it against
    private boolean placeable(BlockPos pos) {
        return BlockUtils.canPlace(pos, true) && BlockUtils.getPlaceSide(pos) != null;
    }

    /**
     * Whether a shulker box put here could be opened. The box faces away from the block it is placed
     * against -- the neighbour Meteor picks -- and its lid needs the block on that side free: placed
     * against the block above it opens downwards, into the head space; against a tunnel wall it
     * would open into the opposite wall and stay shut.
     */
    private boolean opensWhenPlaced(BlockPos pos) {
        Direction against = BlockUtils.getPlaceSide(pos);
        return against != null && !solid(pos.offset(against.getOpposite()));
    }

    private boolean shulkerPlaceable(BlockPos pos) {
        return placeable(pos) && opensWhenPlaced(pos);
    }

    private boolean inReach(BlockPos pos) {
        return mc.player.canInteractWithBlockAt(pos, 1);
    }

    /** A spot on the floor beside the account for a block: replaceable, with something solid under it, in reach. */
    private BlockPos findFloorSpotBeside() {
        BlockPos feet = mc.player.getBlockPos();
        int[][] around = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}, {2, 0}, {-2, 0}, {0, 2}, {0, -2}};

        for (int[] d : around) {
            for (int dy = 0; dy >= -1; dy--) {
                BlockPos pos = feet.add(d[0], dy, d[1]);
                if (!treatedAsAir(pos) && !mc.world.getBlockState(pos).isReplaceable()) continue;
                if (!solid(pos.down())) continue;
                if (!placeable(pos) || !inReach(pos)) continue;
                return pos;
            }
        }

        return null;
    }

    /**
     * A spot above the account's head for the shulker box, within two blocks horizontally: two or
     * three blocks over the feet, with something to place it against, room for its lid, and in
     * reach. The mined box then drops onto the account.
     */
    private BlockPos findShulkerSpotAbove() {
        BlockPos feet = mc.player.getBlockPos();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;

        for (int dy = 2; dy <= 3; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = feet.add(dx, dy, dz);
                    if (!shulkerPlaceable(pos) || !inReach(pos)) continue;

                    double score = Math.hypot(dx, dz) + (dy - 2) * 0.5;
                    if (score < bestScore) {
                        bestScore = score;
                        best = pos;
                    }
                }
            }
        }

        return best;
    }

    //whether a block could be placed here by somebody standing under it: replaceable, with a neighbour to place against
    private boolean placeableFromBelow(BlockPos pos) {
        return mc.world.getBlockState(pos).isReplaceable() && BlockUtils.getPlaceSide(pos) != null;
    }

    private boolean standable(BlockPos pos) {
        return solid(pos.down()) && !solid(pos) && !solid(pos.up()) && mc.world.getBlockState(pos).getFluidState().isEmpty();
    }

    /** The nearest spot within radius the account could stand on with a placeable spot two or three blocks over it. */
    private BlockPos findStandSpotForShulker(int radius) {
        BlockPos feet = mc.player.getBlockPos();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos stand = feet.add(dx, dy, dz);
                    if (!standable(stand)) continue;
                    if (!placeableFromBelow(stand.up(2)) && !placeableFromBelow(stand.up(3))) continue;

                    double dist = Math.hypot(dx, dz) + Math.abs(dy) * 2;
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = stand;
                    }
                }
            }
        }

        return best;
    }

    /** Puts an item from anywhere in the inventory into hotbar slot `hotbar` and places it at pos. */
    /** Places the first such item at the spot: one off the hotbar is moved into a hotbar slot holding nothing the account has to carry first. */
    private boolean placeItemAt(BlockPos pos, java.util.function.Predicate<ItemStack> item) {
        FindItemResult found = InvUtils.find(item);
        if (!found.found()) return false;

        int slot = found.slot();
        if (!found.isHotbar()) {
            slot = spareHotbarSlot();
            InvUtils.move().from(found.slot()).toHotbar(slot);
        }

        return BlockUtils.place(pos, new FindItemResult(slot, 1), true, 50, true, true, true);
    }

    /** A hotbar slot for the regear to put something in: an empty one, else one holding nothing the account has to carry, else the last. */
    private int spareHotbarSlot() {
        List<Need> needs = needs();
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return i;
        }
        for (int i = 0; i < 9; i++) {
            if (!holdsNeed(mc.player.getInventory().getStack(i), needs)) return i;
        }
        return 8;
    }

    /** The hotbar slot holding a shulker box the regear may use, or -1. */
    private int hotbarBoxSlot() {
        for (int i = 0; i < 9; i++) {
            if (allowedShulkerItem(mc.player.getInventory().getStack(i).getItem())) return i;
        }
        return -1;
    }

    //--- step 1: the ender chest beside the account ---------------------------------------------------------------

    private boolean regearStep1() {
        if (!InvUtils.find(Items.ENDER_CHEST).found()) {
            disconnect("Regear: no ender chest found");
            return false;
        }

        BlockPos spot = findFloorSpotBeside();

        if (spot == null) {
            chat.important("Regear: nowhere beside the account to put the ender chest -- giving up this regear");
            giveUp();
            return false;
        }

        if (!placeItemAt(spot, stack -> stack.getItem() == Items.ENDER_CHEST)) {
            chat.important("Regear: the ender chest could not be placed at " + spot.toShortString() + " -- giving up this regear");
            giveUp();
            return false;
        }

        echestPos = spot;
        currentStep = 2;
        echestPlaceDelay = 0;
        return true;
    }

    //a regear that cannot even begin: the module goes off and the hunt gets the account back
    private void giveUp() {
        currentlyRegearing = false;
        HighwayScan hunt = Modules.get().get(HighwayScan.class);
        if (hunt != null && hunt.isActive()) hunt.regearFinished();
        this.toggle();
    }

    //--- step 2: open the ender chest ------------------------------------------------------------------------------

    private int echestPlaceDelay = 0;

    private boolean regearStep2() {
        if (echestPos == null) {
            currentStep = 1;
            return false;
        }

        if (!inReach(echestPos)) {
            walkTo(echestPos, new Pathing.WithinReach(echestPos, USE_REACH), "the ender chest");
            return false;
        }

        stopWalking();

        //faced while the chest settles, so the rotation is at the server before the click
        aimAt(echestPos);

        if (echestPlaceDelay <= 3) {
            echestPlaceDelay++;
            return false;
        }

        requestOpen(echestPos, "ender chest");
        currentStep = 3;
        echestPlaceDelay = 0;
        return true;
    }

    //--- opening a container ---------------------------------------------------------------------------------------

    private static final int OPEN_TIMEOUT_TICKS = 60;
    private static final int MAX_OPEN_REQUESTS = 5;

    private int openRequestedAt = -1;
    private int openRequests = 0;
    private int staleSyncId = -1;
    private int filledSyncId = -1;
    private BlockPos aimedAt = null;

    private boolean containerOpen() {
        return mc.player != null && mc.player.currentScreenHandler != mc.player.playerScreenHandler;
    }

    /** Whether the container asked for is open and its contents are in. */
    private boolean containerReady() {
        ScreenHandler handler = mc.player.currentScreenHandler;
        return handler != mc.player.playerScreenHandler && handler.syncId != staleSyncId && handler.syncId == filledSyncId;
    }

    /**
     * For the steps that work inside a container: true while it is ready. Otherwise the request is
     * waited on, then made again from openStep, and after MAX_OPEN_REQUESTS unanswered ones the regear
     * gives up.
     */
    private boolean containerOrRetry(int openStep, String what) {
        if (containerReady()) {
            openRequestedAt = -1;
            openRequests = 0;
            crouchedAfter = -1;
            return true;
        }

        if (openRequestedAt >= 0 && tickCounter - openRequestedAt < OPEN_TIMEOUT_TICKS) return false;

        if (crouchForUnopenedContainer(what)) return false;

        if (openRequests >= MAX_OPEN_REQUESTS) {
            disconnect("Regear: the server never opened the " + what);
            return false;
        }

        chat.debug("Regear: " + what + " not open, back to step " + openStep);
        currentStep = openStep;
        return false;
    }

    private static final int CROUCH_HALF_TICKS = 4;
    private int crouchTicksLeft = 0;
    private int crouchedAfter = -1;

    private boolean crouching() {
        if (crouchTicksLeft <= 0) return false;

        crouchTicksLeft--;
        boolean down = crouchTicksLeft > 0 && (crouchTicksLeft / CROUCH_HALF_TICKS) % 2 == 1;
        setPressed(mc.options.sneakKey, down);

        return crouchTicksLeft > 0;
    }

    private boolean crouchForUnopenedContainer(String what) {
        if (openRequests < CROUCH_AFTER_REQUESTS) return false;
        if (crouchedAfter == openRequests) return false;

        crouchedAfter = openRequests;
        crouchTicksLeft = CROUCH_COUNT * 2 * CROUCH_HALF_TICKS;

        chat.debug("Regear: the " + what + " is not opening -- crouching " + CROUCH_COUNT + " times before asking again");
        return true;
    }

    private Direction faceTowardsEyes(BlockPos pos) {
        return Direction.getFacing(mc.player.getEyePos().subtract(Vec3d.ofCenter(pos)));
    }

    private static Vec3d faceCentre(BlockPos pos, Direction face) {
        return Vec3d.ofCenter(pos).add(Vec3d.of(face.getVector()).multiply(0.5));
    }

    private void aimAt(BlockPos pos) {
        Vec3d hit = faceCentre(pos, faceTowardsEyes(pos));

        double dx = hit.x - mc.player.getX();
        double dz = hit.z - mc.player.getZ();
        if (dx * dx + dz * dz > 0.0025) mc.player.setYaw((float) Rotations.getYaw(hit));

        mc.player.setPitch((float) Rotations.getPitch(hit));
    }

    //turns towards pos on one step and asks for it to be opened on the next
    private boolean aimThenOpen(BlockPos pos, String what) {
        aimAt(pos);

        if (!pos.equals(aimedAt)) {
            aimedAt = pos;
            return false;
        }

        aimedAt = null;
        requestOpen(pos, what);
        return true;
    }

    /** Asks the server to open the container at pos the way a player's client does. */
    private void requestOpen(BlockPos pos, String what) {
        if (!containerOpen()) {
            mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(mc.player.playerScreenHandler.syncId));
        }

        Direction face = faceTowardsEyes(pos);
        Vec3d hit = faceCentre(pos, face);

        staleSyncId = containerOpen() ? mc.player.currentScreenHandler.syncId : -1;
        openRequestedAt = tickCounter;
        openRequests++;

        HighwayScanAddon.LOG.info("Regear: asking to open the {} at {} (request {})", what, pos.toShortString(), openRequests);

        BlockUtils.interact(new BlockHitResult(hit, face, pos, false), Hand.MAIN_HAND, true);
    }

    @EventHandler
    private void onInventory(InventoryEvent event) {
        if (mc.player == null) return;

        int syncId = event.packet.syncId();
        if (syncId != mc.player.playerScreenHandler.syncId && syncId == mc.player.currentScreenHandler.syncId) {
            filledSyncId = syncId;
        }
    }

    @EventHandler
    private void onReceivePacket(PacketEvent.Receive event) {
        if (!currentlyRegearing) return;

        if (event.packet instanceof OpenScreenS2CPacket p) {
            HighwayScanAddon.LOG.info("Regear: server opened container {} ({})", p.getSyncId(), p.getName().getString());
        } else if (event.packet instanceof CloseScreenS2CPacket p) {
            HighwayScanAddon.LOG.info("Regear: server closed container {}", p.getSyncId());
        } else if (event.packet instanceof PlayerPositionLookS2CPacket) {
            HighwayScanAddon.LOG.info("Regear: server moved the player");
        } else if (event.packet instanceof BlockUpdateS2CPacket p && (p.getPos().equals(echestPos) || p.getPos().equals(shulkerPos))) {
            HighwayScanAddon.LOG.info("Regear: block at {} is {}", p.getPos().toShortString(), p.getState());
        }
    }

    //--- step 3: take the shulker box out -------------------------------------------------------------------------

    private int foundShulkerIndex = -1;
    private int takeShulkerProgress = -1;
    private int takenFromChestSlot = -1;    //the ender chest slot the box came out of, for it to go back into

    private boolean inventoryHoldsShulker() {
        for (int i = 0; i < 36; i++) {
            if (allowedShulkerItem(mc.player.getInventory().getStack(i).getItem())) return true;
        }
        return false;
    }

    private boolean regearStep3() {
        //a box already in the inventory -- the last pickup put back after a fight, say -- is placed as it is
        if (takeShulkerProgress == -1 && inventoryHoldsShulker()) {
            currentStep = 4;
            return true;
        }

        if (!Utils.canUpdate() || !containerOrRetry(2, "ender chest")) return false;

        if (takeShulkerProgress == 1) {
            //what the hotbar slot held goes into the box's old chest slot, and comes back out when the box returns
            InvUtils.click().slotId(foundShulkerIndex);
            takenFromChestSlot = foundShulkerIndex;
            takeShulkerProgress = -1;
            foundShulkerIndex = -1;
            currentStep = 4;
            return true;
        }

        if (takeShulkerProgress == 0) {
            //the box into a hotbar slot holding nothing the account has to carry -- the open screen
            //numbers the hotbar from 54
            InvUtils.click().slotId(54 + spareHotbarSlot());
            takeShulkerProgress = 1;
            return false;
        }

        if (foundShulkerIndex >= 0) {
            InvUtils.click().slotId(foundShulkerIndex);
            takeShulkerProgress = 0;
            return false;
        }

        foundShulkerIndex = findShulkerId();

        if (foundShulkerIndex == -1) {
            disconnect("Regear: no shulker box holds " + lookingForNames());
        }

        return false;
    }

    private String lookingForNames() {
        List<String> names = new ArrayList<>();
        for (Need need : lookingFor) names.add(need.name());
        return String.join(", ", names);
    }

    /**
     * The slot of the open ender chest to take a shulker out of, or -1: the first box of an allowed
     * colour that holds everything the regear is looking for -- what the account is short of, or
     * everything it has to carry -- else the one holding the most of it. Worn-out copies do not
     * count; for food, any food item does.
     */
    private int findShulkerId() {
        int bestSlot = -1;
        int bestHeld = 0;

        for (int i = 0; i < 27; i++) {
            if (!containerOpen() || !Utils.canUpdate()) break;
            if (!mc.player.currentScreenHandler.getSlot(i).hasStack()) continue;

            ItemStack box = mc.player.currentScreenHandler.getSlot(i).getStack();
            if (!allowedShulkerItem(box.getItem())) continue;
            if (!Utils.hasItems(box)) continue;

            ItemStack[] contents = new ItemStack[27];
            Utils.getItemsInContainerItem(box, contents);

            int held = heldOf(contents);

            if (held == lookingFor.size()) {
                chat.debug("Regear: taking the shulker box in slot " + i + " -- it holds " + lookingForNames());
                return i;
            }

            if (held > bestHeld) {
                bestHeld = held;
                bestSlot = i;
            }
        }

        if (bestSlot != -1) {
            chat.important("Regear: no shulker box holds all of " + lookingForNames() + " -- taking the one in slot " + bestSlot + ", which holds " + bestHeld + " of " + lookingFor.size());
        }

        return bestSlot;
    }

    /** How many of the needs looked for a box holds a usable copy of. */
    private int heldOf(ItemStack[] contents) {
        int held = 0;
        for (Need need : lookingFor) {
            for (ItemStack stack : contents) {
                if (stack == null || stack.isEmpty() || !need.matches().test(stack)) continue;
                held++;
                break;
            }
        }
        return held;
    }

    //--- step 4: place the shulker box above the account --------------------------------------------------------

    private BlockPos shulkerSpot = null;
    private BlockPos standSpot = null;
    private int standWalkStartedAt = -1;
    private static final int STAND_WALK_TIMEOUT_TICKS = 20 * 20;

    //making room over the head when nothing above takes the box: the block right over the head is
    //mined when it can be; where it is bedrock the floor under the feet is dug out instead, the
    //account drops a block and the box goes into what was its head space. Tried once per regear
    private static final int CLEAR_TICKS = 20 * 20;
    private BlockPos miningAbove = null;          //the block over the head being mined
    private int digFromY = Integer.MIN_VALUE;     //the feet's height before digging down, until the account has dropped
    private int clearingSince = -1;
    private boolean wayCleared = false;           //tried already, done or not: not again this regear

    private boolean isLava(BlockPos pos) {
        return mc.world.getBlockState(pos).isOf(Blocks.LAVA);
    }

    private boolean lavaBeside(BlockPos pos) {
        for (Direction side : Direction.Type.HORIZONTAL) {
            if (isLava(pos.offset(side))) return true;
        }
        return false;
    }

    private String blockName(BlockPos pos) {
        return mc.world.getBlockState(pos).getBlock().getName().getString();
    }

    /** The blocks at height y under the account's feet: the one it stands on, or two or four across a block edge. */
    private List<BlockPos> blocksStoodOn(int y) {
        Box box = mc.player.getBoundingBox().contract(0.01, 0, 0.01);
        List<BlockPos> blocks = new ArrayList<>();

        for (int x = (int) Math.floor(box.minX); x <= (int) Math.floor(box.maxX); x++) {
            for (int z = (int) Math.floor(box.minZ); z <= (int) Math.floor(box.maxZ); z++) {
                blocks.add(new BlockPos(x, y, z));
            }
        }

        return blocks;
    }

    /**
     * Begins making room for the box over the head. The block right above it is mined when it can
     * be and no lava lies about it; where it is bedrock the floor under the feet is dug out instead,
     * given solid ground to land on, no lava beside, and nothing of the feet over an edge. True when
     * a job began, carried on by clearingWay every tick; false with nothing that can be done.
     */
    private boolean startClearing() {
        wayCleared = true;
        BlockPos above = mc.player.getBlockPos().up(2);

        //open above, just nothing to place against: nothing to mine either
        if (!solid(above)) return false;

        if (BlockUtils.canBreak(above) && inReach(above)) {
            if (isLava(above.up()) || lavaBeside(above)) {
                chat.important("Regear: lava lies about the " + blockName(above) + " over my head -- not mining it");
                return false;
            }

            miningAbove = above;
            clearingSince = tickCounter;
            chat.debug("Regear: " + blockName(above) + " right over my head -- mining it to put the box there");
            return true;
        }

        //bedrock, or as good as, over the head: a block down instead
        for (BlockPos floor : blocksStoodOn(mc.player.getBlockY() - 1)) {
            if (!solid(floor)) {
                chat.important("Regear: " + blockName(above) + " over my head and my feet over an edge -- not digging down");
                return false;
            }
            if (!BlockUtils.canBreak(floor)) {
                chat.important("Regear: " + blockName(above) + " over my head and " + blockName(floor) + " under my feet -- no room to be made for the box");
                return false;
            }
            if (!solid(floor.down())) {
                chat.important("Regear: " + blockName(above) + " over my head and nothing under " + floor.toShortString() + " to land on -- not digging down");
                return false;
            }
            if (lavaBeside(floor)) {
                chat.important("Regear: " + blockName(above) + " over my head and lava beside the floor -- not digging down");
                return false;
            }
        }

        digFromY = mc.player.getBlockY();
        clearingSince = tickCounter;
        chat.debug("Regear: " + blockName(above) + " over my head -- digging a block down to put the box in my head's place");
        return true;
    }

    /**
     * Carries the clearing on, every tick as block breaking needs: the block over the head until it
     * is gone, the floor under the feet until the account has dropped and landed. True while at it.
     */
    private boolean clearingWay() {
        if (currentStep != 4) return false;
        if (miningAbove == null && digFromY == Integer.MIN_VALUE) return false;

        if (tickCounter - clearingSince > CLEAR_TICKS) {
            chat.important("Regear: could not make room for the box over my head in " + (CLEAR_TICKS / 20) + " s -- trying elsewhere");
            clearingDone();
            return false;
        }

        BlockPos target;

        if (miningAbove != null) {
            if (!solid(miningAbove)) {
                chat.debug("Regear: the way over my head is clear");
                clearingDone();
                return false;
            }
            target = miningAbove;
        } else {
            if (mc.player.getBlockY() < digFromY) {
                if (!mc.player.isOnGround()) return true;     //on the way down
                chat.debug("Regear: a block down, at " + mc.player.getBlockPos().toShortString() + " -- the box goes over my head here");
                clearingDone();
                return false;
            }

            //whatever still holds the account up, the block nearest under its middle first
            target = null;
            double best = Double.MAX_VALUE;
            for (BlockPos floor : blocksStoodOn(digFromY - 1)) {
                if (!solid(floor)) continue;
                double dist = Vec3d.ofCenter(floor).squaredDistanceTo(mc.player.getX(), floor.getY() + 0.5, mc.player.getZ());
                if (dist < best) {
                    best = dist;
                    target = floor;
                }
            }
            if (target == null) return true;      //nothing solid left under the feet: about to drop
        }

        stopWalking();
        holdFastestTool(mc.world.getBlockState(target));
        aimAt(target);
        BlockUtils.breakBlock(target, true);
        return true;
    }

    private void clearingDone() {
        miningAbove = null;
        digFromY = Integer.MIN_VALUE;
        clearingSince = -1;
        shulkerSpot = null;
        InvUtils.swapBack();
    }

    /** Puts the fastest tool for the block in hand: the hotbar's, else the inventory's best moved into hotbar slot 3. */
    private void holdFastestTool(BlockState state) {
        FindItemResult tool = InvUtils.findFastestTool(state);
        if (tool.found()) {
            InvUtils.swap(tool.slot(), true);
            return;
        }

        int bestSlot = -1;
        float bestSpeed = 1;
        for (int i = 9; i < 36; i++) {
            float speed = mc.player.getInventory().getStack(i).getMiningSpeedMultiplier(state);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = i;
            }
        }
        if (bestSlot < 0) return;

        InvUtils.move().from(bestSlot).toHotbar(3);
        InvUtils.swap(3, true);
    }

    private boolean regearStep4() {
        if (!inventoryHoldsShulker()) {
            chat.debug("Regear: no shulker box in the inventory to place -- back to the ender chest");
            currentStep = 2;
            return false;
        }

        //the chest's screen closed first: nothing is placed through an open inventory
        if (containerOpen()) {
            mc.player.closeHandledScreen();
            return false;
        }

        if (shulkerSpot == null) {
            shulkerSpot = findShulkerSpotAbove();

            //nothing above takes the box: room is made over the head before anything else is tried
            if (shulkerSpot == null && !wayCleared && startClearing()) return false;

            if (shulkerSpot == null) {
                //somewhere to stand under such a spot, within walking distance
                if (standSpot == null) {
                    standSpot = findStandSpotForShulker(SHULKER_WALK_RADIUS);
                    standWalkStartedAt = tickCounter;
                    if (standSpot != null) chat.debug("Regear: nowhere above to put the box -- walking to " + standSpot.toShortString());
                }

                if (standSpot != null) {
                    boolean there = mc.player.getBlockPos().getManhattanDistance(standSpot) <= 1;
                    boolean timedOut = tickCounter - standWalkStartedAt > STAND_WALK_TIMEOUT_TICKS;

                    if (!there && !timedOut) {
                        walkTo(standSpot, new Pathing.Block(standSpot), "a spot under which the box can go");
                        return false;
                    }

                    stopWalking();
                    standSpot = null;
                    shulkerSpot = findShulkerSpotAbove();
                }

                if (shulkerSpot == null) {
                    shulkerSpot = findFloorSpotBeside();
                    if (shulkerSpot != null) chat.debug("Regear: nothing to place the box against above -- putting it on the floor beside me at " + shulkerSpot.toShortString());
                }

                if (shulkerSpot == null) {
                    chat.important("Regear: nowhere to put the shulker box -- giving up this regear");
                    giveUp();
                    return false;
                }
            }
        }

        stopWalking();

        if (!placeItemAt(shulkerSpot, stack -> allowedShulkerItem(stack.getItem()))) {
            //the spot went bad between being picked and being placed at: looked for again
            shulkerSpot = null;
            return false;
        }

        shulkerPos = shulkerSpot;
        shulkerSpot = null;
        currentStep = 5;
        waitTicks = 4;
        return true;
    }

    //--- step 5: open the shulker box ---------------------------------------------------------------------------

    private int shulkerMissingSince = -1;

    private boolean regearStep5() {
        if (shulkerPos == null) {
            currentStep = 4;
            return false;
        }

        if (!allowedShulkerBlock(mc.world.getBlockState(shulkerPos).getBlock())) {
            //not there: the placement did not take (the box is still in the inventory) or the server
            //has not shown it yet -- a few ticks of patience, then the placement is asked for again
            if (shulkerMissingSince < 0) shulkerMissingSince = tickCounter;
            if (inventoryHoldsShulker() || tickCounter - shulkerMissingSince > 40) {
                shulkerMissingSince = -1;
                shulkerPos = null;
                currentStep = 4;
            }
            return false;
        }

        shulkerMissingSince = -1;

        if (!inReach(shulkerPos)) {
            walkTo(shulkerPos, new Pathing.WithinReach(shulkerPos, USE_REACH), "the shulker box");
            return false;
        }

        stopWalking();

        if (!aimThenOpen(shulkerPos, "shulker box")) return false;

        currentStep = 6;
        return true;
    }

    //--- step 6: exchange the inventories -----------------------------------------------------------------------

    private int regearFromShulkProgress = -1;
    private int regearFromShulkSlot = 0;

    /**
     * Swaps one slot of the open box with the borrowed hotbar slot. Minecraft's swap action always
     * exchanges the clicked slot with a hotbar slot, so the carry runs straight through: every
     * inventory item ends up in the box and every box item in the inventory, the box's own
     * arrangement rotated by one slot, which does not matter for a box about to be picked up.
     */
    private void swapShulkerSlot(int shulkerSlotId) {
        InvUtils.quickSwap().fromId(swapHotbarSlot.get()).toId(shulkerSlotId);
    }

    private boolean regearStep6() {
        if (!Utils.canUpdate() || !containerOrRetry(5, "shulker box")) return false;

        if (regearFromShulkSlot < 27) {
            exchangingInventory = true;

            //the player inventory slot facing this box slot: same position, one screen section further down
            int playerSlotId = regearFromShulkSlot + 27;

            if (regearFromShulkProgress == 0) {
                InvUtils.quickSwap().fromId(swapHotbarSlot.get()).toId(playerSlotId);
                regearFromShulkProgress = -1;
                regearFromShulkSlot++;
                return false;
            }

            swapShulkerSlot(regearFromShulkSlot);
            regearFromShulkProgress = 0;
            return false;
        }

        exchangingInventory = false;

        if (regearFromShulkSlot == 99) {
            regearFromShulkSlot = 0;
            shulkerItemsBefore = countShulkerItems();
            currentStep = 7;
            regearFromShulkProgress = -1;
            waitTicks = 20;
            return true;
        }

        //the closing swap: the last player item goes into box slot 0, which still holds what the
        //borrowed hotbar slot started with, and that comes back out
        swapShulkerSlot(0);
        regearFromShulkSlot = 99;
        regearFromShulkProgress = -1;
        return false;
    }

    //--- step 7: mine the box and pick it up -------------------------------------------------------------------

    private static final int PICKUP_TICKS = 20 * 15;
    private static final int BREAK_TICKS = 20 * 10;
    private static final int THROW_WAIT_TICKS = 20;   //after a stack is thrown out, the box gets this long to come in before the inventory is judged again
    private int shulkerItemsBefore = -1;
    private int pickupStartedAt = -1;
    private int breakStartedAt = -1;
    private int thrownOutAt = -1;

    private boolean breakShulker() {
        if (shulkerPos == null) return false;
        BlockState state = mc.world.getBlockState(shulkerPos);
        if (!allowedShulkerBlock(state.getBlock())) return false;
        if (!inReach(shulkerPos)) return false;
        if (breakStartedAt < 0) breakStartedAt = tickCounter;
        if (tickCounter - breakStartedAt > BREAK_TICKS) return false;
        if (shulkerItemsBefore < 0) shulkerItemsBefore = countShulkerItems();
        if (containerOpen()) mc.player.closeHandledScreen();
        FindItemResult tool = InvUtils.findFastestTool(state);
        if (tool.found()) InvUtils.swap(tool.slot(), true);
        aimAt(shulkerPos);
        BlockUtils.breakBlock(shulkerPos, true);
        return true;
    }

    private int countShulkerItems() {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            if (allowedShulkerItem(mc.player.getInventory().getStack(i).getItem())) count++;
        }
        return count;
    }

    private ItemEntity nearestShulkerDrop() {
        Vec3d from = shulkerPos != null ? Vec3d.ofCenter(shulkerPos) : mc.player.getEntityPos();
        ItemEntity best = null;
        double bestDist = 10 * 10;
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof ItemEntity item)) continue;
            if (!allowedShulkerItem(item.getStack().getItem())) continue;
            double dist = item.getEntityPos().squaredDistanceTo(from);
            if (dist < bestDist) {
                bestDist = dist;
                best = item;
            }
        }
        return best;
    }

    private void approach(ItemEntity drop) {
        if (perchUnder(drop) != null) return;
        //above the account and not on a perch in reach: on its way down, left to fall
        if (drop.getY() > mc.player.getY() + 1.0) return;
        if (mc.player.distanceTo(drop) > 1.5) {
            walkTo(drop.getBlockPos(), new Pathing.Near(drop.getBlockPos(), 1), "the dropped shulker box");
        }
    }

    private BlockPos perchUnder(ItemEntity drop) {
        if (drop.getY() < mc.player.getEyeY() + 0.5) return null;
        BlockPos under = drop.getBlockPos().down();
        if (mc.world.getBlockState(under).isAir()) return null;
        if (!inReach(under)) return null;
        if (!BlockUtils.canBreak(under)) return null;
        return under;
    }

    private BlockPos perchSaid = null;

    private boolean digPerch() {
        if (currentStep != 7 || shulkerPos == null) return false;
        if (allowedShulkerBlock(mc.world.getBlockState(shulkerPos).getBlock())) return false;
        ItemEntity drop = nearestShulkerDrop();
        if (drop == null) return false;
        BlockPos perch = perchUnder(drop);
        if (perch == null) return false;
        stopWalking();
        if (!perch.equals(perchSaid)) {
            perchSaid = perch;
            chat.debug("Regear: the dropped shulker box sits on " + perch.toShortString() + " above me -- mining that so it falls");
        }
        FindItemResult tool = InvUtils.findFastestTool(mc.world.getBlockState(perch));
        if (tool.found()) InvUtils.swap(tool.slot(), true);
        aimAt(perch);
        BlockUtils.breakBlock(perch, true);
        return true;
    }

    private BlockPos capSaid = null;

    /**
     * Mines whatever solid block sits on the ender chest before it is opened -- the first time and
     * again after the box -- every tick: a chest does not open with one there, and the projectile
     * shield may well have put one there.
     */
    private boolean uncapEchest() {
        if (echestPos == null) return false;
        BlockPos above = echestPos.up();
        BlockState state = mc.world.getBlockState(above);
        if (!solid(above) || !BlockUtils.canBreak(above) || !inReach(above)) {
            if (capSaid != null) {
                capSaid = null;
                InvUtils.swapBack();
            }
            return false;
        }
        stopWalking();
        if (!above.equals(capSaid)) {
            capSaid = above;
            chat.debug("Regear: " + state.getBlock().getName().getString() + " sits on the ender chest -- mining it off");
        }
        FindItemResult tool = InvUtils.findFastestTool(state);
        if (tool.found()) InvUtils.swap(tool.slot(), true);
        aimAt(above);
        BlockUtils.breakBlock(above, true);
        return true;
    }

    private boolean regearStep7() {
        if (containerOpen()) mc.player.closeHandledScreen();

        if (shulkerPos != null && allowedShulkerBlock(mc.world.getBlockState(shulkerPos).getBlock())) {
            if (!inReach(shulkerPos)) walkTo(shulkerPos, new Pathing.Near(shulkerPos, 2), "the shulker box");
            return false;
        }

        InvUtils.swapBack();

        if (shulkerItemsBefore < 0 || countShulkerItems() > shulkerItemsBefore) {
            stopWalking();
            pickupStartedAt = -1;
            waitTicks = 10;
            currentStep = 8;
            return true;
        }

        if (pickupStartedAt < 0) pickupStartedAt = tickCounter;
        if (tickCounter - pickupStartedAt > PICKUP_TICKS) {
            //a box not picked up is not left lying: the account is logged off beside it
            String why = inventoryFull()
                ? "the shulker box could not be picked up in " + (PICKUP_TICKS / 20) + " s -- the inventory is full"
                : "the shulker box has not turned up in the inventory in " + (PICKUP_TICKS / 20) + " s";
            chat.important("LOGOUT: " + why);
            stopWalking();
            disconnect("Regear: " + why);
            return true;
        }

        ItemEntity drop = nearestShulkerDrop();
        if (drop == null) return false;

        //a full inventory takes no box: once the account stands where the box would be picked up, a
        //stack of junk is thrown out and the box takes its slot. Nothing to throw logs off
        if (inPickupRange(drop) && inventoryFull() && tickCounter - thrownOutAt > THROW_WAIT_TICKS) {
            if (!throwOutJunk()) {
                String why = "the inventory is full and holds nothing from junk-items to throw out for the shulker box";
                chat.important("LOGOUT: " + why);
                stopWalking();
                disconnect("Regear: " + why);
                return true;
            }
            thrownOutAt = tickCounter;
            return false;
        }

        approach(drop);
        return false;
    }

    /** Within the game's own pickup range of a drop: the account's box grown by a block sideways and half a block up and down. */
    private boolean inPickupRange(ItemEntity drop) {
        return mc.player.getBoundingBox().expand(1.0, 0.5, 1.0).intersects(drop.getBoundingBox());
    }

    /** No empty slot among the inventory's 36: a shulker box, which stacks with nothing, has nowhere to go. */
    private boolean inventoryFull() {
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return false;
        }
        return true;
    }

    /**
     * One stack of junk-items thrown out of the inventory -- the main inventory before the hotbar,
     * so the hotbar keeps its layout. A stack that is a regear item or food is never thrown, listed
     * or not. True when a stack went.
     */
    private boolean throwOutJunk() {
        int slot = findJunkSlot(9, 36);
        if (slot == -1) slot = findJunkSlot(0, 9);
        if (slot == -1) return false;

        ItemStack stack = mc.player.getInventory().getStack(slot);
        chat.important("Regear: the inventory is full -- throwing out " + stack.getCount() + " " + stack.getItem().getName().getString() + " to make room for the shulker box");
        if (containerOpen()) mc.player.closeHandledScreen();
        InvUtils.drop().slot(slot);
        return true;
    }

    private int findJunkSlot(int from, int to) {
        List<Need> needs = needs();
        for (int i = from; i < to; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !junkItems.get().contains(stack.getItem())) continue;
            if (needs.stream().anyMatch(need -> need.matches().test(stack))) continue;
            return i;
        }
        return -1;
    }

    //--- walking with baritone -----------------------------------------------------------------------------------

    private BlockPos walkingTo = null;
    private int walkRequestedAt = -1;

    private void walkTo(BlockPos pos, Pathing.Target goal, String what) {
        if (pos.equals(walkingTo) && (Pathing.busy() || tickCounter - walkRequestedAt < 60)) return;
        walkingTo = pos;
        walkRequestedAt = tickCounter;
        chat.debug("Regear: walking to " + what + " at " + pos.toShortString());
        if (containerOpen()) mc.player.closeHandledScreen();
        setPressed(mc.options.forwardKey, false);
        Pathing.pathTo(goal);
    }

    private void stopWalking() {
        if (mc.options != null) setPressed(mc.options.forwardKey, false);
        if (walkingTo == null) return;
        walkingTo = null;
        Pathing.cancel();
    }

    //--- step 8: open the ender chest again ------------------------------------------------------------------------

    private boolean regearStep8() {
        if (echestPos == null) {
            currentStep = 10;
            return false;
        }

        if (!inReach(echestPos)) {
            walkTo(echestPos, new Pathing.WithinReach(echestPos, USE_REACH), "the ender chest");
            return false;
        }

        stopWalking();
        Pathing.cancel();

        //step 9 swaps the box out of a hotbar slot: one holding nothing the account has to carry
        if (hotbarBoxSlot() == -1) {
            int boxSlot = -1;
            for (int i = 9; i < 36; i++) {
                if (allowedShulkerItem(mc.player.getInventory().getStack(i).getItem())) {
                    boxSlot = i;
                    break;
                }
            }

            if (boxSlot == -1) {
                //no box picked up at all: nothing to put back
                chat.debug("Regear: no shulker box to put back");
                currentStep = 10;
                return false;
            }

            //the box into the hotbar, what was there into the box's slot
            InvUtils.move().from(boxSlot).toHotbar(spareHotbarSlot());
            return false;
        }

        if (!aimThenOpen(echestPos, "ender chest")) return false;

        waitTicks = 20;
        currentStep = 9;
        return false;
    }

    //--- step 9: put the box back ------------------------------------------------------------------------------------

    /** The first empty slot of the open ender chest, or -1. */
    private int emptyChestSlot() {
        for (int i = 0; i < 27; i++) {
            if (mc.player.currentScreenHandler.getSlot(i).getStack().isEmpty()) return i;
        }
        return -1;
    }

    /**
     * The box back into the chest: into the very slot it came out of, whatever is there now -- what
     * the hotbar slot held when the box was taken, as a rule -- coming out in its stead. A box the
     * regear began with came out of no slot and goes into the first empty one, or in by shift click.
     */
    private boolean regearStep9() {
        if (!Utils.canUpdate() || !containerOrRetry(8, "ender chest")) return false;

        int boxSlot = hotbarBoxSlot();
        if (boxSlot == -1) {
            chat.debug("Regear: no shulker box in the hotbar to put back");
        } else {
            int chestSlot = takenFromChestSlot >= 0 ? takenFromChestSlot : emptyChestSlot();
            if (chestSlot == -1) {
                chat.debug("Regear: the ender chest has no empty slot, shift clicking the box in");
                InvUtils.shiftClick().slotId(54 + boxSlot);
            } else {
                //the hotbar button of the box's slot swaps it with the chest slot
                InvUtils.quickSwap().fromId(boxSlot).toId(chestSlot);
            }
        }

        takenFromChestSlot = -1;
        mc.player.closeHandledScreen();
        currentStep = 10;
        return false;
    }

    //--- the hotbar ------------------------------------------------------------------------------------------------

    //where in the hotbar each need lived while the account had it, by the need's name: what the
    //hotbar is put back to once a regear is over
    private final Map<String, Integer> hotbarHomes = new HashMap<>();

    //how many moves a regear may spend putting the hotbar back, so a move the server will not take
    //cannot keep the regear from ending
    private static final int MAX_RESTORE_MOVES = 18;
    private int restoreMoves = 0;

    /** What a need looks like in the hotbar: a usable copy; for food, what regear-food counts -- enchanted golden apples only with gapples-are-food. */
    private Predicate<ItemStack> hotbarMatcher(Need need) {
        return need.matches();
    }

    /** The first inventory index in [from, to) holding a non-empty stack that matches, or -1. */
    private int findSlot(Predicate<ItemStack> matches, int from, int to) {
        for (int i = from; i < to; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && matches.test(stack)) return i;
        }
        return -1;
    }

    /**
     * Notes where in the hotbar each need lives, for the hotbar to be put back that way after a
     * regear. The hunt calls this every tick while it is supplied. A need still at its noted slot
     * keeps it; one found in another hotbar slot moves its note there, and that slot is its alone;
     * one kept off the hotbar on purpose -- a usable copy in the inventory, none in the hotbar --
     * loses its note, unless replenish-hotbar is about to put it back; one the account has run out of
     * keeps its note, which is the point: that is where it goes back once the regear has brought it.
     * A stack that is two needs at once -- an enchanted golden apple as food, with gapples-are-food --
     * stays with the need already noted at its slot.
     */
    public void noteHotbar() {
        if (mc.player == null) return;

        List<Need> needs = needs();
        for (Need need : needs) {
            Predicate<ItemStack> matches = hotbarMatcher(need);
            Integer noted = hotbarHomes.get(need.name());

            if (noted != null && matches.test(mc.player.getInventory().getStack(noted))) continue;

            int inHotbar = unclaimedHotbarSlot(need, matches, needs);
            if (inHotbar != -1) {
                hotbarHomes.values().removeIf(slot -> slot == inHotbar);
                hotbarHomes.put(need.name(), inHotbar);
            } else if (!replenished(need) && findSlot(matches, 9, mc.player.getInventory().size()) != -1) {
                hotbarHomes.remove(need.name());
            }
        }
    }

    /** The first hotbar slot holding a match for the need that no other need is validly noted at, or -1. */
    private int unclaimedHotbarSlot(Need need, Predicate<ItemStack> matches, List<Need> needs) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !matches.test(stack)) continue;
            if (claimedByOther(need, i, stack, needs)) continue;
            return i;
        }
        return -1;
    }

    /** Whether another need is noted at this slot and the stack there is still that need's. */
    private boolean claimedByOther(Need need, int slot, ItemStack stack, List<Need> needs) {
        for (Need other : needs) {
            if (other == need) continue;
            Integer home = hotbarHomes.get(other.name());
            if (home != null && home == slot && hotbarMatcher(other).test(stack)) return true;
        }
        return false;
    }

    /** Whether replenish-hotbar keeps this need in the hotbar: food with replenish-food, and every regear item but the totem, which lives in the offhand, and the elytra, which is worn. */
    private boolean replenished(Need need) {
        if (!replenishHotbar.get()) return false;
        if (FOOD.equals(need.name())) return replenishFood.get();
        return need.item() != null && need.item() != Items.TOTEM_OF_UNDYING && need.item() != Items.ELYTRA;
    }

    /** The needs in the order the hotbar is filled: food first, then the regear items as listed. */
    private List<Need> hotbarOrder(List<Need> needs) {
        List<Need> ordered = new ArrayList<>(needs.size());
        for (Need need : needs) if (FOOD.equals(need.name())) ordered.add(need);
        for (Need need : needs) if (!FOOD.equals(need.name())) ordered.add(need);
        return ordered;
    }

    //how often replenish-hotbar may move something, in world ticks: a move the server will not take
    //is not repeated every tick
    private static final long REPLENISH_EVERY_TICKS = 20;
    private long lastReplenishAt = -1;

    /**
     * With replenish-hotbar, food or one regear item back into the hotbar: the first in the hotbar's
     * order -- food, then the list, the totem and the elytra aside -- with none in the hotbar and a usable copy
     * elsewhere in the inventory goes to the slot it lived
     * in, else to an empty hotbar slot, else to one holding nothing the account has to carry, and
     * what was there takes its place. Nothing is moved while a container is open, and at most one
     * move a second. The hunt calls this every tick, as upkeep before it looks for shortages. True
     * when something was moved.
     */
    public boolean replenishHotbar() {
        if (mc.player == null || mc.world == null || !replenishHotbar.get()) return false;
        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) return false;
        if (lastReplenishAt >= 0 && mc.world.getTime() - lastReplenishAt < REPLENISH_EVERY_TICKS) return false;

        List<Need> needs = hotbarOrder(needs());
        for (Need need : needs) {
            if (!replenished(need)) continue;

            Predicate<ItemStack> matches = hotbarMatcher(need);
            if (findSlot(matches, 0, 9) != -1) continue;

            int from = findSlot(matches, 9, 36);
            if (from == -1) continue;

            int to = replenishSlot(need, needs);
            if (to == -1) continue;

            lastReplenishAt = mc.world.getTime();
            InvUtils.move().from(from).toHotbar(to);
            chat.debug("Regear: " + need.name() + " into hotbar slot " + (to + 1));
            return true;
        }

        return false;
    }

    /**
     * The hotbar slot a regear item goes back into: its noted home unless a need sits there, else an
     * empty slot, else one holding no need. With force-replenish, and the item among the regear items
     * entitled to a slot, else a slot held by anything but an entitled regear item -- food, a copy
     * worn out, a regear item past the hotbar's share of the list -- its home first. -1 when none.
     */
    private int replenishSlot(Need need, List<Need> needs) {
        Integer home = hotbarHomes.get(need.name());
        if (home != null && !holdsNeed(mc.player.getInventory().getStack(home), needs)) return home;

        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return i;
        }
        for (int i = 0; i < 9; i++) {
            if (!holdsNeed(mc.player.getInventory().getStack(i), needs)) return i;
        }

        if (forceReplenish.get() && entitled(need, needs)) {
            if (home != null && !holdsEntitled(mc.player.getInventory().getStack(home), needs)) return home;
            for (int i = 0; i < 9; i++) {
                if (!holdsEntitled(mc.player.getInventory().getStack(i), needs)) return i;
            }
        }

        return -1;
    }

    private boolean holdsNeed(ItemStack stack, List<Need> needs) {
        if (stack.isEmpty()) return false;
        for (Need need : needs) {
            if (hotbarMatcher(need).test(stack)) return true;
        }
        return false;
    }

    /**
     * Whether a need is entitled to a hotbar slot under force-replenish: one of the first nine
     * replenished needs in the hotbar's order -- food, then the regear items as listed, the totem
     * and the elytra aside, which are never replenished -- since the hotbar holds no more.
     */
    private boolean entitled(Need need, List<Need> needs) {
        int place = 0;
        for (Need other : needs) {
            if (!replenished(other)) continue;
            if (other == need) return place < 9;
            place++;
        }
        return false;
    }

    private boolean holdsEntitled(ItemStack stack, List<Need> needs) {
        if (stack.isEmpty()) return false;
        for (Need need : needs) {
            if (entitled(need, needs) && hotbarMatcher(need).test(stack)) return true;
        }
        return false;
    }

    /**
     * One move towards the hotbar the account had: the first noted need not at its slot that has a
     * usable copy somewhere in the inventory goes there, and what was in the slot takes its place.
     * True when something was moved -- the caller comes back for the next one.
     */
    private boolean restoreHotbar() {
        if (mc.player == null || mc.player.currentScreenHandler != mc.player.playerScreenHandler) return false;

        for (Need need : needs()) {
            Integer home = hotbarHomes.get(need.name());
            if (home == null) continue;

            Predicate<ItemStack> matches = hotbarMatcher(need);
            if (matches.test(mc.player.getInventory().getStack(home))) continue;

            int from = findSlot(matches, 0, 36);
            if (from == -1) continue;

            InvUtils.move().from(from).toHotbar(home);
            chat.debug("Regear: " + need.name() + " back into hotbar slot " + (home + 1));
            return true;
        }

        return false;
    }

    //--- step 10: done ----------------------------------------------------------------------------------------------

    private boolean regearStep10() {
        //the hotbar as the account had it, one move per step, before the hunt gets the account back
        if (restoreMoves < MAX_RESTORE_MOVES && restoreHotbar()) {
            restoreMoves++;
            return false;
        }

        currentlyRegearing = false;

        HighwayScan hunt = Modules.get().get(HighwayScan.class);
        if (hunt != null) {
            mc.player.setYaw(hunt.highwayYaw());
            if (hunt.isActive()) hunt.regearFinished();
        }

        if (eflyWasActive) {
            AddonElytraFly efly = Modules.get().get(AddonElytraFly.class);
            if (efly != null && !efly.isActive()) efly.toggle();
        }

        this.toggle();
        return true;
    }

    //--- mobs ----------------------------------------------------------------------------------------------------------

    private boolean pausedForMobs = false;
    private boolean killAuraByUs = false;

    private boolean hostileMobNear() {
        double radius = mobPauseRadius.get();
        Vec3d at = mc.player.getEntityPos();

        for (Entity entity : mc.world.getEntities()) {
            if (entity == mc.player) continue;
            if (!threatening(entity)) continue;
            if (entity.getEntityPos().distanceTo(at) <= radius) return true;
        }

        return false;
    }

    /**
     * Whether a mob is one to wait out: any monster, but a zombified piglin or an enderman only once
     * it has turned on something -- both are passive until provoked. Turned on is what the server
     * shows every client: the mob's attacking flag, set while its melee attack runs (it is what gives
     * the piglin its speed boost), and for the enderman its anger as well.
     */
    private boolean threatening(Entity entity) {
        if (entity instanceof EndermanEntity enderman) return enderman.isAngry() || enderman.isProvoked() || enderman.isAttacking();
        if (entity instanceof ZombifiedPiglinEntity piglin) return piglin.isAttacking();
        return entity instanceof Monster || entity.getType().getSpawnGroup() == SpawnGroup.MONSTER;
    }

    /**
     * Monsters near the account: the regear pauses and kill aura fights them; once they are gone,
     * kill aura goes off and the regear carries on where it left off. True while paused.
     */
    private boolean mobPause() {
        if (!pauseForMobs.get()) return false;

        KillAura killAura = Modules.get().get(KillAura.class);
        boolean hostile = hostileMobNear();

        if (hostile) {
            if (!pausedForMobs) {
                pausedForMobs = true;
                chat.important("Regear: monsters within " + mobPauseRadius.get() + " blocks -- pausing to fight them first");
                if (containerOpen()) mc.player.closeHandledScreen();
                stopWalking();
                Pathing.cancel();
                setPressed(mc.options.sneakKey, false);
            }

            if (killAura != null && !killAura.isActive()) {
                killAura.toggle();
                killAuraByUs = true;
            }

            return true;
        }

        if (pausedForMobs) {
            pausedForMobs = false;

            if (killAuraByUs && killAura != null && killAura.isActive()) killAura.toggle();
            killAuraByUs = false;

            resumeAfterFight();
            chat.debug("Regear: the monsters are gone -- carrying on at step " + currentStep);
        }

        return false;
    }

    /**
     * Where the regear carries on after a fight: the steps that work inside a container go back to
     * the step that opens it -- the box or the chest is walked to again if need be -- with their
     * progress kept, above all the inventory slot the exchange had got to.
     */
    private void resumeAfterFight() {
        switch (currentStep) {
            case 3 -> {
                //a box the account was holding on the cursor went back into its inventory with the
                //screen closing; step 3 notices a box in the inventory and places it
                takeShulkerProgress = -1;
                foundShulkerIndex = -1;
                currentStep = 2;
            }
            case 6 -> currentStep = 5;
            case 9 -> currentStep = 8;
            default -> {
            }
        }

        openRequestedAt = -1;
        aimedAt = null;
        crouchTicksLeft = 0;
        if (clearingSince >= 0) clearingSince = tickCounter;    //the fight's time is not the clearing's
    }

    //--- logging off and keys --------------------------------------------------------------------------------------

    public void disconnect(String why) {
        currentlyRegearing = false;
        this.toggle();

        AutoReconnect autoReconnect = Modules.get().get(AutoReconnect.class);
        if (autoReconnect.isActive()) autoReconnect.toggle();

        HighwayScanAddon.LOG.info("AutoRegear: logging off -- {}", why);
        mc.player.networkHandler.onDisconnect(new DisconnectS2CPacket(Text.literal("[AutoRegear] " + why)));
    }

    private void setPressed(KeyBinding key, boolean pressed) {
        key.setPressed(pressed);
        Input.setKeyState(key, pressed);
    }

    //--- the tick --------------------------------------------------------------------------------------------------------

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        if (mc.world.getBlockState(mc.player.getBlockPos()).isOf(Blocks.LAVA)) {
            if (currentStep < 3) {
                chat.important("Regear: standing in lava, aborting the regear");
                giveUp();
            } else {
                chat.important("Regear: standing in lava with the box already placed, logging off");
                disconnect("Regear in lava");
            }
            return;
        }

        if (TickRate.INSTANCE.getTimeSinceLastTick() > maxPing.get()) return;

        tickCounter++;

        if (!currentlyRegearing) return;

        //a regear only makes sense on the nether's ground: Meteor replays onActivate at every world
        //join, and the queue's waiting room in the end is no place to put a chest down
        if (currentStep == 0 && (HighwayScan.inEndLoginLimbo() || PlayerUtils.getDimension() != Dimension.Nether)) {
            chat.important("Regear: not on the nether's ground -- not regearing here");
            HighwayScan hunt = Modules.get().get(HighwayScan.class);
            if (hunt != null) hunt.allowRegearAgain();
            giveUp();
            return;
        }

        if (mobPause()) return;

        if (blockProjectile()) return;

        if (crouching()) return;

        if (waitTicks > 0) {
            waitTicks--;
            return;
        }

        //block breaking is undone by Meteor on any tick it is not asked for: these run every tick
        if (currentStep == 4 && clearingWay()) return;
        if (currentStep == 7 && breakShulker()) return;
        if (currentStep == 7 && digPerch()) return;
        if ((currentStep == 2 || currentStep == 8) && uncapEchest()) return;

        if (tickCounter > 3600) {
            currentlyRegearing = false;
            disconnect("Regear taking too long");
            return;
        }

        if (currentStep != 6) exchangingInventory = false;

        int delay = Math.max(1, exchangingInventory ? exchangeInventoryTickDelay.get() : tickDelay.get());

        if (tickCounter % delay != 0) return;

        switch (currentStep) {
            case 0 -> regearStep0();
            case 1 -> regearStep1();
            case 2 -> regearStep2();
            case 3 -> regearStep3();
            case 4 -> regearStep4();
            case 5 -> regearStep5();
            case 6 -> regearStep6();
            case 7 -> regearStep7();
            case 8 -> regearStep8();
            case 9 -> regearStep9();
            case 10 -> regearStep10();
            default -> currentStep = 0;
        }
    }

    private boolean blockProjectile() {
        if (!blockProjectiles.get()) return false;
        return shield.hold(tickCounter, projectileRange.get(), projectileMiss.get(),
            pos -> pos.equals(echestPos) || pos.equals(shulkerPos), ProjectileShield::notAShulker);
    }

    @Override
    public String getInfoString() {
        return currentlyRegearing ? (pausedForMobs ? "fighting" : "step " + currentStep) : "";
    }
}
