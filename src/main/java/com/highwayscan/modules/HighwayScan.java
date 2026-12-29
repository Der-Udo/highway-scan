package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.data.TrailGoals;
import com.highwayscan.modules.elytrafly.AddonElytraFly;
import com.highwayscan.utils.Heading;
import com.highwayscan.pathing.Pathing;
import com.highwayscan.utils.ChunkLoading;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.AutoEXP;
import meteordevelopment.meteorclient.systems.modules.misc.AutoLog;
import meteordevelopment.meteorclient.systems.modules.combat.AutoTotem;
import meteordevelopment.meteorclient.systems.modules.combat.KillAura;
import meteordevelopment.meteorclient.systems.modules.misc.AutoReconnect;
import meteordevelopment.meteorclient.systems.modules.player.AutoEat;
import meteordevelopment.meteorclient.systems.modules.player.AutoGap;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.network.packet.s2c.common.DisconnectS2CPacket;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The highway scan.
 *
 * The account flies a nether highway in the addon's ElytraFly's Bounce mode while ChunkAnalysis
 * reads the chunks coming in. A trail -- old chunks, old terrain or, by scan-mode, a phase trail (a
 * seam in the terrain the edge scan found) running off to the side of the road, as the goals beside
 * the highway show it -- stops the flight: the account investigates it
 * with baritone on foot, digging where it has to, goal by goal up to a distance from the road, and
 * then walks back to where it turned aside and flies on. It can log off instead once it has
 * followed a trail that far, which is what the option is for.
 *
 * Everything that keeps the account going is here too: the elytra swapped for a fresh one, a regear
 * from the ender chest when a supply is missing, kill aura against mobs on the ground, and the
 * modules the run relies on switched on.
 */
public class HighwayScan extends Module {
    public final SettingGroup sgGeneral = this.settings.getDefaultGroup();
    public final SettingGroup sgSupplies = settings.createGroup("Supplies");
    public final SettingGroup sgSafety = settings.createGroup("Safety");
    public final SettingGroup sgInvestigate = settings.createGroup("Investigate");
    public final SettingGroup sgHighwayScan = settings.createGroup("Highway Scan");
    public final SettingGroup sgCompanions = settings.createGroup("Companion modules");

    //how many ticks a shortage has to stand before the hunt acts on it, and how long after the last
    //rocket a regear may start
    private static final int SHORTAGE_TICKS = 20;
    private static final int REGEAR_DELAY_AFTER_ROCKET = 30;

    //kill aura comes on for a hit below this speed, and goes off this long after the last hit
    private static final double KILL_AURA_MAX_SPEED_KMH = 20;
    private static final int KILL_AURA_OFF_AFTER_TICKS = 20 * 5;

    //how near, in chunks, an investigation goal counts as reached
    private static final int GOAL_REACHED_CHUNKS = 3;

    //how far, in blocks, the next goal of a trail may be while investigating it
    private static final int MAX_FOLLOW_RANGE = 320;

    //how far away, in blocks, a goal has to be to count as passed and worth turning for
    private static final int MIN_INVESTIGATE_RANGE = 180;

    //how many decisions in a row a goal has to be there before the investigation starts
    private static final int WAIT_ITERATIONS = 2;

    // General

    public final Setting<Heading> travelDir = sgGeneral.add(new EnumSetting.Builder<Heading>()
        .name("travel-dir")
        .description("The direction of travel along the highway: the heading flown, the one the goals are judged against, and the one handed to addon-elytra-fly when the flight starts.")
        .defaultValue(Heading.SouthEast)
        .build()
    );

    public final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("scan-mode")
        .description("What the hunt turns for. Trails: the recent, 1.12 and ancient trails the chunk analysis writes down. PhaseTrails: the phase trails of its edge scan -- seams in the terrain where a chunk was generated at another time than its neighbours. Both: phase trails first, then the rest.")
        .defaultValue(Mode.Trails)
        .build()
    );

    public final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
        .name("scan-trail-interval")
        .description("Ticks between two decisions.")
        .defaultValue(40)
        .min(1)
        .sliderRange(1, 100)
        .build()
    );

    // Supplies

    public final Setting<Boolean> refillOnEmpty = sgSupplies.add(new BoolSetting.Builder()
        .name("refill-on-empty")
        .description("Regear from the ender chest when the account is short of something AutoRegear says it has to carry: an item of its regear-items list missing or worn out, or no food with its regear-food. One regear per shortage.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> logOffWhenUnsupplied = sgSupplies.add(new BoolSetting.Builder()
        .name("log-off-when-unsupplied")
        .description("Log off when the account is short of something AutoRegear says it has to carry and nothing can be done about it: refill-on-empty is off, the regear came back without it, or there is no ender chest to regear from.")
        .defaultValue(true)
        .build()
    );

    // Safety

    public final Setting<Boolean> logOnStandingInPortal = sgSafety.add(new BoolSetting.Builder()
        .name("log-on-standing-in-portal")
        .description("Logs off after standing in a portal for portal-logoff-delay, to prevent getting sent back to the world border from the deep nether.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Double> portalLogoffDelay = sgSafety.add(new DoubleSetting.Builder()
        .name("portal-logoff-delay")
        .description("Seconds the account has to stand in a portal before it logs off; a portal merely flown through does not count.")
        .defaultValue(2)
        .min(0)
        .sliderRange(0, 5)
        .visible(logOnStandingInPortal::get)
        .build()
    );

    public final Setting<Boolean> lagPause = sgSafety.add(new BoolSetting.Builder()
        .name("lag-pause")
        .description("Pauses the hunt while the server has not ticked for a second.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> stayOnWhenDisconnected = sgSafety.add(new BoolSetting.Builder()
        .name("stay-on-when-disconnected")
        .description("Keep the module on through a logoff of its own, so the hunt carries on wherever the account comes back. Off, a logoff switches it off too.")
        .defaultValue(true)
        .build()
    );

    // Investigate

    public final Setting<Boolean> hwUseInvestigate = sgInvestigate.add(new BoolSetting.Builder()
        .name("HW-use-investigate")
        .description("Investigate trails passed beside the highway.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> followInvestigatedTrail = sgInvestigate.add(new BoolSetting.Builder()
        .name("follow-investigated-trail")
        .description("On reaching an investigation goal, follow the trail on goal by goal before turning back. Off: the first goal is the whole of the investigation.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> logOnInvestigateMax = sgInvestigate.add(new BoolSetting.Builder()
        .name("log-on-investigate-max-range")
        .description("Log off once an investigation has reached HW-max-investigate-range from the road, or its next goal lies beyond it: the trail goes on, somebody is about. Off, every trail goal within 320 blocks of the account is cleared there instead, so the trail is not turned for again, and the account goes back to the road.")
        .defaultValue(true)
        .build()
    );

    public final Setting<PhaseTrailAction> phaseTrailAction = sgInvestigate.add(new EnumSetting.Builder<PhaseTrailAction>()
        .name("phase-trail-action")
        .description("What happens once the flight has stopped for a phase trail -- a seam the chunk analysis's edge scan found, picked like any trail goal: beside or behind the heading, within HW-investigate-activation-range, not within road-clearance-chunks of the highway. Investigate: walk it as any trail. Stop: stay where the flight stopped and switch highway-scan off, with a bell, for a person to take over. LogOff: disconnect. Stop and LogOff also act when an investigation's next goal turns out to be a phase trail. Only with a scan-mode that turns for phase trails.")
        .defaultValue(PhaseTrailAction.Investigate)
        .build()
    );

    public final Setting<Integer> hwMaxInvestigateRange = sgInvestigate.add(new IntSetting.Builder()
        .name("HW-max-investigate-range")
        .description("How far from the spot the account turned aside at, in blocks, an investigation may go. Reaching it, or picking a next goal beyond it, turns the account back with every trail goal within 320 blocks of it cleared -- or logs it off, with log-on-investigate-max-range.")
        .defaultValue(500)
        .min(0)
        .sliderRange(0, 800)
        .build()
    );

    public final Setting<Integer> hwInvestigateActivationRange = sgInvestigate.add(new IntSetting.Builder()
        .name("HW-investigate-activation-range")
        .description("How far away a goal may be to start an investigation.")
        .defaultValue(800)
        .min(0)
        .sliderRange(0, 1500)
        .build()
    );

    public final Setting<Integer> goalNearChunks = sgInvestigate.add(new IntSetting.Builder()
        .name("goal-near-chunks")
        .description("How near, in chunks, the account has to be to a goal that has gone from the data -- the edge of the seen ground moved on as the account came -- for that goal to count as reached.")
        .defaultValue(8)
        .min(1)
        .sliderRange(1, 12)
        .build()
    );

    public final Setting<Integer> scanHighwayMinAngle = sgInvestigate.add(new IntSetting.Builder()
        .name("scan-highway-min-angle")
        .description("How many degrees off the heading a goal has to lie to count as beside or behind the road.")
        .defaultValue(90)
        .min(0)
        .max(180)
        .sliderRange(0, 180)
        .build()
    );

    public final Setting<Double> investigateReturnAreaRadius = sgInvestigate.add(new DoubleSetting.Builder()
        .name("investigate-return-area-radius")
        .description("Radius in chunks of the area ahead of where the account turned aside: the road's own ground. Trail goals in it are never picked, so a trail bending back towards the road is left once nothing else is left to follow.")
        .defaultValue(58)
        .min(1)
        .sliderRange(1, 100)
        .build()
    );

    public final Setting<Double> returnAreaOffsetDist = sgInvestigate.add(new DoubleSetting.Builder()
        .name("investigate-return-area-offset")
        .description("How far ahead along the travel direction, in chunks, that area is centred; negative puts it behind.")
        .defaultValue(64)
        .sliderRange(-150, 150)
        .build()
    );

    public final Setting<Integer> roadClearanceChunks = sgInvestigate.add(new IntSetting.Builder()
        .name("road-clearance-chunks")
        .description("Trail goals nearer than this to the centre line of any known highway, in chunks and as the crow flies, are never picked -- the road itself is no trail. 0 turns the clearance off.")
        .defaultValue(5)
        .min(0)
        .sliderRange(0, 12)
        .build()
    );

    public final Setting<Integer> timeoutSeconds = sgInvestigate.add(new IntSetting.Builder()
        .name("timeout-seconds")
        .description("The one timeout of an investigation, in seconds. On the way to the trail, getting no nearer for this long logs the account off. Along the trail, getting no nearer to a goal for this long logs off too, and standing in one chunk this long turns the account back. On the way back, getting no nearer heads for the nearest known highway instead, and not arriving at all logs off. Found off the road while following, the account takes the way back to the nearest known road under the same rules. 0 waits for ever.")
        .defaultValue(300)
        .min(0)
        .sliderRange(0, 600)
        .build()
    );

    public final Setting<Boolean> filterAncient = sgInvestigate.add(new BoolSetting.Builder()
        .name("filter-ancient")
        .description("Turn on when processing is slow, false positives may arise.")
        .defaultValue(false)
        .build()
    );

    // Highway Scan

    public final Setting<Boolean> waitForFullyLoaded = sgHighwayScan.add(new BoolSetting.Builder()
        .name("HW-scan-wait-fully-loaded")
        .description("Only fly while every chunk within loaded-chunk-radius is loaded; stop and wait otherwise, so no trail passes by unseen.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Integer> loadedChunkRadius = sgHighwayScan.add(new IntSetting.Builder()
        .name("loaded-chunk-radius")
        .description("How far around the account, in chunks, has to be loaded for HW-scan-wait-fully-loaded. Keep it inside what the server sends, or the flight waits for good.")
        .defaultValue(8)
        .min(1)
        .max(11)
        .sliderRange(1, 11)
        .visible(waitForFullyLoaded::get)
        .build()
    );

    public final Setting<Boolean> passTrailsLeft = sgHighwayScan.add(new BoolSetting.Builder()
        .name("pass-trails-left")
        .description("Fly past trails on the left of the road -- left as seen along the travel direction, from where the account is -- instead of turning for them. With both sides ticked the account only flies the highway and turns for nothing.")
        .defaultValue(false)
        .build()
    );

    public final Setting<Boolean> passTrailsRight = sgHighwayScan.add(new BoolSetting.Builder()
        .name("pass-trails-right")
        .description("Fly past trails on the right of the road -- right as seen along the travel direction, from where the account is -- instead of turning for them.")
        .defaultValue(false)
        .build()
    );

    // Companion modules

    public final Setting<Boolean> toggleAutoLog = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-log")
        .description("Switch Meteor's AutoLog on with the hunt: the logoff on low health, totem pops and players in range.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoTotem = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-totem")
        .description("Switch Meteor's AutoTotem on with the hunt.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoEat = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-eat")
        .description("Switch Meteor's AutoEat on with the hunt.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoGap = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-gap")
        .description("Switch Meteor's AutoGap on with the hunt.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoReconnect = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-reconnect")
        .description("Switch Meteor's AutoReconnect on with the hunt, so a kick or a lag-out is followed by a rejoin.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoExp = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-exp")
        .description("Switch Meteor's AutoEXP on with the hunt. It has no say in the regear; experience bottles are a regear item if they are on AutoRegear's list.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleChunkDataManager = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-chunk-data-manager")
        .description("Switch the addon's chunk-data-manager on with the hunt. The scan has nothing to read without it; off only if you run it yourself.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleChunkAnalysis = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-chunk-analysis")
        .description("Switch the addon's chunk-analysis on with the hunt. No trail goals are written without it; off only if you run it yourself.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> toggleAutoTimer = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-auto-timer")
        .description("Switch the addon's auto-timer on with the hunt, slowing the game down when the chunks fall behind.")
        .defaultValue(false)
        .build()
    );

    public final Setting<Boolean> toggleKillAura = sgCompanions.add(new BoolSetting.Builder()
        .name("toggle-kill-aura")
        .description("Switch Meteor's KillAura on when the account takes damage while moving slower than 20 km/h -- on foot, or brought down -- and off again five seconds after the last hit. It never touches the flight.")
        .defaultValue(true)
        .build()
    );

    private final ChatLog chat = ChatLog.both(this);

    public enum Status { Following, Investigating, Backtracking }

    /** What the hunt turns for: the chunk analysis's trails, the edge scan's phase trails, or both with phase trails first. */
    public enum Mode { Trails, PhaseTrails, Both }

    /** What follows the stop for a phase trail: the walk any trail gets, a halt with the module off, or a logoff. */
    public enum PhaseTrailAction { Investigate, Stop, LogOff }

    public Status status = Status.Following;

    //the goal being flown or walked at, the spot an investigation comes back to and the way it was
    //facing there, and the area ahead of that spot a trail must not lead back into
    public ChunkPos goal = null;
    public ChunkPos returnGoal = null;
    public BlockPos returnGoalBlockPos = null;
    public float returnYaw = 0;
    public final Set<ChunkPos> returnArea = new HashSet<>();

    private ChunkDataManager chunkData;
    private TrailGoals trails;

    public HighwayScan() {
        super(HighwayScanAddon.CATEGORY, "highway-scan", "Flies the nether highway, investigates the trails beside it -- old chunks, old terrain or phase trails -- and comes back to the road.");
    }

    public static HighwayScan get() {
        return Modules.get().get(HighwayScan.class);
    }

    private ChunkDataManager chunkData() {
        if (chunkData == null) chunkData = Modules.get().get(ChunkDataManager.class);
        return chunkData;
    }

    public TrailGoals trails() {
        if (trails == null) trails = new TrailGoals(chunkData());
        return trails;
    }

    private AddonElytraFly efly() {
        return Modules.get().get(AddonElytraFly.class);
    }

    private AutoRegear regear() {
        return Modules.get().get(AutoRegear.class);
    }

    //--- the travel direction ---------------------------------------------------------------------------

    public Heading heading() {
        return travelDir.get();
    }

    public double travelDirYaw() {
        return travelDir.get().yaw();
    }

    public double travelDirX() {
        return -Math.sin(Math.toRadians(travelDirYaw()));
    }

    public double travelDirZ() {
        return Math.cos(Math.toRadians(travelDirYaw()));
    }

    /** The travel direction as a yaw -- one of the eight highway headings. */
    public float highwayYaw() {
        return travelDir.get().yaw();
    }

    //the heading goals are judged by: always the travel direction
    private double headingYaw() {
        return travelDirYaw();
    }

    //--- activation ------------------------------------------------------------------------------------------

    private int intervalCounter = 0;
    private int tickCounter = 0;
    private int waitingCounter = 0;
    private boolean armCompanionsNextTick = false;

    @Override
    public void onActivate() {
        if (!Pathing.require(this, chat)) return;

        resetState();

        AutoRegear regear = regear();
        if (regear != null) regear.currentlyRegearing = false;

        //the modules this relies on are switched on by the first tick, not here: Meteor calls
        //onActivate for every active module at each world join from inside the loop that
        //subscribes them, and a module toggled from inside that loop was subscribed twice
        armCompanionsNextTick = true;

        chat.debug("[HighwayScan] starting from a clean slate: following, travel direction " + travelDir.get());
    }

    @Override
    public void onDeactivate() {
        if (mc.player != null) {
            Pathing.cancel();
            setPressed(mc.options.forwardKey, false);
            setPressed(mc.options.jumpKey, false);
        }

        AddonElytraFly efly = efly();
        if (efly != null && efly.isActive()) efly.toggle();

        //kill aura the hunt switched on for a fight goes off with it
        KillAura killAura = Modules.get().get(KillAura.class);
        if (fighting && killAura != null && killAura.isActive()) killAura.toggle();

        resetState();
    }

    /**
     * Everything the hunt keeps between ticks, back to the start: the status and its goals, the
     * counters, the supply bookkeeping, the investigation path. Run when the module goes off as
     * well as when it comes on, so a module switched off in the middle of anything starts over
     * cleanly -- a trail it had turned for is simply turned for again.
     */
    private void resetState() {
        status = Status.Following;
        goal = null;
        returnGoal = null;
        returnGoalBlockPos = null;
        returnYaw = 0;
        returnArea.clear();
        waitingForChunks = 0;
        investigateInitialGoalReached = false;
        walkingToSecondaryGoal = false;
        intervalCounter = scanInterval.get() - 3;
        tickCounter = 0;
        waitingCounter = 0;
        armCompanionsNextTick = false;
        lastRocketAt = 0;
        lastRocketCount = 99;
        shortageTicks = 0;
        regearTried = false;
        fighting = false;
        portalTicks = 0;
        lastHealth = -1;
        lastHurtAt = Integer.MIN_VALUE / 2;
        quietReason = null;
        quietTicks = 0;
        trails = null;
        lastWorld = mc.world;
        ticksSinceJoin = JOIN_GRACE_TICKS;   //switched on by hand in a world already there: no wait
        emptyInventoryTicks = 0;
        resetInvestigationWatch();
        resetBacktrackWatch();
    }

    /**
     * The regear is over and the account is the hunt's again. Unlike a fresh activation this keeps
     * what the hunt knows about the supplies -- one regear per shortage, so a regear that could not
     * fill the gap ends in a logoff rather than in another regear -- and the investigation or the
     * way back the hunt was on, which is simply walked again.
     */
    public void regearFinished() {
        AutoRegear regear = regear();
        if (regear != null) regear.currentlyRegearing = false;

        intervalCounter = scanInterval.get() - 3;
        waitingCounter = 0;
        shortageTicks = 0;
        fighting = false;
        quietReason = null;
        quietTicks = 0;

        if (mc.player == null) return;

        Pathing.cancel();
        setPressed(mc.options.forwardKey, false);
        setPressed(mc.options.jumpKey, false);

        switch (status) {
            case Investigating -> {
                if (goal == null || returnGoal == null) {
                    status = Status.Following;
                    goal = null;
                } else {
                    resetInvestigationWatch();
                    walkTo(new Pathing.XZ(goal.getCenterX(), goal.getCenterZ()));
                }
            }
            case Backtracking -> {
                if (returnGoalBlockPos == null) {
                    status = Status.Following;
                    goal = null;
                } else {
                    resetBacktrackWatch();
                    backtrackStartedTick = tickCounter;
                    walkTo(returnTarget());
                }
            }
            default -> goal = null;
        }
    }

    /** A regear that never got going does not count as the one try a shortage gets. */
    public void allowRegearAgain() {
        regearTried = false;
    }

    /** Switches on the modules the hunt relies on running alongside it. */
    private void armCompanionModules() {
        arm(AutoLog.class, toggleAutoLog);
        arm(AutoTotem.class, toggleAutoTotem);
        arm(AutoEat.class, toggleAutoEat);
        arm(AutoGap.class, toggleAutoGap);
        arm(AutoReconnect.class, toggleAutoReconnect);
        arm(ChunkDataManager.class, toggleChunkDataManager);
        arm(ChunkAnalysis.class, toggleChunkAnalysis);
        arm(AutoTimer.class, toggleAutoTimer);

        arm(AutoEXP.class, toggleAutoExp);

        //the edge scan is the analysis's: a mode that follows phase trails has nothing to follow without it
        ChunkAnalysis analysis = Modules.get().get(ChunkAnalysis.class);
        if (mode.get() != Mode.Trails && analysis != null && !analysis.edgeScan.get()) {
            chat.important("[HighwayScan] scan-mode " + mode.get() + " follows phase trails, but chunk-analysis has edge-scan off -- no phase trail will be found");
        }
    }

    /** Switches a companion module on, when its switch in the Companion modules group says so and it is off. */
    private void arm(Class<? extends Module> type, Setting<Boolean> wanted) {
        if (!wanted.get()) return;
        Module module = Modules.get().get(type);
        if (module != null && !module.isActive()) module.toggle();
    }

    //--- the login limbo ---------------------------------------------------------------------------------------

    //On login the account is parked at the origin for up to a minute -- the queue puts it in the end
    //at 0,0 -- and there is nothing to follow out there.
    static final int LOGIN_LIMBO_RADIUS = 16;

    public static boolean inEndLoginLimbo() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || PlayerUtils.getDimension() != Dimension.End) return false;

        BlockPos pos = client.player.getBlockPos();
        return Math.abs(pos.getX()) <= LOGIN_LIMBO_RADIUS && Math.abs(pos.getZ()) <= LOGIN_LIMBO_RADIUS;
    }

    private boolean inLoginLimbo() {
        return inEndLoginLimbo();
    }

    //--- why the hunt is saying nothing --------------------------------------------------------------------

    private String quietReason;
    private int quietTicks;
    private static final int QUIET_TICKS = 20 * 20;
    private static final int QUIET_REPEAT_TICKS = 60 * 20;

    private void quiet(String reason) {
        if (!reason.equals(quietReason)) {
            quietReason = reason;
            quietTicks = 0;
            return;
        }

        quietTicks++;

        if (quietTicks != QUIET_TICKS && !(quietTicks > QUIET_TICKS && quietTicks % QUIET_REPEAT_TICKS == 0)) return;

        chat.important("[HighwayScan] nothing doing for " + (quietTicks / 20) + "s: " + reason);
        HighwayScanAddon.LOG.info("HighwayScan: quiet for {}s: {}", quietTicks / 20, reason);
    }

    private void working() {
        if (quietReason != null && quietTicks >= QUIET_TICKS) {
            chat.important("[HighwayScan] going again after " + (quietTicks / 20) + "s (" + quietReason + ")");
        }

        quietReason = null;
        quietTicks = 0;
    }

    //--- the tick ------------------------------------------------------------------------------------------------

    //the world the account was last seen in and how long ago it arrived there, and how long the
    //inventory has been empty: a world comes a moment before its inventory does, and a rejoin from
    //the queue must not be read as being out of everything
    private ClientWorld lastWorld = null;
    private int ticksSinceJoin = 0;
    private int emptyInventoryTicks = 0;
    private static final int JOIN_GRACE_TICKS = 20 * 4;
    private static final int EMPTY_INVENTORY_GRACE_TICKS = 20 * 15;

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            ticksSinceJoin = 0;
            chat.debug("[HighwayScan] a new world -- holding " + (JOIN_GRACE_TICKS / 20) + "s for it to come in");
        }
        ticksSinceJoin++;

        if (armCompanionsNextTick) {
            armCompanionsNextTick = false;
            armCompanionModules();
        }

        if (inLoginLimbo()) {
            quiet("sat in the login limbo at " + mc.player.getBlockX() + " " + mc.player.getBlockZ());
            return;
        }

        if (PlayerUtils.getDimension() != Dimension.Nether) {
            stopFlying();
            quiet("not in the nether -- the highways are");
            return;
        }

        if (ticksSinceJoin < JOIN_GRACE_TICKS) {
            //a flight left on from before the join would take off from wherever the account is now
            stopFlying();
            quiet("just arrived in this world -- giving the inventory " + (JOIN_GRACE_TICKS / 20) + "s to come in");
            return;
        }

        //an inventory with nothing in it at all has most likely not come in yet, longer on a slow
        //server, and is not judged for fifteen seconds; after that it is what it is
        if (mc.player.getInventory().isEmpty()) {
            if (++emptyInventoryTicks < EMPTY_INVENTORY_GRACE_TICKS) {
                quiet("the inventory is empty -- waiting for it to come in");
                return;
            }
        } else {
            emptyInventoryTicks = 0;
        }

        AutoRegear regear = regear();
        if (regear != null && regear.currentlyRegearing) {
            quiet("waiting on AutoRegear, which says it is still regearing");
            return;
        }

        if (lagPause.get() && TickRate.INSTANCE.getTimeSinceLastTick() >= 1f) {
            quiet("paused on lag: " + Math.round(TickRate.INSTANCE.getTimeSinceLastTick()) + "s since the server last ticked");
            return;
        }

        tickCounter++;
        if (tickCounter < 10) return;

        working();

        if (!keepSupplied()) return;

        checkToggleKillAura();

        if (logOnStandingInPortal.get() && mc.world.getBlockState(mc.player.getBlockPos()).isOf(Blocks.NETHER_PORTAL)) {
            portalTicks++;
            if (portalTicks >= portalLogoffDelay.get() * 20) {
                disconnect("standing in a portal for " + portalLogoffDelay.get() + "s");
                return;
            }
        } else {
            portalTicks = 0;
        }

        intervalCounter++;

        switch (status) {
            case Following -> {
                //through a trail wait the account stands: a key put down again after the stop -- by a
                //tick of the flight that was already on its way -- goes up on the very next tick
                if (waitingCounter > 0 && !flying()) releaseMovementKeys();
                if (intervalCounter > scanInterval.get()) scanFollowing();
            }
            case Investigating -> {
                if (intervalCounter > scanInterval.get()) tickInvestigating();
            }
            case Backtracking -> {
                if (intervalCounter > scanInterval.get() * 2) tickBacktracking();
            }
        }
    }

    //--- Following: flying the highway ---------------------------------------------------------------------

    /**
     * Whether the chunks around the account are loaded well enough to fly on: every chunk within
     * loaded-chunk-radius, when HW-scan-wait-fully-loaded asks for it.
     */
    private boolean chunksLoaded() {
        if (!waitForFullyLoaded.get()) return true;
        int radius = loadedChunkRadius.get();
        return ChunkLoading.distanceToUnloaded(radius) > radius;
    }

    private boolean flying() {
        AddonElytraFly efly = efly();
        return efly != null && efly.isActive();
    }

    private void startFlying() {
        AddonElytraFly efly = efly();
        if (efly == null) return;

        //facing down the road before the glide starts
        mc.player.setYaw(highwayYaw());

        if (!efly.isActive()) chat.debug("ScanHighway - starting the flight along " + travelDir.get());
        efly.flyAlong(travelDir.get());
    }

    private void stopFlying() {
        AddonElytraFly efly = efly();
        if (efly != null && efly.isActive()) efly.toggle();

        //the glide ends and the keys go up whoever held them, so the account comes down and stands
        if (mc.player != null) {
            mc.player.stopGliding();
            releaseMovementKeys();
        }
    }

    /** Forward, jump and sprint up, through the game's key state and Meteor's, and the sprint flag cleared. */
    private void releaseMovementKeys() {
        setPressed(mc.options.forwardKey, false);
        setPressed(mc.options.jumpKey, false);
        setPressed(mc.options.sprintKey, false);
        mc.player.setSprinting(false);
    }

    /** The decision while flying: a trail passed beside the road to turn for, or on along the road. */
    private void scanFollowing() {
        intervalCounter = 0;

        chat.debug(".Following");

        //Following is the road. Found off it -- after a regear's walk, a rejoin away from it, a flight
        //that started or ended beside it, a walk some other module took the account on -- nothing is
        //flown and no trail is turned for: the account goes back onto the nearest known road first, as
        //a way back with the way back's watch, and flies on from there. Judged whenever the flight is
        //off or the account is on the ground, so at a bounce's landings too, which a flight along the
        //road makes on the road; the glide itself is not held to the road's height
        if ((!flying() || mc.player.isOnGround()) && offTheRoad()) {
            returnToNearestRoad();
            return;
        }

        ChunkPos trail = hwUseInvestigate.get() ? passedTrailGoal() : null;

        if (trail == null) {
            waitingCounter = 0;

            if (chunksLoaded()) {
                waitingForChunks = 0;
                startFlying();
            } else {
                waitingForChunks++;
                chat.debug("ScanHighway - waiting for the chunks around to load");
                //a wait that goes on is worth a word even without the debug chat: a loaded-chunk-radius
                //wider than what the server sends keeps the account on the ground for good
                if (waitingForChunks % 20 == 0) chat.important("[HighwayScan] still waiting for the chunks within " + loadedChunkRadius.get() + " to load (" + waitingForChunks + " scans) -- is loaded-chunk-radius inside the server's view distance?");
                stopFlying();
            }

            return;
        }

        //a trail: the flight stops, and the investigation starts once the goal has stood a couple of decisions
        stopFlying();
        waitingCounter++;

        boolean phase = trails().sourceOf(trail) == TrailGoals.Source.Phase;
        chat.important("[HighwayScan] " + (phase ? "phase trail" : "trail goal") + " beside the road at " + trail + " (" + waitingCounter + " of " + WAIT_ITERATIONS + ")");

        if (waitingCounter > WAIT_ITERATIONS) {
            //a phase trail is a rare find: by phase-trail-action it is left for a person to look at
            if (phase && phaseTrailAction.get() != PhaseTrailAction.Investigate) {
                actOnPhaseTrail(trail, "beside the road");
                return;
            }

            startInvestigation(trail);
        }
    }

    /**
     * The phase-trail-action that is not an investigation. Stop: the flight and any walk end where the
     * account is, a bell tells of the find, and the module switches itself off so nothing resumes
     * on its own -- what happens next is for a person to decide. LogOff: the account disconnects.
     */
    private void actOnPhaseTrail(ChunkPos trail, String where) {
        String what = "phase trail " + where + " at " + trail;

        if (phaseTrailAction.get() == PhaseTrailAction.LogOff) {
            chat.important("LOGOUT: " + what);
            disconnect(what);
            return;
        }

        chat.important("STOP: " + what + " -- highway-scan switched off");
        HighwayScanAddon.LOG.info("HighwayScan: stopped -- {}", what);

        stopFlying();
        Pathing.cancel();
        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_BELL_USE, 1.0f, 1.0f));

        if (isActive()) toggle();
    }

    //the sources the hunt turns for and follows, in the order they are tried: by scan-mode, phase
    //trails first where they are followed at all, and the ancient trail kept out by filter-ancient
    private TrailGoals.Source[] investigationSources() {
        List<TrailGoals.Source> sources = new ArrayList<>();

        if (mode.get() != Mode.Trails) sources.add(TrailGoals.Source.Phase);

        if (mode.get() != Mode.PhaseTrails) {
            sources.add(TrailGoals.Source.Recent);
            sources.add(TrailGoals.Source.Old);
            if (!filterAncient.get()) sources.add(TrailGoals.Source.Ancient);
        }

        return sources.toArray(new TrailGoals.Source[0]);
    }

    /** Whether a goal is one no pick takes: the road's own ground ahead of the turn, or the road itself within road-clearance-chunks. */
    private boolean skipped(ChunkPos goal) {
        return returnArea.contains(goal) || nearRoad(goal);
    }

    /** Whether a goal chunk's centre lies within road-clearance-chunks, as the crow flies, of the nearest known highway's centre line. */
    private boolean nearRoad(ChunkPos goal) {
        int clearance = roadClearanceChunks.get();
        if (clearance <= 0) return false;
        return NetherHighways.nearest(goal.getCenterX(), goal.getCenterZ()).distance < clearance * 16.0;
    }

    /** A goal passed beside the road worth turning for: behind the heading, within the activation range, not on a side that is passed, not the road itself. */
    private ChunkPos passedTrailGoal() {
        //both sides passed: the road is flown and nothing is turned for
        if (passTrailsLeft.get() && passTrailsRight.get()) return null;

        ChunkPos from = mc.player.getChunkPos();
        double yaw = headingYaw();

        int inRange = 0;
        int behind = 0;

        for (TrailGoals.Source source : investigationSources()) {
            ChunkPos found = trails().investigationGoal(from, yaw, source, MIN_INVESTIGATE_RANGE,
                hwInvestigateActivationRange.get(), scanHighwayMinAngle.get(), passTrailsLeft.get(), passTrailsRight.get(), this::skipped);
            inRange += trails().candidatesInRange;
            behind += trails().candidatesBehind;

            if (found != null) return found;
        }

        //why nothing was turned for, for the debug chat
        if (inRange > 0) {
            chat.debug("[HighwayScan] " + inRange + " trail goal" + (inRange == 1 ? "" : "s") + " in range, " + behind + " more than " + scanHighwayMinAngle.get() + " degrees off the heading"
                + ((passTrailsLeft.get() || passTrailsRight.get()) ? " and not on a passed side" : "") + " -- flying on");
        }

        return null;
    }

    //--- Following: on the road, or back onto it -------------------------------------------------------------

    //how far off the nearest known road's centre line, and off its standing height, the account may
    //be and still count as on the road
    private static final double ROAD_TOLERANCE = 3.0;

    /** The road's standing height: the feet one above the floor ElytraFly knows as yLevel. */
    private int roadFeetY() {
        AddonElytraFly efly = efly();
        return efly != null ? efly.yLevel.get() + 1 : mc.player.getBlockY();
    }

    /** The nearest known road's centre line to where the account is. */
    private NetherHighways.Nearest nearestRoad() {
        return NetherHighways.nearest(mc.player.getX(), mc.player.getZ());
    }

    /** More than ROAD_TOLERANCE off the nearest known road's centre line, or off its standing height. */
    private boolean offTheRoad() {
        return nearestRoad().distance > ROAD_TOLERANCE || Math.abs(mc.player.getY() - roadFeetY()) > ROAD_TOLERANCE;
    }

    /** Standing in the block's column -- not a block short of it, not beside it. */
    private boolean inColumn(BlockPos pos) {
        double dx = Math.abs(mc.player.getX() - (pos.getX() + 0.5));
        double dz = Math.abs(mc.player.getZ() - (pos.getZ() + 0.5));
        return dx < 0.75 && dz < 0.75;
    }

    /**
     * Following off the road: the way back, to the nearest known road. The return spot is the point of
     * the network nearest the account, at the road's standing height; the way back goes to its column
     * first and, once there, to the block to stand on read off the ground, under the way back's watch
     * -- no nearer for timeout-seconds aims at the nearest road afresh, not arriving at all logs off.
     * Arriving puts the account back to Following, on the road, where the flight starts.
     */
    private void returnToNearestRoad() {
        NetherHighways.Nearest nearest = nearestRoad();

        returnGoalBlockPos = new BlockPos((int) Math.floor(nearest.x), roadFeetY(), (int) Math.floor(nearest.z));
        returnGoal = new ChunkPos(returnGoalBlockPos);
        returnYaw = highwayYaw();
        returnArea.clear();
        investigateInitialGoalReached = false;
        resetInvestigationWatch();
        waitingCounter = 0;

        chat.important("[HighwayScan] off the road: " + Math.round(nearest.distance) + " blocks from the " + nearest.label
            + ", " + (mc.player.getBlockY() - roadFeetY()) + " in height -- back onto it at " + returnGoalBlockPos.toShortString() + " before flying on");

        startBacktracking(true);
    }

    //--- Investigating: on foot after the trail -------------------------------------------------------------

    private boolean investigateInitialGoalReached = false;
    private boolean walkingToSecondaryGoal = false;

    //scans in a row the flight has waited for the chunks around to load
    private int waitingForChunks = 0;

    private void startInvestigation(ChunkPos trail) {
        status = Status.Investigating;
        goal = trail;
        returnGoal = mc.player.getChunkPos();
        returnGoalBlockPos = roadStandingSpot();
        returnYaw = highwayYaw();
        trailFromX = mc.player.getX();
        trailFromZ = mc.player.getZ();
        trailYaw = TrailGoals.yawTowards(trail.getCenterX() - trailFromX, trail.getCenterZ() - trailFromZ);
        investigateInitialGoalReached = false;
        walkingToSecondaryGoal = false;
        waitingCounter = 0;
        resetInvestigationWatch();

        buildReturnArea(returnGoal);

        chat.important("[HighwayScan] starting .Investigate at " + returnGoalBlockPos.toShortString() + " towards " + trail);
        HighwayScanAddon.LOG.info("HighwayScan: investigating {} from {}", trail, returnGoalBlockPos.toShortString());

        stopFlying();
        walkTo(new Pathing.XZ(trail.getCenterX(), trail.getCenterZ()));
    }

    /**
     * The block the account stands on the road at, under where it is now: the first solid block
     * below its feet, and the account's feet one above it. The glide is low, so the floor is a few
     * blocks down at most; with nothing solid within six, the block the feet are in.
     */
    private BlockPos roadStandingSpot() {
        BlockPos feet = mc.player.getBlockPos();
        for (int y = feet.getY(); y > feet.getY() - 6; y--) {
            BlockPos below = new BlockPos(feet.getX(), y - 1, feet.getZ());
            if (mc.world.getBlockState(below).isSolidBlock(mc.world, below)) return new BlockPos(feet.getX(), y, feet.getZ());
        }
        return feet;
    }

    /**
     * The way back as baritone is given it: the exact block the account turned aside at -- a goal
     * within a block of it let baritone stop a block short, or beside the road's centre -- or, once
     * the way back has been retargeted to the nearest known road, that road's column at whatever
     * height it stands.
     */
    private Pathing.Target returnTarget() {
        if (retargetedToHighway) return new Pathing.XZ(returnGoalBlockPos.getX(), returnGoalBlockPos.getZ());
        return new Pathing.Block(returnGoalBlockPos);
    }

    /** The disc of chunks ahead of the return spot along the travel direction: the road's own ground, whose goals no pick takes. */
    private void buildReturnArea(ChunkPos center) {
        returnArea.clear();

        int radius = (int) Math.round(investigateReturnAreaRadius.get());
        int offsetX = (int) (travelDirX() * returnAreaOffsetDist.get());
        int offsetZ = (int) (travelDirZ() * returnAreaOffsetDist.get());

        for (int r1 = -radius; r1 <= radius; r1++) {
            for (int r2 = -radius; r2 <= radius; r2++) {
                if (Math.hypot(r1, r2) > investigateReturnAreaRadius.get()) continue;
                returnArea.add(new ChunkPos(center.x + r1 + offsetX, center.z + r2 + offsetZ));
            }
        }
    }

    private boolean reached(ChunkPos target, int chunks) {
        if (target == null) return false;
        ChunkPos at = mc.player.getChunkPos();
        return Math.abs(at.x - target.x) + Math.abs(at.z - target.z) < chunks;
    }

    private boolean beyondInvestigateRadius() {
        if (returnGoal == null) return false;
        return Math.hypot(mc.player.getX() - returnGoal.getCenterX(), mc.player.getZ() - returnGoal.getCenterZ()) > hwMaxInvestigateRange.get();
    }

    private boolean outsideInvestigateRadius(ChunkPos chunk) {
        if (returnGoal == null) return false;
        return Math.hypot(chunk.getCenterX() - returnGoal.getCenterX(), chunk.getCenterZ() - returnGoal.getCenterZ()) > hwMaxInvestigateRange.get();
    }

    //the way the trail has been going: the heading from where the last goal was picked to where the
    //account is now, starting as the heading from the road to the trail. The next goal is the one
    //most in line with it -- not with the travel direction, which pulled the picks towards the
    //road's own way and could end a trail early
    private double trailYaw = 0;
    private double trailFromX = 0;
    private double trailFromZ = 0;

    /**
     * The next goal along the trail being investigated: the goal in follow range most in line with
     * the way the trail has been going, recent trail first. Nothing is skipped but the road's own
     * ground -- the return area ahead of the turn, and any known highway within road-clearance-chunks:
     * the hunt hides no goal of its own (goals are taken out by the analysis, and by the hunt only at
     * the investigate radius without a logoff), and a goal beyond the investigate radius is returned
     * for the caller to end the investigation on.
     */
    private ChunkPos nextTrailGoal() {
        double movedX = mc.player.getX() - trailFromX;
        double movedZ = mc.player.getZ() - trailFromZ;
        if (Math.hypot(movedX, movedZ) > 16) {
            trailYaw = TrailGoals.yawTowards(movedX, movedZ);
            trailFromX = mc.player.getX();
            trailFromZ = mc.player.getZ();
        }
        double yaw = trailYaw;

        for (TrailGoals.Source source : investigationSources()) {
            //goals the account is already standing at are not picks, nor the road's own ground: a goal
            //in the return area, or within the road clearance of any known highway, is never followed
            ChunkPos next = trails().closeGoal(yaw, source, GOAL_REACHED_CHUNKS * 16.0, MAX_FOLLOW_RANGE, this::skipped);
            if (next != null) return next;
        }

        return null;
    }

    /**
     * The trail goes on beyond HW-max-investigate-range from where the account turned aside -- the
     * account stands there, or its next goal lies there: a logoff with log-on-investigate-max-range,
     * else every trail goal within MAX_FOLLOW_RANGE of the account cleared and the way back.
     */
    private void investigateMaxReached(ChunkPos beyond) {
        String where = beyond != null ? " to " + beyond : "";

        if (logOnInvestigateMax.get()) {
            chat.important("LOGOUT: max investigation distance reached -- the trail goes on" + where);
            disconnect("max investigation distance reached, the trail goes on" + where);
            return;
        }

        //not logging off: the trail may not be followed further, and is not to be turned for again
        //from the road either. The one time the hunt takes goals out itself, by the user's ruling --
        //every goal within MAX_FOLLOW_RANGE of the account, as far as a next goal is ever picked from;
        //everywhere else the analysis alone clears goals
        int cleared = chunkData().removeGoalsWithin(mc.player.getX(), mc.player.getZ(), MAX_FOLLOW_RANGE);
        chat.important("[HighwayScan] investigate radius reached -- the trail goes on" + where + " -- " + cleared
            + (cleared == 1 ? " trail goal" : " trail goals") + " within " + MAX_FOLLOW_RANGE + " blocks cleared, back to the road");
        returnToHighway();
    }

    private void tickInvestigating() {
        intervalCounter = 0;

        chat.debug(".Investigating");

        if (returnGoal == null || returnGoalBlockPos == null) {
            chat.debug("[HighwayScan] investigating without a return spot -- following instead");
            status = Status.Following;
            return;
        }

        //a phase goal the account stands at has been looked at: visited -- no goal any more, but
        //still a piece of the trail on the map and in its fit. The analysis never takes these out
        if (mode.get() != Mode.Trails) chunkData().markPhaseVisitedWithin(mc.player.getX(), mc.player.getZ(), GOAL_REACHED_CHUNKS * 16.0);

        if (investigateIdle()) {
            abandonInvestigation("stood in " + mc.player.getChunkPos() + " for " + timeoutSeconds.get() + "s");
            return;
        }

        if (!investigateInitialGoalReached) {
            if (reached(goal, GOAL_REACHED_CHUNKS)) {
                investigateInitialGoalReached = true;
                chat.debug("[HighwayScan] at the trail");
            } else if (investigateLegStalled()) {
                //stuck on the way to the trail -- in a dig that will not go on, a drop, a lava lake: the
                //account is somewhere it should not stay, and is logged off rather than walked back
                chat.important("LOGOUT: investigate got no nearer to " + goal + " in " + timeoutSeconds.get() + "s");
                disconnect("investigate got no nearer to " + goal + " in " + timeoutSeconds.get() + "s");
                return;
            } else if (goalGone(goal) && reached(goal, goalNearChunks.get())) {
                //the analysis clears a goal once the ground around it has come in: near enough is there
                investigateInitialGoalReached = true;
                chat.debug("[HighwayScan] at the trail (its goal moved on as the ground came in)");
            } else {
                if (!baritoneBusy()) walkTo(new Pathing.XZ(goal.getCenterX(), goal.getCenterZ()));
                return;
            }
        }

        //already on the way to a goal inside the radius: that leg goes on below, with its stall watch,
        //instead of being planned afresh every scan
        boolean headingInside = walkingToSecondaryGoal && goal != null && !outsideInvestigateRadius(goal);

        if (beyondInvestigateRadius() && !headingInside) {
            ChunkPos inside = followInvestigatedTrail.get() ? nextTrailGoal() : null;

            if (inside != null && !outsideInvestigateRadius(inside)) {
                chat.debug("[HighwayScan] at the edge of the investigate radius -- " + inside + " is still inside it, going there first");
                goal = inside;
                walkingToSecondaryGoal = true;
                walkTo(new Pathing.XZ(goal.getCenterX(), goal.getCenterZ()));
                return;
            }

            investigateMaxReached(inside);
            return;
        }

        if (walkingToSecondaryGoal) {
            if (reached(goal, GOAL_REACHED_CHUNKS)) {
                walkingToSecondaryGoal = false;
            } else if (investigateLegStalled()) {
                //stuck on the way along the trail: a goal that cannot be got to is not skipped for
                //another, it is a problem -- the account is logged off, as on the way to the trail
                chat.important("LOGOUT: investigate got no nearer to " + goal + " in " + timeoutSeconds.get() + "s");
                disconnect("investigate got no nearer to " + goal + " in " + timeoutSeconds.get() + "s");
                return;
            } else if (goalGone(goal) && reached(goal, goalNearChunks.get())) {
                //the goal has gone from the data as the ground around it came in -- the edge moved on;
                //near enough counts as reached, and whether anything is left to follow is decided below
                walkingToSecondaryGoal = false;
            } else {
                if (!baritoneBusy()) walkTo(new Pathing.XZ(goal.getCenterX(), goal.getCenterZ()));
                return;
            }
        }

        ChunkPos next = followInvestigatedTrail.get() ? nextTrailGoal() : null;

        if (next == null) {
            if (chunksLoaded()) {
                chat.important("[HighwayScan] investigate finished: no trail goal between " + (GOAL_REACHED_CHUNKS * 16) + " and " + MAX_FOLLOW_RANGE + " blocks outside the road's own ground ahead -- back to the road");
                returnToHighway();
            } else {
                chat.debug("investigate waiting for chunks to load");
            }
            return;
        }

        //a trail that leads into a phase trail is the find phase-trail-action is for, as at the road
        if (phaseTrailAction.get() != PhaseTrailAction.Investigate && trails().sourceOf(next) == TrailGoals.Source.Phase) {
            actOnPhaseTrail(next, "along the trail");
            return;
        }

        //the next goal lies beyond the investigate radius: the trail goes on further than the
        //account may follow it, which ends the investigation as reaching the radius does
        if (outsideInvestigateRadius(next)) {
            investigateMaxReached(next);
            return;
        }

        goal = next;
        walkingToSecondaryGoal = true;
        chat.debug("[HighwayScan] investigate: on along the trail to " + next);
        walkTo(new Pathing.XZ(next.getCenterX(), next.getCenterZ()));
    }

    /** Whether a goal being walked to has gone from the data: the analysis clears a goal once the ground around it has been seen. */
    private boolean goalGone(ChunkPos chunk) {
        return chunk == null || trails().sourceOf(chunk) == null;
    }

    private void abandonInvestigation(String why) {
        chat.important("[HighwayScan] investigate " + why + " -- back to the road.");
        HighwayScanAddon.LOG.info("HighwayScan: investigation abandoned: {}", why);
        returnToHighway();
    }

    //the leg being watched, the nearest it has got, and how long it has been no nearer
    private ChunkPos legGoal;
    private double legBestDistance = Double.MAX_VALUE;
    private int legNoProgressTicks = 0;
    private static final double PROGRESS_STEP = 16;

    //the chunk the account stood in when the investigation last got anywhere, and how long since
    private ChunkPos idleChunk = null;
    private int idleTicks = 0;

    private void resetInvestigationWatch() {
        legGoal = null;
        legBestDistance = Double.MAX_VALUE;
        legNoProgressTicks = 0;
        idleChunk = null;
        idleTicks = 0;
    }

    private boolean investigateLegStalled() {
        if (timeoutSeconds.get() <= 0 || goal == null) return false;

        if (!goal.equals(legGoal)) {
            legGoal = goal;
            legBestDistance = Double.MAX_VALUE;
            legNoProgressTicks = 0;
        }

        double distance = Math.hypot(goal.getCenterX() - mc.player.getX(), goal.getCenterZ() - mc.player.getZ());

        if (distance < legBestDistance - PROGRESS_STEP) {
            legBestDistance = distance;
            legNoProgressTicks = 0;
            return false;
        }

        legNoProgressTicks += scanInterval.get();
        return legNoProgressTicks > timeoutSeconds.get() * 20;
    }

    private boolean investigateIdle() {
        if (timeoutSeconds.get() <= 0) return false;

        ChunkPos at = mc.player.getChunkPos();

        if (!at.equals(idleChunk)) {
            idleChunk = at;
            idleTicks = 0;
            return false;
        }

        idleTicks += scanInterval.get();
        return idleTicks > timeoutSeconds.get() * 20;
    }

    //--- Backtracking: the way back to the road --------------------------------------------------------------

    private int backtrackStartedTick = -1;
    private double backtrackBestDistance = Double.MAX_VALUE;
    private int backtrackNoProgressTicks = 0;
    private boolean retargetedToHighway = false;

    private void resetBacktrackWatch() {
        backtrackStartedTick = -1;
        backtrackBestDistance = Double.MAX_VALUE;
        backtrackNoProgressTicks = 0;
        retargetedToHighway = false;
    }

    /** Back to the road. The goals stay as they are: the analysis takes them out as the chunks around them come in. */
    private void returnToHighway() {
        startBacktracking(false);
        chat.debug("[HighwayScan] back to the road at " + returnGoalBlockPos.toShortString());
    }

    /**
     * The way back begins: to the return spot itself or, for a road the account has not been over --
     * the nearest known road, from Following off it -- to the spot's column first, with the block to
     * stand on read off the ground once the account is in it.
     */
    private void startBacktracking(boolean roadUnseen) {
        status = Status.Backtracking;
        goal = returnGoal;
        walkingToSecondaryGoal = false;
        resetBacktrackWatch();
        backtrackStartedTick = tickCounter;
        retargetedToHighway = roadUnseen;

        stopFlying();
        walkTo(returnTarget());
    }

    /** Standing in the return block's column: not a block short of it, not beside it. */
    private boolean inReturnColumn() {
        return returnGoalBlockPos != null && inColumn(returnGoalBlockPos);
    }

    /** In the return block's column and at its height -- not a block under it, in a hole dug into the road. */
    private boolean atReturnSpot() {
        if (!inReturnColumn()) return false;
        double dy = mc.player.getY() - returnGoalBlockPos.getY();
        return dy > -0.5 && dy < 1.5;
    }

    /**
     * The block to stand on at a road the account has not been over: the highest solid block around
     * yLevel with two free blocks above it, the feet one above that. yLevel+1 when the column is not
     * loaded or has no such floor.
     */
    private BlockPos standingSpotAt(int x, int z) {
        int floor = roadFeetY() - 1;

        for (int y = floor + 3; y >= floor - 2; y--) {
            BlockPos at = new BlockPos(x, y, z);
            if (!mc.world.getBlockState(at).isSolidBlock(mc.world, at)) continue;
            if (mc.world.getBlockState(at.up()).isSolidBlock(mc.world, at.up())) continue;
            if (mc.world.getBlockState(at.up(2)).isSolidBlock(mc.world, at.up(2))) continue;
            return at.up();
        }

        return new BlockPos(x, floor + 1, z);
    }

    private boolean backtrackStalled() {
        if (timeoutSeconds.get() <= 0 || returnGoalBlockPos == null) return false;

        double distance = Math.hypot(returnGoalBlockPos.getX() + 0.5 - mc.player.getX(), returnGoalBlockPos.getZ() + 0.5 - mc.player.getZ());

        if (distance < backtrackBestDistance - PROGRESS_STEP) {
            backtrackBestDistance = distance;
            backtrackNoProgressTicks = 0;
            return false;
        }

        backtrackNoProgressTicks += scanInterval.get() * 2;
        return backtrackNoProgressTicks > timeoutSeconds.get() * 20;
    }

    private void tickBacktracking() {
        intervalCounter = 0;

        chat.debug(".Backtracking");

        if (returnGoalBlockPos == null) {
            status = Status.Following;
            return;
        }

        //a road headed for unseen: once the account is in its column the block to stand on is read
        //off the ground there and walked to exactly, so the way back cannot end a block under the road
        if (retargetedToHighway && inReturnColumn()) {
            returnGoalBlockPos = standingSpotAt(returnGoalBlockPos.getX(), returnGoalBlockPos.getZ());
            retargetedToHighway = false;
            if (!atReturnSpot()) {
                chat.debug("[HighwayScan] on the road's column -- up onto it at " + returnGoalBlockPos.toShortString());
                walkTo(returnTarget());
                return;
            }
        }

        if (atReturnSpot()) {
            chat.debug("[HighwayScan] back on the road -- flying on");

            Pathing.cancel();
            mc.player.setYaw(returnYaw);

            status = Status.Following;
            goal = null;
            returnGoal = null;
            returnGoalBlockPos = null;
            returnArea.clear();
            investigateInitialGoalReached = false;
            resetInvestigationWatch();
            resetBacktrackWatch();

            //the Following decision runs on the next tick rather than an interval later
            intervalCounter = scanInterval.get() + 1;
            return;
        }

        if (timeoutSeconds.get() > 0 && backtrackStartedTick >= 0 && tickCounter - backtrackStartedTick > timeoutSeconds.get() * 20) {
            chat.important("LOGOUT: could not get back to the road in " + timeoutSeconds.get() + "s");
            disconnect("could not get back to the road in " + timeoutSeconds.get() + "s");
            return;
        }

        if (backtrackStalled()) {
            //nowhere nearer in all that time: the nearest point of the known highway network instead,
            //which is the road whether or not the spot the account left it at can be got to
            NetherHighways.Nearest nearest = NetherHighways.nearest(mc.player.getX(), mc.player.getZ());
            AddonElytraFly efly = efly();
            //standing on the road's floor: yLevel is the floor, the feet are one above
            int y = efly != null ? efly.yLevel.get() + 1 : returnGoalBlockPos.getY();
            BlockPos onRoad = new BlockPos((int) Math.floor(nearest.x), y, (int) Math.floor(nearest.z));

            chat.important("[HighwayScan] the way back to " + returnGoalBlockPos.toShortString() + " got no nearer in "
                + timeoutSeconds.get() + "s -- heading for the " + nearest.label + " at " + onRoad.toShortString() + " instead");

            returnGoalBlockPos = onRoad;
            returnGoal = new ChunkPos(onRoad);
            goal = returnGoal;
            retargetedToHighway = true;
            backtrackBestDistance = Double.MAX_VALUE;
            backtrackNoProgressTicks = 0;

            walkTo(returnTarget());
            return;
        }

        if (!baritoneBusy()) walkTo(returnTarget());
    }

    //--- baritone -------------------------------------------------------------------------------------------------

    private void walkTo(Pathing.Target target) {
        Pathing.pathTo(target);
    }

    private boolean baritoneBusy() {
        return Pathing.busy();
    }

    //--- keeping the account supplied ------------------------------------------------------------------------

    private int lastRocketAt = 0;
    private int lastRocketCount = 99;
    private int shortageTicks = 0;
    private boolean regearTried = false;

    /**
     * A worn elytra swapped for a fresh one; when the account is short of something it has to carry
     * -- AutoRegear's regear-items, and food with its regear-food; nothing else counts -- one regear
     * with refill-on-empty, and the logoff of log-off-when-unsupplied when nothing can be done about
     * it. False when the tick is over: a regear has started, or the account is logging off.
     */
    private boolean keepSupplied() {
        AutoRegear regear = regear();
        if (regear != null && regear.currentlyRegearing) return true;

        //upkeep, not shortages: running out of rockets or elytras is one only when they are regear
        //items. Rockets lie wherever they lie; a rocket just used holds a regear off for a moment
        noteRocketUse();
        keepElytraFresh(regear);

        List<String> shortOf = new ArrayList<>();
        if (regear != null) {
            regear.noteHotbar();        //where each need lives, for the hotbar to be put back that way after a regear
            regear.replenishHotbar();   //a regear item carried off the hotbar goes back into it: upkeep, before any shortage
            for (AutoRegear.Need need : regear.missingNeeds()) shortOf.add(need.name());
        }

        if (shortOf.isEmpty()) {
            shortageTicks = 0;
            regearTried = false;   //whatever was short has been seen to; the next shortage gets its regear
            return true;
        }

        //a shortage has to stand a moment: a swap or a pickup in progress is not one
        if (++shortageTicks <= SHORTAGE_TICKS) return true;

        String what = String.join(", ", shortOf);
        boolean hasEnderChest = InvUtils.find(Items.ENDER_CHEST).found();
        boolean canRegear = refillOnEmpty.get() && !regearTried && hasEnderChest && regear != null && !regear.isActive()
            && tickCounter > lastRocketAt + REGEAR_DELAY_AFTER_ROCKET;

        if (canRegear) {
            regearTried = true;
            shortageTicks = 0;
            chat.important("[HighwayScan] short of " + what + " -- regearing");
            startRegear(regear);
            return false;
        }

        if (logOffWhenUnsupplied.get() && (!refillOnEmpty.get() || regearTried || !hasEnderChest)) {
            chat.important("LOGOUT: short of " + what + (hasEnderChest ? "" : ", and no ender chest to regear from"));
            disconnect("short of " + what);
            return false;
        }

        return true;
    }

    private void startRegear(AutoRegear regear) {
        stopFlying();
        Pathing.cancel();
        regear.toggle();
    }

    /** When the rockets the account carries last changed in number, wherever they lie: a regear does not start right after one is used. */
    private void noteRocketUse() {
        int count = 0;
        for (int i = 0; i < mc.player.getInventory().size(); i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.getItem() == Items.FIREWORK_ROCKET) count += stack.getCount();
        }

        if (count != lastRocketCount) {
            lastRocketCount = count;
            lastRocketAt = tickCounter;
        }
    }

    /** With AutoRegear's swap-elytra, a fresh elytra from the inventory goes on when the one worn is worn out or missing. */
    private void keepElytraFresh(AutoRegear regear) {
        if (regear == null || !regear.swapElytra.get()) return;

        ItemStack worn = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (worn.getItem() == Items.ELYTRA && !regear.wornOut(worn)) return;

        regear.swapInFreshElytra();
    }

    //--- kill aura ------------------------------------------------------------------------------------------------

    private boolean fighting = false;
    private int portalTicks = 0;
    private float lastHealth = -1;
    private int lastHurtAt = Integer.MIN_VALUE / 2;

    /**
     * Kill aura comes on when the account is hit while moving slower than 20 km/h -- on foot, or
     * brought down -- and goes off again five seconds after the last hit. It never touches the
     * flight: whatever hits a bouncing elytra is outrun, not fought.
     */
    private void checkToggleKillAura() {
        if (!toggleKillAura.get()) return;

        KillAura killAura = Modules.get().get(KillAura.class);
        if (killAura == null) return;

        float health = mc.player.getHealth();
        boolean hit = mc.player.hurtTime > 0 || (lastHealth >= 0 && health < lastHealth);
        lastHealth = health;
        if (hit) lastHurtAt = tickCounter;

        double speedKmh = Math.hypot(mc.player.getVelocity().x, mc.player.getVelocity().z) * 20 * 3.6;

        if (hit && speedKmh < KILL_AURA_MAX_SPEED_KMH) {
            if (!killAura.isActive()) {
                killAura.toggle();
                fighting = true;
                chat.debug("[HighwayScan] kill aura on: hit at " + (int) speedKmh + " km/h, health " + (int) health);
            }
        } else if (fighting && killAura.isActive() && tickCounter - lastHurtAt > KILL_AURA_OFF_AFTER_TICKS) {
            killAura.toggle();
            fighting = false;
            chat.debug("[HighwayScan] kill aura off: no hit for " + (KILL_AURA_OFF_AFTER_TICKS / 20) + "s");
        }
    }

    //--- logging off ---------------------------------------------------------------------------------------------

    public void disconnect(String why) {
        if (mc.player == null) return;

        HighwayScanAddon.LOG.info("HighwayScan: logging off -- {}", why);

        AutoReconnect autoReconnect = Modules.get().get(AutoReconnect.class);
        if (autoReconnect.isActive()) autoReconnect.toggle();

        stopFlying();
        Pathing.cancel();

        mc.player.networkHandler.onDisconnect(new DisconnectS2CPacket(Text.literal("[HighwayScan] " + why)));

        if (!stayOnWhenDisconnected.get() && isActive()) toggle();
    }

    public void setPressed(KeyBinding key, boolean pressed) {
        key.setPressed(pressed);
        Input.setKeyState(key, pressed);
    }

    @Override
    public String getInfoString() {
        return mc.world == null ? "" : status.toString();
    }
}
