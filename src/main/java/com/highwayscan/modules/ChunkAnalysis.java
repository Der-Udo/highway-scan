package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.data.TrailGoals;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import com.highwayscan.utils.ChunkLoading;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.sound.SoundEvents;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Reads every chunk as it arrives and writes down what the hunt follows.
 *
 * Two facts per chunk. Whether it had already been generated when it arrived -- read off the chunk
 * packet's palette, since a freshly generated chunk's palette carries no entries for blocks that
 * are not in it -- which is the recent trail: ground somebody has had loaded since 1.19. And the
 * terrain age -- which marker blocks, introduced by known game updates, the chunk's blocks hold --
 * which tells 1.12 ground and ancient ground from the current generator's.
 *
 * And, in the nether and the overworld, the edge scan: every border between two loaded chunks is
 * looked along for a wall face standing exactly on it -- solid on one side, open (air, lava, water)
 * on the other, in one connected piece of blocks. Terrain that stops dead at a chunk border is a seam -- the chunk on one side was
 * generated at another time than the one on the other -- and a chunk with a seam on its border
 * (among 1.19+ ground two chunks out on every side, with filter-1-12-trail-edges) is a phase chunk:
 * a piece of a phase trail, a run of chunks
 * generated at another time than all the ground around them, which is the footprint of whoever had
 * them loaded. A phase chunk is a goal where it lies.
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

    // Edge scan

    private final SettingGroup sgEdge = settings.createGroup("Edge scan");

    public final Setting<Boolean> edgeScan = sgEdge.add(new BoolSetting.Builder()
        .name("edge-scan")
        .description("Look along every border between two loaded chunks, in the nether and the overworld, for a wall face standing exactly on it: solid on one side, open on the other (air, lava, water or the plants that grow in water), in one connected piece of more than the dimension's edge-wall-size blocks. Terrain that stops dead at a chunk border is a seam -- ground generated at another time than its neighbour -- which is what a phase trail leaves behind.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> edgeWallSizeNether = sgEdge.add(new IntSetting.Builder()
        .name("edge-wall-size-nether")
        .description("In the nether, more than this many connected blocks of wall face on one border make a seam. What is measured is the largest connected piece on the border, y 14 to 119.")
        .defaultValue(240)
        .min(1)
        .sliderRange(10, 1000)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<Integer> edgeWallSizeOverworld = sgEdge.add(new IntSetting.Builder()
        .name("edge-wall-size-overworld")
        .description("In the overworld, more than this many connected blocks of wall face on one border make a seam. What is measured is the largest connected piece on the border, from y 48 up to the top of the chunk's blocks: the ground below, caves and all, is left out.")
        .defaultValue(120)
        .min(1)
        .sliderRange(10, 500)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<List<Block>> edgeWallIgnoredBlocks = sgEdge.add(new BlockListSetting.Builder()
        .name("edge-wall-ignored-blocks")
        .description("Blocks of the generated structures: a position with one of them on either side of the border is no wall face, since bastions, fortresses, ocean monuments, ancient cities and strongholds have straight walls too.")
        .defaultValue(Blocks.NETHER_BRICKS, Blocks.CRACKED_NETHER_BRICKS, Blocks.CHISELED_NETHER_BRICKS, Blocks.RED_NETHER_BRICKS,
            Blocks.NETHER_BRICK_FENCE, Blocks.NETHER_BRICK_STAIRS, Blocks.NETHER_BRICK_SLAB, Blocks.NETHER_BRICK_WALL,
            Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS, Blocks.POLISHED_BLACKSTONE,
            Blocks.CHISELED_POLISHED_BLACKSTONE, Blocks.POLISHED_BLACKSTONE_BRICK_SLAB, Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS,
            Blocks.POLISHED_BLACKSTONE_BRICK_WALL, Blocks.POLISHED_BLACKSTONE_SLAB, Blocks.POLISHED_BLACKSTONE_STAIRS,
            Blocks.POLISHED_BLACKSTONE_WALL, Blocks.BLACKSTONE_SLAB, Blocks.BLACKSTONE_STAIRS, Blocks.BLACKSTONE_WALL,
            Blocks.GILDED_BLACKSTONE, Blocks.CHAIN,
            Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE, Blocks.SEA_LANTERN,
            Blocks.DEEPSLATE_BRICKS, Blocks.CRACKED_DEEPSLATE_BRICKS, Blocks.DEEPSLATE_TILES, Blocks.CRACKED_DEEPSLATE_TILES,
            Blocks.POLISHED_DEEPSLATE, Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<Boolean> filter1d12TrailEdges = sgEdge.add(new BoolSetting.Builder()
        .name("filter-1-12-trail-edges")
        .description("Keep the edges of the old world out: a seam against 1.12 or ancient ground is the border of terrain the 1.12 and ancient trails already follow, so with this on a seam only makes a phase chunk when the chunk and the 5x5 of chunks around it -- two chunks out on every side -- are all 1.19+ terrain.")
        .defaultValue(false)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<Boolean> pingPhaseTrails = sgEdge.add(new BoolSetting.Builder()
        .name("ping-phase-trails")
        .description("A chime when a phase chunk is found.")
        .defaultValue(false)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<Boolean> renderWallFaces = sgEdge.add(new BoolSetting.Builder()
        .name("render-wall-faces")
        .description("Draws, in the world, the group of blocks the scan measured on each border scanned since the module was switched on: the largest connected piece of wall face on it, as panes on the border plane, in wall-seam-color where it made a seam and in wall-piece-color where it fell short of the dimension's edge-wall-size.")
        .defaultValue(false)
        .visible(edgeScan::get)
        .build()
    );

    private final Setting<Integer> wallFaceMinSize = sgEdge.add(new IntSetting.Builder()
        .name("wall-face-min-size")
        .description("Pieces of fewer blocks than this are not drawn.")
        .defaultValue(1)
        .min(1)
        .sliderRange(1, 500)
        .visible(() -> edgeScan.get() && renderWallFaces.get())
        .build()
    );

    private final Setting<Integer> wallFaceDistance = sgEdge.add(new IntSetting.Builder()
        .name("wall-face-distance")
        .description("Pieces on borders further than this many blocks from the account are not drawn.")
        .defaultValue(128)
        .min(16)
        .sliderRange(16, 512)
        .visible(() -> edgeScan.get() && renderWallFaces.get())
        .build()
    );

    private final Setting<ShapeMode> wallFaceShapeMode = sgEdge.add(new EnumSetting.Builder<ShapeMode>()
        .name("wall-face-shape-mode")
        .description("How the panes are drawn: filled, outlined, or both.")
        .defaultValue(ShapeMode.Both)
        .visible(() -> edgeScan.get() && renderWallFaces.get())
        .build()
    );

    private final Setting<SettingColor> wallSeamColor = sgEdge.add(new ColorSetting.Builder()
        .name("wall-seam-color")
        .description("Color of a piece that made a seam; the filled panes take a third of the alpha.")
        .defaultValue(new SettingColor(120, 255, 150, 160))
        .visible(() -> edgeScan.get() && renderWallFaces.get())
        .build()
    );

    private final Setting<SettingColor> wallPieceColor = sgEdge.add(new ColorSetting.Builder()
        .name("wall-piece-color")
        .description("Color of a piece under the dimension's edge-wall-size; the filled panes take a third of the alpha.")
        .defaultValue(new SettingColor(255, 255, 255, 90))
        .visible(() -> edgeScan.get() && renderWallFaces.get())
        .build()
    );

    //every goal chunk the analysis writes down is routine, one line per chunk; a phase chunk found
    //is the one finding of its own worth telling
    private final ChatLog chat = ChatLog.both(this);

    private ChunkDataManager chunkData;

    private ChunkDataManager chunkData() {
        if (chunkData == null) chunkData = Modules.get().get(ChunkDataManager.class);
        return chunkData;
    }

    public ChunkAnalysis() {
        super(HighwayScanAddon.CATEGORY, "chunk-analysis", "Analyses incoming chunks: old or new, how old the terrain is, and whether their borders are seams (the edge scan).");
    }

    //--- the queue --------------------------------------------------------------------------------------

    private ArrayList<ChunkPos> toProcess = new ArrayList<>();

    //the world the queued chunks were loaded in -- see forgetOtherWorlds()
    private WeakReference<ClientWorld> queueWorld = new WeakReference<>(null);

    /** Empties the queue once the world has changed under it: a join, a respawn, a portal. */
    private void forgetOtherWorlds() {
        if (queueWorld.get() != mc.world) {
            toProcess.clear();
            wallPieces.clear();
            queueWorld = new WeakReference<>(mc.world);
        }
    }

    //the column every scan walks: the nether's playable column, bedrock floor to roof
    private static final int SCAN_FLOOR = 0;
    private static final int SCAN_CEILING = 127;

    //the terrain age analyzeChunk writes for ground with a 1.19+ marker block
    private static final int TERRAIN_AGE_NEW = 2;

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
        wallPieces.clear();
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

        scanEdges(chunkPos, chunk);
    }

    //--- the edge scan: seams between neighbouring chunks ----------------------------------------------

    //the column looked along a border in the nether: above the bedrock floor, below the roof's bedrock
    private static final int NETHER_EDGE_FLOOR = 14;
    private static final int NETHER_EDGE_CEILING = 119;

    //in the overworld the column starts at y 48 -- the ground below, caves and all, is left out --
    //and ends at the top of the highest section either chunk has blocks in
    private static final int OVERWORLD_EDGE_FLOOR = 48;

    private final BlockPos.Mutable edgePos1 = new BlockPos.Mutable();
    private final BlockPos.Mutable edgePos2 = new BlockPos.Mutable();

    //an unbroken vertical stretch of wall face in one border column, the column named by its block
    //on the border's west or north side
    private record Run(int x, int z, int yStart, int yEnd) {}

    //what one border scan measured: the largest connected piece of wall face on the border, as its
    //size and the runs it is made of, under the chunk on the border's west or north side and
    //whether the border is that chunk's east one (else its south one)
    private record WallPiece(ChunkPos chunk, boolean east, int size, List<Run> runs) {}

    private record BorderKey(int x, int z, boolean east) {}

    //the pieces measured since the module was switched on, what render-wall-faces draws; pruned to
    //the loaded area as the account moves, cleared with the world
    private final Map<BorderKey, WallPiece> wallPieces = new HashMap<>();

    /**
     * Scans the borders between a chunk and whichever of its four neighbours are loaded, each border
     * once: the size of the largest wall piece on it goes into the chunk data under the chunk on the
     * border's west or north side. Then the chunk and the 5x5 around it are judged as phase chunks
     * -- this chunk's terrain age may have been the last one a chunk up to two away waited for.
     * Nether and overworld.
     */
    private void scanEdges(ChunkPos pos, WorldChunk chunk) {
        if (!edgeScan.get() || PlayerUtils.getDimension() == Dimension.End) return;

        int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] side : sides) {
            int nx = pos.x + side[0];
            int nz = pos.z + side[1];
            if (!mc.world.getChunkManager().isChunkLoaded(nx, nz)) continue;

            WorldChunk neighbour = mc.world.getChunk(nx, nz);
            if (neighbour.isEmpty()) continue;

            //the border is kept under the chunk on its west or north side, which is this one for the
            //east and south borders and the neighbour for the west and north ones
            boolean east = side[0] != 0;
            boolean thisIsFirst = side[0] > 0 || side[1] > 0;
            WorldChunk first = thisIsFirst ? chunk : neighbour;
            WorldChunk second = thisIsFirst ? neighbour : chunk;
            ChunkPos key = first.getPos();

            if (chunkData().getWall(key, east) >= 0) continue;

            WallPiece piece = scanBorder(first, second, east);
            chunkData().putWall(key, east, piece.size());
            wallPieces.put(new BorderKey(key.x, key.z, east), piece);
        }

        for (int dx = -PHASE_NEW_TERRAIN_RADIUS; dx <= PHASE_NEW_TERRAIN_RADIUS; dx++) {
            for (int dz = -PHASE_NEW_TERRAIN_RADIUS; dz <= PHASE_NEW_TERRAIN_RADIUS; dz++) {
                checkPhase(new ChunkPos(pos.x + dx, pos.z + dz));
            }
        }
    }

    /**
     * One border, column pair by column pair: the chunk on the west or north side against the one
     * on the east or south side, along the dimension's column. The positions where exactly one side
     * is open (air, lava, water or a water plant) are gathered -- a position with a structure's block on
     * either side is left out -- and the largest piece of them connected face to face is what the
     * border is measured by.
     */
    private WallPiece scanBorder(WorldChunk first, WorldChunk second, boolean east) {
        Set<Block> ignored = new HashSet<>(edgeWallIgnoredBlocks.get());
        Set<BlockPos> faces = new HashSet<>();

        ChunkPos firstPos = first.getPos();
        ChunkPos secondPos = second.getPos();

        int[] range = edgeRange(first, second);
        int floor = range[0];
        int ceiling = range[1];

        for (int i = 0; i < 16; i++) {
            int x1, z1, x2, z2;
            if (east) {
                x1 = firstPos.getEndX();
                x2 = secondPos.getStartX();
                z1 = z2 = firstPos.getStartZ() + i;
            } else {
                z1 = firstPos.getEndZ();
                z2 = secondPos.getStartZ();
                x1 = x2 = firstPos.getStartX() + i;
            }

            for (int y = floor; y <= ceiling; y++) {
                Block block1 = first.getBlockState(edgePos1.set(x1, y, z1)).getBlock();
                Block block2 = second.getBlockState(edgePos2.set(x2, y, z2)).getBlock();

                if (wallFace(block1, block2, ignored)) faces.add(new BlockPos(x1, y, z1));
            }
        }

        Set<BlockPos> largest = largestConnected(faces);
        return new WallPiece(firstPos, east, largest.size(), runs(largest));
    }

    //the column looked along: the nether's fixed band, or in the overworld from y 48 to the top of
    //the highest section either chunk has blocks in (nothing at all when both are empty)
    private int[] edgeRange(WorldChunk first, WorldChunk second) {
        if (PlayerUtils.getDimension() == Dimension.Nether) return new int[]{NETHER_EDGE_FLOOR, NETHER_EDGE_CEILING};

        int floor = OVERWORLD_EDGE_FLOOR;
        int ceiling = Math.max(topBlockY(first), topBlockY(second));
        return new int[]{floor, ceiling};
    }

    //the top block of the highest section a chunk has blocks in; under the world's bottom when it has none
    private static int topBlockY(WorldChunk chunk) {
        int section = chunk.getHighestNonEmptySection();
        if (section < 0) return chunk.getBottomY() - 1;
        return chunk.sectionIndexToCoord(section) * 16 + 15;
    }

    //air, lava, water or what grows in water: the open side of a wall face
    private static final Set<Block> OPEN_BLOCKS = Set.of(Blocks.AIR, Blocks.CAVE_AIR, Blocks.LAVA, Blocks.WATER,
        Blocks.BUBBLE_COLUMN, Blocks.KELP, Blocks.KELP_PLANT, Blocks.SEAGRASS, Blocks.TALL_SEAGRASS);

    private static boolean open(Block block) {
        return OPEN_BLOCKS.contains(block);
    }

    //a wall face on the border: one side open, the other solid, neither out of the world nor a structure's block
    private static boolean wallFace(Block block1, Block block2, Set<Block> ignored) {
        if (block1 == Blocks.VOID_AIR || block2 == Blocks.VOID_AIR) return false;
        if (ignored.contains(block1) || ignored.contains(block2)) return false;
        return open(block1) != open(block2);
    }

    /** The largest piece of a set of positions connected face to face. */
    static Set<BlockPos> largestConnected(Set<BlockPos> positions) {
        Set<BlockPos> largest = new HashSet<>();
        if (positions == null || positions.isEmpty()) return largest;

        Set<BlockPos> seen = new HashSet<>();
        BlockPos[] steps = {BlockPos.ORIGIN.east(), BlockPos.ORIGIN.west(), BlockPos.ORIGIN.up(), BlockPos.ORIGIN.down(), BlockPos.ORIGIN.south(), BlockPos.ORIGIN.north()};

        for (BlockPos start : positions) {
            if (!seen.add(start)) continue;

            Set<BlockPos> piece = new HashSet<>();
            Queue<BlockPos> queue = new ArrayDeque<>();
            queue.add(start);

            while (!queue.isEmpty()) {
                BlockPos at = queue.poll();
                piece.add(at);

                for (BlockPos step : steps) {
                    BlockPos next = at.add(step);
                    if (positions.contains(next) && seen.add(next)) queue.add(next);
                }
            }

            if (piece.size() > largest.size()) largest = piece;
        }

        return largest;
    }

    /** The vertical runs a piece is made of, one per unbroken stretch of a column, which is how it is drawn. */
    private static List<Run> runs(Set<BlockPos> piece) {
        List<BlockPos> sorted = new ArrayList<>(piece);
        sorted.sort(Comparator.<BlockPos>comparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ).thenComparingInt(BlockPos::getY));

        List<Run> runs = new ArrayList<>();
        Run current = null;

        for (BlockPos p : sorted) {
            if (current != null && current.x() == p.getX() && current.z() == p.getZ() && current.yEnd() + 1 == p.getY()) {
                current = new Run(current.x(), current.z(), current.yStart(), p.getY());
            } else {
                if (current != null) runs.add(current);
                current = new Run(p.getX(), p.getZ(), p.getY(), p.getY());
            }
        }
        if (current != null) runs.add(current);

        return runs;
    }

    //--- the phase trail -------------------------------------------------------------------------------

    //how far out, in chunks, filter-1-12-trail-edges wants 1.19+ ground around a phase chunk: 2 is the
    //5x5 around it, and the re-judgement after a scan reaches as far
    private static final int PHASE_NEW_TERRAIN_RADIUS = 2;

    //the dimension's wall size: more connected blocks of wall face than this on one border make a seam
    private int wallSize() {
        return PlayerUtils.getDimension() == Dimension.Nether ? edgeWallSizeNether.get() : edgeWallSizeOverworld.get();
    }

    /**
     * Whether a chunk is a phase chunk -- a wall piece of more than the dimension's edge-wall-size
     * blocks on its east or south border, the two kept under it, among 1.19+ ground when
     * filter-1-12-trail-edges asks for it -- and not known as one yet: written down and told. Judged from the chunk data, so a
     * chunk whose neighbours' terrain age was not in yet is judged again when they come in.
     */
    private void checkPhase(ChunkPos pos) {
        int current = chunkData().getPhaseGoal(pos);
        if (Math.abs(current) == ChunkDataManager.PHASE_DETECTED) return;

        int size = wallSize();
        int eastWall = chunkData().getWall(pos, true);
        int southWall = chunkData().getWall(pos, false);
        if (eastWall <= size && southWall <= size) return;

        if (filter1d12TrailEdges.get() && !newTerrainAround(pos)) return;

        //a chunk the account has been at stays visited, whatever it turns out to be now
        chunkData().putPhaseGoal(pos, current < 0 ? -ChunkDataManager.PHASE_DETECTED : ChunkDataManager.PHASE_DETECTED);

        String how = eastWall > size && southWall > size
            ? "wall faces of " + eastWall + " and " + southWall + " blocks on its east and south borders"
            : "a wall face of " + Math.max(eastWall, southWall) + " blocks on its " + (eastWall > size ? "east" : "south") + " border";
        chat.important("[ChunkAnalysis] phase chunk at " + pos + " (" + how + ")");
        HighwayScanAddon.LOG.info("ChunkAnalysis: phase chunk at {} ({})", pos, how);

        if (pingPhaseTrails.get()) {
            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.0f, 1.0f));
        }
    }

    //whether the chunk and the 5x5 around it are all known to be 1.19+ terrain; a chunk not analysed
    //yet says no, and the judgement is made again when it is
    private boolean newTerrainAround(ChunkPos pos) {
        for (int dx = -PHASE_NEW_TERRAIN_RADIUS; dx <= PHASE_NEW_TERRAIN_RADIUS; dx++) {
            for (int dz = -PHASE_NEW_TERRAIN_RADIUS; dz <= PHASE_NEW_TERRAIN_RADIUS; dz++) {
                if (chunkData().getTerrainAge(new ChunkPos(pos.x + dx, pos.z + dz)) != TERRAIN_AGE_NEW) return false;
            }
        }
        return true;
    }

    //--- the wall faces drawn --------------------------------------------------------------------------

    //half the thickness of the pane a run is drawn as, either side of the border plane
    private static final double PANE_HALF_THICKNESS = 0.02;

    //the measured pieces are pruned to the loaded area every so many ticks
    private static final int WALL_PRUNE_INTERVAL = 100;
    private int wallPruneCounter = 0;

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!renderWallFaces.get() || !edgeScan.get() || mc.player == null || wallPieces.isEmpty()) return;

        int seamSize = wallSize();
        int minSize = wallFaceMinSize.get();
        double maxDistance = wallFaceDistance.get();
        ShapeMode mode = wallFaceShapeMode.get();

        Color seamLines = wallSeamColor.get();
        Color pieceLines = wallPieceColor.get();
        Color seamSides = new Color(seamLines.r, seamLines.g, seamLines.b, seamLines.a / 3);
        Color pieceSides = new Color(pieceLines.r, pieceLines.g, pieceLines.b, pieceLines.a / 3);

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        for (WallPiece piece : wallPieces.values()) {
            if (piece.size() < minSize) continue;

            //the middle of the border: along the chunk's east edge, or along its south edge
            double borderX = piece.east() ? piece.chunk().getEndX() + 1 : piece.chunk().getCenterX();
            double borderZ = piece.east() ? piece.chunk().getCenterZ() : piece.chunk().getEndZ() + 1;
            if (Math.hypot(borderX - playerX, borderZ - playerZ) > maxDistance) continue;

            boolean seam = piece.size() > seamSize;
            Color sides = seam ? seamSides : pieceSides;
            Color lines = seam ? seamLines : pieceLines;

            for (Run run : piece.runs()) {
                if (piece.east()) {
                    double x = run.x() + 1;
                    event.renderer.box(x - PANE_HALF_THICKNESS, run.yStart(), run.z(), x + PANE_HALF_THICKNESS, run.yEnd() + 1, run.z() + 1, sides, lines, mode, 0);
                } else {
                    double z = run.z() + 1;
                    event.renderer.box(run.x(), run.yStart(), z - PANE_HALF_THICKNESS, run.x() + 1, run.yEnd() + 1, z + PANE_HALF_THICKNESS, sides, lines, mode, 0);
                }
            }
        }
    }

    //the pieces of borders no longer near: more than the view distance and two chunks from the account
    private void pruneWallPieces() {
        if (mc.player == null || wallPieces.isEmpty()) return;

        int keep = mc.options.getClampedViewDistance() + 2;
        int centreX = mc.player.getChunkPos().x;
        int centreZ = mc.player.getChunkPos().z;
        wallPieces.keySet().removeIf(key -> Math.abs(key.x() - centreX) > keep || Math.abs(key.z() - centreZ) > keep);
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
        if (++wallPruneCounter % WALL_PRUNE_INTERVAL == 0) pruneWallPieces();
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
