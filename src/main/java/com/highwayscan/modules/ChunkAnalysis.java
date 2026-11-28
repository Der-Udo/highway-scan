package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.data.TrailGoals;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import com.highwayscan.utils.ChunkLoading;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.collection.PaletteStorage;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.chunk.ArrayPalette;
import net.minecraft.world.chunk.BiMapPalette;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.Palette;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.WorldChunk;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads every chunk as it arrives and writes down what the hunt follows.
 *
 * Two facts per chunk. Whether it had already been generated when it arrived -- read off the chunk
 * packet's palette, since a freshly generated chunk's palette carries no entries for blocks that
 * are not in it -- which is the recent trail: ground somebody has had loaded since 1.19. And the
 * terrain age -- which marker blocks, introduced by known game updates, the chunk's blocks hold --
 * which tells 1.12 ground and ancient ground from the current generator's.
 *
 * Goals are written where a trail reaches the edge of what is loaded: a recent chunk bordering
 * ground not seen yet, a 1.12 or ancient chunk seen for the first time. Goals whose whole
 * neighbourhood has been seen are swept off again, so what is left points at where the trail goes
 * on.
 */
public class ChunkAnalysis extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<List<Block>> oldTerrainBlocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("1-12-terrain-blocks")
        .description("Blocks which indicate at least 1.12 terrain.")
        .defaultValue(Blocks.NETHER_QUARTZ_ORE, Blocks.ANDESITE, Blocks.DIORITE, Blocks.GRANITE, Blocks.SOUL_SOIL)
        .build()
    );

    private final Setting<List<Block>> newTerrainBlocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("new-terrain-blocks")
        .description("Blocks which indicate at least 1.19 terrain.")
        .defaultValue(Blocks.ANCIENT_DEBRIS, Blocks.NETHER_GOLD_ORE, Blocks.BLACKSTONE, Blocks.COPPER_ORE, Blocks.KELP)
        .build()
    );

    private final Setting<Boolean> filterSingleRecentGoals = sgGeneral.add(new BoolSetting.Builder()
        .name("filter-single-recent-goals")
        .description("Only write a recent goal where the chunk borders ground not seen yet and no freshly generated chunk: a lone old chunk among new ones is noise, a run of them at the edge of the loaded area is a trail going on.")
        .defaultValue(true)
        .build()
    );

    //every goal chunk the analysis writes down, one line per chunk: routine only -- the finding
    //worth telling is the hunt's trail beside the road
    private final ChatLog chat = ChatLog.debugOnly(this);

    private ChunkDataManager chunkData;

    private ChunkDataManager chunkData() {
        if (chunkData == null) chunkData = Modules.get().get(ChunkDataManager.class);
        return chunkData;
    }

    public ChunkAnalysis() {
        super(HighwayScanAddon.CATEGORY, "chunk-analysis", "Analyses incoming chunks: old or new, and how old the terrain is.");
    }

    //--- the queue --------------------------------------------------------------------------------------

    private ArrayList<ChunkPos> toProcess = new ArrayList<>();

    //the world the queued chunks were loaded in -- see forgetOtherWorlds()
    private WeakReference<ClientWorld> queueWorld = new WeakReference<>(null);

    /** Empties the queue once the world has changed under it: a join, a respawn, a portal. */
    private void forgetOtherWorlds() {
        if (queueWorld.get() != mc.world) {
            toProcess.clear();
            queueWorld = new WeakReference<>(mc.world);
        }
    }

    //the column every scan walks: the nether's playable column, bedrock floor to roof
    private static final int SCAN_FLOOR = 0;
    private static final int SCAN_CEILING = 127;

    //Normally every chunk that arrived since the last tick is analysed in that tick. A backlog
    //bigger than this -- the whole view distance at once after a join -- is worked through a share
    //of the time at a time instead, so one tick does not hold everything else up.
    private static final int ANALYSIS_BURST_CHUNKS = 64;

    //share of the time since the last tick a backlog may take, rising to the max once it has lasted
    private static final double ANALYSIS_TIME_SHARE = 0.2;
    private static final double ANALYSIS_MAX_TIME_SHARE = 0.8;
    private static final long ANALYSIS_ESCALATE_AFTER_NANOS = 1_000_000_000L;
    private static final long ANALYSIS_ESCALATE_OVER_NANOS = 2_000_000_000L;
    private static final long ANALYSIS_MAX_INTERVAL_NANOS = 5_000_000_000L;

    private long lastAnalysisNanos = 0;
    private long backlogSinceNanos = 0;

    private static final long DROP_REPORT_INTERVAL_NANOS = 60_000_000_000L;
    private int droppedChunks = 0;
    private long lastDropReportNanos = 0;

    private double analysisTimeShare(long now) {
        if (backlogSinceNanos == 0 || !ChunkLoading.playerPlaced()) return ANALYSIS_TIME_SHARE;

        double ramp = (now - backlogSinceNanos - ANALYSIS_ESCALATE_AFTER_NANOS) / (double) ANALYSIS_ESCALATE_OVER_NANOS;
        return ANALYSIS_TIME_SHARE + (ANALYSIS_MAX_TIME_SHARE - ANALYSIS_TIME_SHARE) * Math.max(0.0, Math.min(1.0, ramp));
    }

    @Override
    public void onActivate() {
        lastAnalysisNanos = 0;
        backlogSinceNanos = 0;
    }

    //--- old chunk or new chunk: the packet palette (after Trouserstreak's NewChunks) ---------------

    private final IntSet presentStateIds = new IntOpenHashSet();

    private boolean isNewChunk(Chunk chunk) {
        ChunkSection[] sections = chunk.getSectionArray();
        if (sections.length == 0) return false;

        Palette<BlockState> firstPalette = sections[0].getBlockStateContainer().data.palette();
        if (isNotArrayOrBiMapPalette(firstPalette)) return false;

        if (firstPalette instanceof ArrayPalette<BlockState>) {
            return firstPalette.get(0).getBlock() == Blocks.AIR;
        }

        //a few sections are enough in most cases; checking every block state is relatively expensive
        for (int i = 0; i < Math.min(sections.length, 3); i++) {
            PalettedContainer.Data<BlockState> data = sections[i].getBlockStateContainer().data;
            if (isNotArrayOrBiMapPalette(data.palette())) continue;
            if (hasExtraPaletteEntries(data)) return true;
        }

        return false;
    }

    private static boolean isNotArrayOrBiMapPalette(Palette<?> palette) {
        return palette.getSize() <= 0 || !(palette instanceof ArrayPalette || palette instanceof BiMapPalette);
    }

    private synchronized boolean hasExtraPaletteEntries(PalettedContainer.Data<BlockState> data) {
        presentStateIds.clear();
        PaletteStorage storage = data.storage();
        storage.forEach(presentStateIds::add);
        return data.palette().getSize() > presentStateIds.size();
    }

    //--- chunks arriving ---------------------------------------------------------------------------------

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        if (mc.world == null || mc.player == null) return;

        ChunkPos chunkPos = event.chunk().getPos();
        Dimension dimension = PlayerUtils.getDimension();

        if (dimension == Dimension.Overworld || dimension == Dimension.Nether) {
            try {
                boolean seen = chunkData().seen(chunkPos);

                if (!isNewChunk(event.chunk())) {
                    //before putOldChunk: the check reads the neighbours' values and this chunk must
                    //not be among them yet
                    if (!seen) checkRecentChunk(chunkPos);
                    chunkData().putOldChunk(chunkPos, 1);
                } else {
                    chunkData().putOldChunk(chunkPos, 0);
                }
            } catch (Exception e) {
                //a chunk whose palette could not be read is left without a verdict
            }
        }

        forgetOtherWorlds();
        toProcess.add(chunkPos);
    }

    private boolean borderingUnseen(ChunkPos chunkPos) {
        return !chunkData().seen(new ChunkPos(chunkPos.x, chunkPos.z - 1))
            || !chunkData().seen(new ChunkPos(chunkPos.x + 1, chunkPos.z))
            || !chunkData().seen(new ChunkPos(chunkPos.x, chunkPos.z + 1))
            || !chunkData().seen(new ChunkPos(chunkPos.x - 1, chunkPos.z));
    }

    /**
     * An old chunk seen for the first time: a recent goal where it reaches the edge of what is
     * loaded with no freshly generated chunk beside it -- the trail going on into ground not seen.
     * The value stored is how far round from the account's heading the chunk lies.
     */
    private void checkRecentChunk(ChunkPos chunkPos) {
        boolean borderingNew = false;

        for (int dx = -1; dx <= 1 && !borderingNew; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                if (chunkData().getOldChunk(new ChunkPos(chunkPos.x + dx, chunkPos.z + dz)) == 0) {
                    borderingNew = true;
                    break;
                }
            }
        }

        if (!filterSingleRecentGoals.get() || (borderingUnseen(chunkPos) && !borderingNew)) {
            chunkData().putRecentGoal(chunkPos, goalOffset(chunkPos));

            chat.debug("[ChunkAnalysis] recent goal at " + chunkPos);
        }
    }

    //how far round from the account's heading a chunk lies, in degrees
    private double headingOffset(ChunkPos chunkPos) {
        double yaw = MathHelper.wrapDegrees(mc.player.getYaw());
        double towards = TrailGoals.yawTowards(chunkPos.getCenterX() - mc.player.getX(), chunkPos.getCenterZ() - mc.player.getZ());
        return Math.abs(TrailGoals.angleDiff(yaw, towards));
    }

    //the offset as the goal maps keep it: whole degrees, never 0, which the maps read as "no goal"
    private int goalOffset(ChunkPos chunkPos) {
        return Math.max(1, (int) Math.round(headingOffset(chunkPos)));
    }

    //--- the terrain age ---------------------------------------------------------------------------------

    private final BlockPos.Mutable blockPos = new BlockPos.Mutable();

    private void analyzeChunk(ChunkPos chunkPos) {
        WorldChunk chunk = mc.world.getChunk(chunkPos.x, chunkPos.z);

        //a stand-in for a chunk that is not there reads as solid air -- as ancient, that is
        if (chunk.isEmpty()) return;

        boolean seen = chunkData().seen(chunkPos);

        List<Block> oldBlocks = oldTerrainBlocks.get();
        List<Block> newBlocks = newTerrainBlocks.get();

        int terrainAge = 0;

        scan:
        for (int x = chunkPos.getStartX(); x <= chunkPos.getEndX(); x++) {
            for (int z = chunkPos.getStartZ(); z <= chunkPos.getEndZ(); z++) {
                for (int y = SCAN_CEILING; y >= SCAN_FLOOR; y--) {
                    blockPos.set(x, y, z);
                    Block block = chunk.getBlockState(blockPos).getBlock();

                    if (newBlocks.contains(block)) {
                        terrainAge = 2;
                        break scan;     //new terrain: nothing in the rest of the chunk can say otherwise
                    } else if (terrainAge < 1 && oldBlocks.contains(block)) {
                        terrainAge = 1;
                    }
                }
            }
        }

        chunkData().putTerrainAge(chunkPos, terrainAge);

        if (!seen) {
            if (terrainAge == 1) {
                chunkData().put1d12Goal(chunkPos, goalOffset(chunkPos));
                chat.debug("[ChunkAnalysis] 1.12 goal at " + chunkPos);
            } else if (terrainAge == 0) {
                chunkData().putAncientGoal(chunkPos, goalOffset(chunkPos));
                chat.debug("[ChunkAnalysis] ancient goal at " + chunkPos);
            }
        }
    }

    /**
     * Sweeps the goals off this chunk and its four neighbours wherever the whole neighbourhood has
     * been seen: a goal is where a trail reaches ground not loaded yet, and once that ground has
     * arrived the goal has done its job.
     */
    private void clearSurroundingGoals(ChunkPos chunkPos) {
        ChunkPos[] around = {
            chunkPos,
            new ChunkPos(chunkPos.x, chunkPos.z - 1),
            new ChunkPos(chunkPos.x + 1, chunkPos.z),
            new ChunkPos(chunkPos.x, chunkPos.z + 1),
            new ChunkPos(chunkPos.x - 1, chunkPos.z)
        };

        for (ChunkPos p : around) {
            if (borderingUnseen(p)) continue;

            chunkData().removeGoalRecent(p);
            chunkData().removeGoal1d12(p);
            chunkData().removeGoalAncient(p);
        }
    }

    //--- the tick ------------------------------------------------------------------------------------------

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        forgetOtherWorlds();
        ArrayList<ChunkPos> pending = toProcess;
        toProcess = new ArrayList<>();

        long now = System.nanoTime();
        long sinceLast = lastAnalysisNanos == 0 ? 50_000_000L : Math.min(now - lastAnalysisNanos, ANALYSIS_MAX_INTERVAL_NANOS);
        lastAnalysisNanos = now;

        boolean budgeted = pending.size() > ANALYSIS_BURST_CHUNKS;

        if (!budgeted) {
            backlogSinceNanos = 0;
        } else if (backlogSinceNanos == 0) {
            backlogSinceNanos = now;
        }

        long deadline = now + (long) (sinceLast * analysisTimeShare(now));

        ArrayList<ChunkPos> processed = new ArrayList<>();
        int next = 0;

        while (next < pending.size()) {
            if (budgeted && !processed.isEmpty() && System.nanoTime() > deadline) break;

            ChunkPos pos = pending.get(next++);

            //a chunk that unloaded while it waited would read as solid air; it is queued again when it loads again
            if (!mc.world.getChunkManager().isChunkLoaded(pos.x, pos.z)) {
                droppedChunks++;
                continue;
            }

            analyzeChunk(pos);
            processed.add(pos);
        }

        //what did not fit waits at the front of the queue
        if (next < pending.size()) {
            ArrayList<ChunkPos> rest = new ArrayList<>(pending.subList(next, pending.size()));
            rest.addAll(toProcess);
            toProcess = rest;
        }

        if (droppedChunks > 0 && (lastDropReportNanos == 0 || now - lastDropReportNanos >= DROP_REPORT_INTERVAL_NANOS)) {
            HighwayScanAddon.LOG.warn("ChunkAnalysis: {} chunks unloaded before they could be analysed, {} still queued", droppedChunks, toProcess.size());
            droppedChunks = 0;
            lastDropReportNanos = now;
        }

        for (ChunkPos pos : processed) clearSurroundingGoals(pos);
    }
}
