package com.highwayscan.modules.elytrafly;

/*
 * Credit to Luna (https://github.com/InLieuOfLuna) for making the original Elytra Recast mod
 * (https://github.com/InLieuOfLuna/elytra-recast), by way of the Meteor Client's Bounce mode.
 */

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/**
 * Bounce: forward and (auto-jump) jump held, the yaw locked to travel-dir, the pitch set to `pitch`
 * -- flattened to obstacle-pitch only while the dynamic pitch sees a block sticking out of the
 * floor ahead -- and the glide started again the moment it ends (recastElytra, from the isGliding
 * hook). All of it held off while a recovery -- after a set-back or the stuck detector -- has the
 * account on foot.
 */
public class BounceMode {
    private final MinecraftClient mc;
    private final AddonElytraFly elytraFly;

    private boolean rubberbanded = false;
    private double prevFov;
    //ticks since the obstacle check last saw something ahead; large when nothing has been seen
    private static final int NO_OBSTACLE = Integer.MAX_VALUE / 2;
    private int ticksSinceObstacle = NO_OBSTACLE;

    //landings, glide requests and rubberbands, for the landing delay and the debug chat
    private static final int NEVER = Integer.MIN_VALUE / 2;
    private int tick = 0;
    private boolean wasGliding = false;
    private int landedAt = NEVER;
    private int glideStartedAt = NEVER;
    private int rubberbands = 0;

    //the ground covered per tick over the last 20 seconds, for the speed readout
    private static final int SPEED_WINDOW = 20 * 20;
    private static final int SPEED_NOW_TICKS = 20;
    private static final int SPEED_REPORT_EVERY = 20 * 10;
    private final double[] speedWindow = new double[SPEED_WINDOW];
    private int speedIndex = 0;
    private int speedSamples = 0;
    private Vec3d lastPos;
    private int lastSpeedReport = NEVER;

    //the jump-held takeoff
    private boolean lastJumpPressed;
    private boolean incrementJumpTimer;
    private int jumpTimer;

    public BounceMode(AddonElytraFly elytraFly) {
        this.elytraFly = elytraFly;
        this.mc = MinecraftClient.getInstance();
    }

    public void onActivate() {
        if (mc.options != null) prevFov = mc.options.getFovEffectScale().getValue();
        lastJumpPressed = false;
        jumpTimer = 0;
        incrementJumpTimer = false;
        rubberbanded = false;
        ticksSinceObstacle = NO_OBSTACLE;
        wasGliding = false;
        landedAt = NEVER;
        glideStartedAt = NEVER;
        rubberbands = 0;
        speedIndex = 0;
        speedSamples = 0;
        lastPos = null;
        lastSpeedReport = NEVER;
    }

    public void onDeactivate() {
        if (mc.player == null) return;

        float p = elytraFly.pitchForwardWhenStopping.get().floatValue();
        if (p < 90) mc.player.setPitch(p);

        unpress();
        rubberbanded = false;
        if (prevFov != 0 && !elytraFly.sprint.get()) mc.options.getFovEffectScale().setValue(prevFov);
    }

    public void onTick() {
        tick++;

        //a landing: the glide ended with the ground under the account (with the recast on it never
        //ends there, so no landing is seen and the landing delay stays out of it)
        boolean gliding = mc.player.isGliding();
        boolean onGround = mc.player.isOnGround();
        if (wasGliding && !gliding && onGround) landedAt = tick;
        wasGliding = gliding;

        trackSpeed();

        autoTakeoff();

        if (mc.options.jumpKey.isPressed() && !gliding && mayStartGlide(onGround)) requestGlide();

        if (!checkConditions(mc.player)) return;

        if (!rubberbanded) {
            if (prevFov != 0 && !elytraFly.sprint.get()) mc.options.getFovEffectScale().setValue(0.0);
            if (elytraFly.autoJump.get()) setPressed(mc.options.jumpKey, !inLandingDelay());
            setPressed(mc.options.forwardKey, true);
            mc.player.setYaw(getYawDirection());
            mc.player.setPitch(elytraFly.pitch.get().floatValue());

            if (elytraFly.dynamicPitch.get()) dynamicPitch();
        }

        if (!elytraFly.sprint.get()) {
            //sprinting all the time (when not on ground) makes it rubberband on certain anticheats
            if (mc.player.isGliding()) mc.player.setSprinting(mc.player.isOnGround());
            else mc.player.setSprinting(true);
        }
    }

    /** The bounce stops where it is -- keys up, nothing pressed again -- until resume(). */
    public void stop() {
        rubberbanded = true;
        if (mc.options != null) unpress();
    }

    /** The bounce goes on after a recovery, its counters kept. */
    public void resume() {
        rubberbanded = false;
        lastJumpPressed = false;
        jumpTimer = 0;
        incrementJumpTimer = false;
    }

    /**
     * Opens the elytra in the air: the glide started on the client and asked of the server. False
     * while the account is still on the ground or cannot glide.
     */
    public boolean openMidair(ClientPlayerEntity player) {
        if (player.isOnGround() || !checkConditions(player) || !startGliding(player)) return false;
        glideStartedAt = tick;
        player.networkHandler.sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        return true;
    }

    /**
     * Obstacle evasion, the one thing that moves the pitch off the fixed one: obstacle-pitch while a
     * block ahead sticks out of the floor, eased back to the fixed pitch over `steps` ticks once it
     * is behind. With nothing ahead the fixed pitch the caller set stands.
     */
    private void dynamicPitch() {
        int steps = Math.max(1, elytraFly.steps.get());

        if (obstacleAhead()) ticksSinceObstacle = 0;
        else if (ticksSinceObstacle <= steps) ticksSinceObstacle++;

        if (ticksSinceObstacle > steps) return;

        float cruise = elytraFly.pitch.get().floatValue();
        float evade = elytraFly.obstaclePitch.get().floatValue();
        float progress = (float) ticksSinceObstacle / steps;   //0 at the obstacle, 1 once eased back

        mc.player.setPitch(evade + (cruise - evade) * progress);
    }

    /** Whether a floor block ahead, at yLevel-1, is not one of the safe blocks. */
    private boolean obstacleAhead() {
        //the horizontal look vector of a yaw is (-sin(yaw), cos(yaw))
        double yawRad = Math.toRadians(mc.player.getYaw());
        double x = -Math.sin(yawRad);
        double z = Math.cos(yawRad);

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();
        double start = elytraFly.obstacleStart.get();
        int floorY = elytraFly.yLevel.get() - 1;

        for (int i = 0; i < elytraFly.obstacleSteps.get(); i++) {
            BlockPos target = new BlockPos((int) Math.round(playerX + x * (start + i)), floorY, (int) Math.round(playerZ + z * (start + i)));
            Block floor = mc.world.getBlockState(target).getBlock();
            if (!elytraFly.safeBlocks.get().contains(floor)) return true;
        }

        return false;
    }

    public void onPreTick() {
        if (checkConditions(mc.player) && elytraFly.sprint.get()) mc.player.setSprinting(true);
    }

    private void unpress() {
        setPressed(mc.options.forwardKey, false);
        if (elytraFly.autoJump.get()) setPressed(mc.options.jumpKey, false);
    }

    public void onPacketReceive(PacketEvent.Receive event) {
        if (event.packet instanceof PlayerPositionLookS2CPacket && mc.player != null) {
            rubberbanded = true;
            rubberbands++;
            elytraFly.chat().debug("[ElytraFly] rubberband #" + rubberbands
                + ": " + ticksSince(glideStartedAt) + " ticks after the last glide request, " + ticksSince(landedAt) + " after the last landing, "
                + (mc.player.isOnGround() ? "on the ground" : "airborne") + ", gliding=" + mc.player.isGliding()
                + ", sprinting=" + mc.player.isSprinting() + ", speed " + speedText());
            lastPos = null;   //the set-back is a teleport, not ground covered
            stop();
            mc.player.stopGliding();
            elytraFly.onRubberband();
        }
    }

    public void onPacketSend(PacketEvent.Send event) {
        if (event.packet instanceof ClientCommandC2SPacket packet
            && packet.getMode() == ClientCommandC2SPacket.Mode.START_FALL_FLYING
            && !elytraFly.sprint.get() && mc.player != null) {
            mc.player.setSprinting(true);
        }
    }

    //--- when the glide may be asked for ------------------------------------------------------------

    private boolean inLandingDelay() {
        return elytraFly.landingDelay.get() > 0 && tick - landedAt < elytraFly.landingDelay.get();
    }

    /** Not on the ground when midair-start says so, and not inside the landing delay. */
    private boolean mayStartGlide(boolean onGround) {
        if (inLandingDelay()) return false;
        return !elytraFly.midairStart.get() || !onGround;
    }

    /** Asks the server to start the glide, and remembers when. */
    private void requestGlide() {
        glideStartedAt = tick;
        mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
    }

    private String ticksSince(int at) {
        return at == NEVER ? "no" : String.valueOf(tick - at);
    }

    //--- the speed readout ----------------------------------------------------------------------------

    /** Records the ground covered this tick, and says every ten seconds how fast the bounce is going. */
    private void trackSpeed() {
        Vec3d pos = mc.player.getEntityPos();

        if (lastPos != null) {
            double step = Math.hypot(pos.x - lastPos.x, pos.z - lastPos.z);

            //more than a few blocks in one tick is a teleport, not flying
            if (step < 8) {
                speedWindow[speedIndex] = step;
                speedIndex = (speedIndex + 1) % SPEED_WINDOW;
                if (speedSamples < SPEED_WINDOW) speedSamples++;
            }
        }

        lastPos = pos;

        if (tick - lastSpeedReport >= SPEED_REPORT_EVERY && speedSamples >= SPEED_NOW_TICKS) {
            lastSpeedReport = tick;
            elytraFly.chat().debug("[ElytraFly] speed " + speedText() + ", " + rubberbands + " set-back" + (rubberbands == 1 ? "" : "s") + " since the start");
        }
    }

    /** Blocks per second over the last second and over the whole window, e.g. "41.3 b/s now, 37.9 b/s over 20s". */
    private String speedText() {
        if (speedSamples == 0) return "unknown";

        int window = speedSamples;
        int now = Math.min(SPEED_NOW_TICKS, speedSamples);
        double sumWindow = 0;
        double sumNow = 0;

        for (int i = 1; i <= window; i++) {
            double step = speedWindow[((speedIndex - i) % SPEED_WINDOW + SPEED_WINDOW) % SPEED_WINDOW];
            sumWindow += step;
            if (i <= now) sumNow += step;
        }

        return String.format("%.1f b/s now, %.1f b/s over %ds", sumNow / now * 20, sumWindow / window * 20, window / 20);
    }

    /** The jump-held takeoff: eight ticks of the jump key held starts the glide without a double jump. */
    private void autoTakeoff() {
        if (incrementJumpTimer) jumpTimer++;

        boolean jumpPressed = mc.options.jumpKey.isPressed();

        if (elytraFly.autoTakeOff.get() && jumpPressed) {
            if (!lastJumpPressed && !mc.player.isGliding()) {
                jumpTimer = 0;
                incrementJumpTimer = true;
            }

            if (jumpTimer >= 8) {
                jumpTimer = 0;
                incrementJumpTimer = false;
                mc.player.setJumping(false);
                mc.player.setSprinting(true);
                mc.player.jump();
                requestGlide();
            }
        }

        lastJumpPressed = jumpPressed;
    }

    private static void setPressed(KeyBinding key, boolean pressed) {
        key.setPressed(pressed);
        Input.setKeyState(key, pressed);
    }

    /** The glide started again on landing; true when it was. */
    public boolean recastElytra(ClientPlayerEntity player) {
        if (checkConditions(player) && startGliding(player)) {
            glideStartedAt = tick;
            player.networkHandler.sendPacket(new ClientCommandC2SPacket(player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
            return true;
        }
        return false;
    }

    public static boolean checkConditions(ClientPlayerEntity player) {
        BlockState blockState = player.getBlockStateAtPos();
        boolean isClimbing = blockState.isIn(BlockTags.CLIMBABLE) && !blockState.isIn(BlockTags.CAN_GLIDE_THROUGH);
        return !player.getAbilities().flying && !player.hasVehicle() && !isClimbing && !player.isTouchingWater()
            && !player.hasStatusEffect(StatusEffects.LEVITATION);
    }

    private static boolean startGliding(ClientPlayerEntity player) {
        for (EquipmentSlot slot : EquipmentSlot.VALUES) {
            if (LivingEntity.canGlideWith(player.getEquippedStack(slot), slot)) {
                MeteorClient.mc.executeSync(player::startGliding);
                return true;
            }
        }
        return false;
    }

    private float getYawDirection() {
        return elytraFly.travelDir.get().yaw();
    }
}
