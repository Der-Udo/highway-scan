package com.highwayscan.modules.elytrafly;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.utils.Heading;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.modules.HighwayScan;
import com.highwayscan.modules.NetherHighways;
import com.highwayscan.pathing.Pathing;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.List;

/**
 * ElytraFly in Bounce mode: the nether highway ride -- jump, glide, land, jump
 * -- with the heading locked and the glide started again the moment it ends, plus the highway stuck
 * detector that walks the account back onto the road when the bounce gets nowhere.
 *
 * The pitch and the keys are all the mode sets; what the game makes of them is what the server sees.
 *
 * It is a separate module ("addon-elytra-fly") beside the client's "elytra-fly". Bounce's recast on
 * landing needs a hook into LivingEntity.isGliding(), which the client's mixin provides for its own
 * module only; see mixin.ElytraRecastMixin for this one's.
 */
public class AddonElytraFly extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgDynamicPitch = settings.createGroup("Dynamic pitch");
    private final SettingGroup sgStuck = settings.createGroup("Highway stuck detector");

    // General (Bounce)

    public final Setting<Boolean> autoTakeOff = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-take-off")
        .description("Takes off when jump is held without a double jump.")
        .defaultValue(false)
        .build()
    );

    public final Setting<Boolean> autoJump = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-jump")
        .description("Automatically jumps for you.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Heading> travelDir = sgGeneral.add(new EnumSetting.Builder<Heading>()
        .name("travel-dir")
        .description("The heading the bounce flies and the recoveries face. Set when the module turns on -- by hand, to the account's yaw snapped to the nearest of the eight headings; by HighwayScan, to HighwayScan's travel-dir.")
        .defaultValue(Heading.SouthEast)
        .build()
    );

    public final Setting<Double> pitch = sgGeneral.add(new DoubleSetting.Builder()
        .name("pitch")
        .description("The pitch angle to look at while bouncing, unless the dynamic pitch is on.")
        .defaultValue(79.74264705882355)
        .sliderRange(0, 90)
        .build()
    );

    public final Setting<Boolean> restart = sgGeneral.add(new BoolSetting.Builder()
        .name("restart")
        .description("After a set-back from the server the bounce stops where it is, the glide closed. On, the account then stands still for restart-delay, takes one step down the road, jumps, and opens the elytra again once it is in the air. Off, it stays stopped.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Integer> restartDelay = sgGeneral.add(new IntSetting.Builder()
        .name("restart-delay")
        .description("Ticks to stand still after a set-back before the step forward.")
        .defaultValue(12)
        .min(0)
        .sliderRange(0, 40)
        .visible(restart::get)
        .build()
    );

    public final Setting<Boolean> sprint = sgGeneral.add(new BoolSetting.Builder()
        .name("sprint")
        .description("Sprints all the time, in the air too. Off, the account sprints only while it touches the ground; sprinting through the glide is one of the things strict anticheats set the account back for.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> recast = sgGeneral.add(new BoolSetting.Builder()
        .name("recast-on-land")
        .description("Starts the glide again on the very tick it ends, so the speed carries through the landing. An anticheat that predicts ground friction sets this back; off, the glide ends on landing and starts again from the next jump, as a vanilla player's does.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> midairStart = sgGeneral.add(new BoolSetting.Builder()
        .name("midair-start")
        .description("Opens the elytra only in the air: the glide is asked for once a jump has left the ground, never while standing. The recoveries after a set-back and after an unstuck walk always start this way.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Integer> landingDelay = sgGeneral.add(new IntSetting.Builder()
        .name("landing-delay")
        .description("Ticks to stay on the ground after a landing before the next jump, so the server sees the landing before the next glide. 0 is off. Only matters when the glide does end on landing, so not with recast-on-land on.")
        .defaultValue(0)
        .min(0)
        .sliderRange(0, 20)
        .build()
    );

    public final Setting<Double> pitchForwardWhenStopping = sgGeneral.add(new DoubleSetting.Builder()
        .name("pitch-forward-on-stop")
        .description("Pitches forward when the module stops, to conserve momentum. 90 == off.")
        .sliderMax(90)
        .sliderMin(-90)
        .defaultValue(80)
        .build()
    );

    // Dynamic pitch: obstacle evasion, and nothing else moves the pitch

    public final Setting<Boolean> dynamicPitch = sgDynamicPitch.add(new BoolSetting.Builder()
        .name("dynamicPitch")
        .description("Obstacle evasion. The pitch leaves the fixed pitch only while a floor block ahead at yLevel-1 is not one of the safe blocks: it flattens to obstacle-pitch so the glide lifts over the block, and eases back over steps ticks once the way ahead is clear.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Double> obstaclePitch = sgDynamicPitch.add(new DoubleSetting.Builder()
        .name("obstacle-pitch")
        .description("The pitch while an obstacle is ahead: flatter than the fixed pitch, so the glide lifts.")
        .defaultValue(12.242647058823524)
        .sliderMax(90)
        .visible(dynamicPitch::get)
        .build()
    );

    public final Setting<Integer> steps = sgDynamicPitch.add(new IntSetting.Builder()
        .name("steps")
        .description("Over how many ticks the pitch eases back to the fixed pitch once the obstacle is behind.")
        .defaultValue(5)
        .min(1)
        .sliderMax(20)
        .visible(dynamicPitch::get)
        .build()
    );

    public final Setting<List<Block>> safeBlocks = sgDynamicPitch.add(new BlockListSetting.Builder()
        .name("safeBlocks")
        .description("Floor blocks the obstacle check flies over without flattening.")
        .defaultValue(Blocks.NETHERRACK, Blocks.OBSIDIAN, Blocks.BASALT, Blocks.BLACKSTONE)
        .visible(dynamicPitch::get)
        .build()
    );

    public final Setting<Double> obstacleStart = sgDynamicPitch.add(new DoubleSetting.Builder()
        .name("obstacleStart")
        .description("Where the obstacle check starts, in blocks ahead.")
        .defaultValue(-1.5)
        .sliderMax(10)
        .visible(dynamicPitch::get)
        .build()
    );

    public final Setting<Integer> obstacleSteps = sgDynamicPitch.add(new IntSetting.Builder()
        .name("obstacleSteps")
        .description("How many blocks ahead the obstacle check covers.")
        .defaultValue(8)
        .sliderMax(10)
        .visible(dynamicPitch::get)
        .build()
    );

    // Highway stuck detector (nether only)

    public final Setting<Boolean> stuckDetection = sgStuck.add(new BoolSetting.Builder()
        .name("stuck-detector")
        .description("In the Nether: when less than stuck-dist is covered in stuck-timeframe ticks, the glide stops and the account walks to the centre of the road ahead, turns to face travel-dir, jumps and opens the elytra in the air. The road is the nearest one of the known network (see NetherHighways).")
        .defaultValue(true)
        .build()
    );

    public final Setting<Integer> stuckTimeframe = sgStuck.add(new IntSetting.Builder()
        .name("stuck-timeframe")
        .description("Timeframe, in ticks, in which to check if stuck on the highway.")
        .defaultValue(183)
        .min(1)
        .sliderMax(400)
        .build()
    );

    public final Setting<Integer> stuckDist = sgStuck.add(new IntSetting.Builder()
        .name("stuck-dist")
        .description("If this distance has not been travelled in the timeframe, the unstuck walk starts.")
        .defaultValue(18)
        .sliderMax(200)
        .build()
    );

    public final Setting<Integer> yLevel = sgStuck.add(new IntSetting.Builder()
        .name("yLevel")
        .description("The highway's floor height (119): the floor the dynamic pitch's obstacle check reads, and the floor HighwayScan assumes for a road it heads back to without having seen it.")
        .defaultValue(119)
        .sliderMax(320)
        .build()
    );

    public final Setting<Integer> walkDistance = sgStuck.add(new IntSetting.Builder()
        .name("walk-distance")
        .description("How far ahead along the road, in the travel direction, the centre spot the unstuck walk goes to lies from the nearest point of the road.")
        .defaultValue(10)
        .min(0)
        .sliderMax(50)
        .build()
    );

    private final ChatLog chat = ChatLog.both(this);

    ChatLog chat() {
        return chat;
    }

    // state

    private final BounceMode bounce = new BounceMode(this);

    //the highway stuck detector
    private int stuckTimer = 0;
    private Vec3d previousPos;

    /**
     * What the account does instead of bouncing while it gets back onto the road. After a set-back
     * from the server: PAUSE, STEP, SETTLE, JUMP, OPEN. After the stuck detector fired:
     * WALK_TO_CENTRE, SETTLE, JUMP, OPEN. Bounce is held off throughout -- no keys, no recast, no
     * glide request -- and the elytra is opened only once the jump has left the ground.
     */
    private enum Recovery { NONE, PAUSE, WALK_TO_CENTRE, STEP, SETTLE, JUMP, OPEN }

    private Recovery recovery = Recovery.NONE;
    private int recoveryTicks = 0;      //ticks spent in the current phase
    private int walkTicks = 0;          //the whole unstuck walk, for its grace and its cap
    private BlockPos centreGoal;        //where the unstuck walk goes

    private static final int STEP_TICKS = 6;             //about one block at walking speed
    private static final int SETTLE_TICKS = 4;
    private static final int JUMP_RETRY_TICKS = 20;
    private static final int JUMP_GIVE_UP_TICKS = 80;
    private static final int OPEN_TICKS = 10;
    //how long the unstuck walk gets before "no path" means the walk is over, and before it is given up
    private static final int UNSTUCK_GRACE_TICKS = 40;
    private static final int UNSTUCK_MAX_TICKS = 20 * 120;

    /** Whether a recovery holds the bounce off right now. */
    public boolean recovering() {
        return recovery != Recovery.NONE;
    }

    public AddonElytraFly() {
        super(HighwayScanAddon.CATEGORY, "addon-elytra-fly", "ElytraFly in Bounce mode, with the highway stuck detector.");
    }

    public static AddonElytraFly get() {
        return Modules.get().get(AddonElytraFly.class);
    }

    //the heading HighwayScan hands over in flyAlong(), picked up by the onActivate that follows
    private Heading inheritedTravelDir = null;

    @Override
    public void onActivate() {
        if (!Pathing.require(this, chat)) return;

        HighwayScan hunt = Modules.get().get(HighwayScan.class);

        if (inheritedTravelDir != null) {
            travelDir.set(inheritedTravelDir);
            inheritedTravelDir = null;
        } else if (hunt != null && hunt.isActive()) {
            //a world join replays onActivate: while HighwayScan runs, the road's heading is the one
            travelDir.set(hunt.heading());
        } else if (mc.player != null) {
            travelDir.set(Heading.nearest(mc.player.getYaw()));
        }

        chat.debug("[ElytraFly] travel direction " + travelDir.get());

        clearStuck();
        bounce.onActivate();
    }

    /**
     * HighwayScan's way of starting the flight: the module comes on, if it is off, with the road's
     * heading as its travel direction; already on, it just takes the heading.
     */
    public void flyAlong(Heading heading) {
        if (isActive()) {
            travelDir.set(heading);
            return;
        }

        inheritedTravelDir = heading;
        toggle();
        inheritedTravelDir = null;
    }

    @Override
    public void onDeactivate() {
        if (recovery == Recovery.WALK_TO_CENTRE) Pathing.cancel();
        recovery = Recovery.NONE;
        if (mc.player != null) {
            setPressed(mc.options.forwardKey, false);
            setPressed(mc.options.jumpKey, false);
        }
        clearStuck();
        bounce.onDeactivate();
    }

    //--- the highway stuck detector ----------------------------------------------------------------------

    private void checkStuck() {
        double travelX = mc.player.getX() - previousPos.getX();
        double travelZ = mc.player.getZ() - previousPos.getZ();
        double manDist = Math.abs(travelX) + Math.abs(travelZ);

        chat.debug("[ElytraFly] travelX " + travelX + "; travelZ " + travelZ + "; dist: " + manDist);

        if (manDist < stuckDist.get()) {
            unstuckSelf();
        } else {
            previousPos = mc.player.getEntityPos();
        }
    }

    private void unstuckSelf() {
        centreGoal = centreSpotAhead();

        chat.important("[ElytraFly] stuck on the highway -- walking to the centre of the road at " + centreGoal.toShortString());
        HighwayScanAddon.LOG.info("AddonElytraFly: stuck at {}, walking to {}", mc.player.getBlockPos().toShortString(), centreGoal.toShortString());

        beginRecovery(Recovery.WALK_TO_CENTRE);
        walkTicks = 0;
        //the exact column: a goal within a block of it let baritone stop a block short of the
        //centre, or beside it, and the bounce then ran along the road's edge
        Pathing.pathTo(new Pathing.XZ(centreGoal.getX(), centreGoal.getZ()));
    }

    /** A set-back from the server: the bounce stops here and, with restart on, recovers on foot. */
    void onRubberband() {
        if (recovery == Recovery.WALK_TO_CENTRE) return;   //baritone has the account; it sorts that out

        if (!restart.get()) {
            bounce.stop();
            if (mc.player != null) mc.player.stopGliding();
            return;
        }

        chat.debug("[ElytraFly] set back -- standing still, then a step, a jump and the glide in the air");
        beginRecovery(Recovery.PAUSE);
    }

    /** Takes the account out of the bounce -- glide closed, keys up -- and into the first phase. */
    private void beginRecovery(Recovery first) {
        mc.player.stopGliding();
        bounce.stop();
        recovery = first;
        recoveryTicks = 0;
        stuckTimer = -stuckTimeframe.get();
    }

    private void tickRecovery() {
        recoveryTicks++;

        switch (recovery) {
            case PAUSE -> {
                faceTravelDirection();
                if (recoveryTicks >= restartDelay.get()) enter(Recovery.STEP);
            }
            case WALK_TO_CENTRE -> {
                walkTicks++;
                BlockPos at = mc.player.getBlockPos();
                boolean there = at.getX() == centreGoal.getX() && at.getZ() == centreGoal.getZ();

                //baritone is "not pathing" while it still computes the path, so the walk only counts as
                //over for want of a path once it has had a moment to find one and has let the goal go
                boolean walkOver = walkTicks > UNSTUCK_GRACE_TICKS && !Pathing.busy();

                if (there || walkOver || walkTicks > UNSTUCK_MAX_TICKS) {
                    if (!there) chat.debug("[ElytraFly] unstuck walk ended " + (walkOver ? "without a path" : "on the clock") + " at " + at.toShortString());
                    Pathing.cancel();
                    enter(Recovery.SETTLE);
                }
            }
            case STEP -> {
                faceTravelDirection();
                setPressed(mc.options.forwardKey, true);
                if (recoveryTicks >= STEP_TICKS) {
                    setPressed(mc.options.forwardKey, false);
                    enter(Recovery.SETTLE);
                }
            }
            case SETTLE -> {
                faceTravelDirection();
                if (recoveryTicks >= SETTLE_TICKS) enter(Recovery.JUMP);
            }
            case JUMP -> {
                faceTravelDirection();
                if (!mc.player.isOnGround()) {
                    setPressed(mc.options.jumpKey, false);
                    enter(Recovery.OPEN);
                } else if (recoveryTicks > JUMP_GIVE_UP_TICKS) {
                    chat.debug("[ElytraFly] the jump never left the ground -- bouncing on from here");
                    setPressed(mc.options.jumpKey, false);
                    finishRecovery();
                } else {
                    //the jump key down for one tick, and once more every second the account is still on the ground
                    setPressed(mc.options.jumpKey, recoveryTicks % JUMP_RETRY_TICKS == 1);
                }
            }
            case OPEN -> {
                faceTravelDirection();
                if (mc.player.isOnGround()) {
                    enter(Recovery.JUMP);   //down again before the elytra opened: another jump
                } else if (bounce.openMidair(mc.player) || recoveryTicks > OPEN_TICKS) {
                    finishRecovery();
                }
            }
            default -> finishRecovery();
        }
    }

    private void enter(Recovery phase) {
        recovery = phase;
        recoveryTicks = 0;
    }

    /** The bounce takes over again, facing down the road, with the stuck detector started afresh. */
    private void finishRecovery() {
        recovery = Recovery.NONE;
        faceTravelDirection();
        previousPos = mc.player.getEntityPos();
        stuckTimer = 0;
        bounce.resume();
    }

    /** travel-dir as the yaw the account is turned to. */
    private float travelYaw() {
        return travelDir.get().yaw();
    }

    /** Turns the account down the road: yaw, head and body, with a level pitch. */
    private void faceTravelDirection() {
        float yaw = travelYaw();
        mc.player.setYaw(yaw);
        mc.player.setHeadYaw(yaw);
        mc.player.setBodyYaw(yaw);
        mc.player.setPitch(0);
    }

    private static void setPressed(KeyBinding key, boolean pressed) {
        key.setPressed(pressed);
        Input.setKeyState(key, pressed);
    }

    /** travel-dir as -1/0/1 per axis. */
    public int[] travelDirSnapped() {
        Heading heading = travelDir.get();
        return new int[]{heading.dx(), heading.dz()};
    }

    /**
     * Where the unstuck walk goes: the nearest point of the road's centre line to the account, moved
     * walk-distance along the travel direction. The height is the account's own; the walk is by x
     * and z alone.
     */
    private BlockPos centreSpotAhead() {
        NetherHighways.Nearest nearest = NetherHighways.nearest(mc.player.getX(), mc.player.getZ());

        int[] dir = travelDirSnapped();
        double length = Math.hypot(dir[0], dir[1]);
        double ux = length == 0 ? 0 : dir[0] / length;
        double uz = length == 0 ? 0 : dir[1] / length;

        double x = nearest.x + ux * walkDistance.get();
        double z = nearest.z + uz * walkDistance.get();

        chat.debug("[ElytraFly] nearest road: " + nearest.label + " at " + (int) nearest.x + ", " + (int) nearest.z + " (" + (int) nearest.distance + " blocks off)");

        //the height is baritone's to find: the walk is given the column, and ends on the road's floor
        return new BlockPos((int) Math.floor(x), mc.player.getBlockY(), (int) Math.floor(z));
    }

    /** Puts the stuck detector back to rest. */
    public void clearStuck() {
        if (mc.player != null) previousPos = mc.player.getEntityPos();
        stuckTimer = -stuckTimeframe.get();
    }

    //--- events ----------------------------------------------------------------------------------------

    @EventHandler
    private void onTick(TickEvent.Post event) {
        //the hunt switches this module off from its own tick handler; the tick already being
        //dispatched can still reach here afterwards, and a bounce tick then would put the keys the
        //switch-off just released straight back down -- for good, as nothing would lift them again
        if (!isActive() || mc.player == null || mc.world == null) return;

        if (recovering()) {
            tickRecovery();
            return;
        }

        if (PlayerUtils.getDimension() == Dimension.Nether && stuckDetection.get()) {
            if (previousPos == null) previousPos = mc.player.getEntityPos();

            stuckTimer++;

            if (stuckTimer > stuckTimeframe.get()) {
                chat.debug("[ElytraFly] checkStuck");
                stuckTimer = 0;
                checkStuck();
                if (recovering()) return;
            }
        }

        bounce.onTick();
    }

    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        if (!isActive() || mc.player == null || recovering()) return;
        bounce.onPreTick();
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (isActive()) bounce.onPacketSend(event);
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (isActive()) bounce.onPacketReceive(event);
    }

    /**
     * Bounce's recast on landing, called from the isGliding() hook (mixin.ElytraRecastMixin) when the
     * glide has just ended: the glide is started again where the mode allows it, and the hook reports
     * the account as still gliding.
     */
    public boolean recastOnLand() {
        if (!isActive() || recovering() || mc.player == null || !recast.get()) return false;
        return bounce.recastElytra(mc.player);
    }

    @Override
    public String getInfoString() {
        return recovering() ? recovery.name().toLowerCase().replace('_', ' ') : "Bounce";
    }
}
