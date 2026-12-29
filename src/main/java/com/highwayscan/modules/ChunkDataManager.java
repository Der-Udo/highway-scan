package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.highwayscan.HighwayScanAddon;
import com.highwayscan.data.ChunkDataRegion;
import com.highwayscan.data.ChunkPosSerializable;
import com.highwayscan.data.RegionPos;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.orbit.EventHandler;
import com.highwayscan.utils.ChunkLoading;
import net.minecraft.util.math.ChunkPos;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps the chunk data in memory, one {@link ChunkDataRegion} per 32x32 chunks and dimension, and
 * saves and loads the regions as JSON files under {@code addon-chunk-data/<Dimension>/}.
 *
 * Regions further than region-max-dist from the account are written and dropped from memory;
 * regions within it are read back in. Everything else -- which chunk is a trail, what the edge scan
 * counted along its borders, where the goals are -- is written and read through the put/get
 * accessors below by ChunkAnalysis and the hunt.
 */
public class ChunkDataManager extends Module {
    public static final String DATA_DIR = "addon-chunk-data";

    //ticks between two sweeps of the resident regions
    private static final int SWEEP_INTERVAL = 50;

    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    private final Setting<Integer> regionMaxDist = sgGeneral.add(new IntSetting.Builder()
        .name("region-max-dist")
        .description("A region further than this from the account is saved and unloaded; regions nearer are kept in memory. Distance in blocks.")
        .defaultValue(6500)
        .min(0)
        .sliderMax(30000)
        .build()
    );

    private final Setting<Boolean> saveRegions = sgGeneral.add(new BoolSetting.Builder()
        .name("save-regions")
        .description("Write region files to " + DATA_DIR + "/ on disk. Off: regions only live in memory and are gone once unloaded or the game closes. Files already on disk are left alone.")
        .defaultValue(true)
        .build()
    );

    //a failed save is the only thing this module says
    private final ChatLog chat = ChatLog.importantOnly(this);

    public ChunkDataManager() {
        super(HighwayScanAddon.CATEGORY, "chunk-data-manager", "Saves and loads the chunk data (terrain age, old chunks, chunk edges and trail goals) as region files.");

        //the region writer is a daemon thread, so it would die with the JVM -- what is still in
        //memory when the game closes is queued, and whatever is queued gets written first
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            saveAll();
            drainRegionWriter();
        }, "addon-chunk-data-writer-drain"));
    }

    public final ConcurrentHashMap<RegionPos, ChunkDataRegion> regionListOverworld = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<RegionPos, ChunkDataRegion> regionListNether = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<RegionPos, ChunkDataRegion> regionListEnd = new ConcurrentHashMap<>();

    public ConcurrentHashMap<RegionPos, ChunkDataRegion> getDimensionRegionList(Dimension dimension) {
        return switch (dimension) {
            case Nether -> regionListNether;
            case Overworld -> regionListOverworld;
            case End -> regionListEnd;
        };
    }

    //--- the goal data version ---------------------------------------------------------------------
    //
    //Bumped by every write that can change what the goal maps hold and by every region coming into
    //or leaving memory. The accumulated goal maps (TrailGoals) remember the version they were built
    //at and rebuild once it differs.
    private final AtomicLong goalDataVersion = new AtomicLong();

    public long goalDataVersion() {
        return goalDataVersion.get();
    }

    private void goalDataChanged() {
        goalDataVersion.incrementAndGet();
    }

    //--- regions in memory -------------------------------------------------------------------------

    public ChunkDataRegion accessRegion(ChunkPos chunkPos) {
        return accessRegion(chunkPos, PlayerUtils.getDimension());
    }

    /**
     * The region holding this chunk, made resident if it is not: back from the evicted-but-unsaved
     * set, read synchronously from its file when it lies within the sweep's range, or else an empty
     * placeholder that an async load merges the file into once it has been read.
     */
    public ChunkDataRegion accessRegion(ChunkPos chunkPos, Dimension dimension) {
        RegionPos regionPos = new RegionPos(chunkPos);
        var regionList = getDimensionRegionList(dimension);

        ChunkDataRegion region = regionList.get(regionPos);
        if (region != null) return region;

        if (evictedUnsaved.containsKey(regionKey(regionPos, dimension)) || sweepWouldLoad(regionPos, dimension)) {
            region = loadIntoMemory(regionPos, dimension);
        }

        if (region == null) {
            region = new ChunkDataRegion(regionPos, dimension);

            //if another thread got a copy in first, that one stays: it may hold data already
            ChunkDataRegion raced = regionList.putIfAbsent(regionPos, region);
            if (raced != null) return raced;

            goalDataChanged();
            loadRegionAsync(regionPos, dimension);
        }

        return region;
    }

    /**
     * Makes a region resident from what this machine has on disk, synchronously. Returns the region
     * now resident, or null when there is nothing on disk for it.
     */
    private ChunkDataRegion loadIntoMemory(RegionPos regionPos, Dimension dimension) {
        var regionList = getDimensionRegionList(dimension);

        ChunkDataRegion region = evictedUnsaved.remove(regionKey(regionPos, dimension));
        if (region == null) region = loadRegion(regionPos, dimension);
        if (region == null) return null;

        ChunkDataRegion resident = regionList.putIfAbsent(regionPos, region);
        if (resident != null) return resident;

        goalDataChanged();
        return region;
    }

    private final Set<String> loadingRegions = ConcurrentHashMap.newKeySet();

    private static String regionKey(RegionPos regionPos, Dimension dimension) {
        return dimension.name() + ":" + regionPos;
    }

    private void loadRegionAsync(RegionPos regionPos, Dimension dimension) {
        String key = regionKey(regionPos, dimension);
        if (!loadingRegions.add(key)) return;

        MeteorExecutor.execute(() -> {
            try {
                ChunkDataRegion loaded = loadRegion(regionPos, dimension);
                if (loaded == null) return;

                ChunkDataRegion current = getDimensionRegionList(dimension).get(regionPos);
                if (current != null) {
                    current.mergeFrom(loaded);
                } else {
                    getDimensionRegionList(dimension).put(regionPos, loaded);
                }
                goalDataChanged();
            } finally {
                loadingRegions.remove(key);
            }
        });
    }

    /**
     * Whether the sweep would load this region if it ran now: within region-max-dist of the account,
     * in the account's own dimension.
     */
    private boolean sweepWouldLoad(RegionPos regionPos, Dimension dimension) {
        if (mc.player == null || dimension != PlayerUtils.getDimension()) return false;

        int regionRange = regionRange();
        int centerX = Math.floorDiv((int) Math.floor(mc.player.getX()), RegionPos.REGION_SIZE * 16);
        int centerZ = Math.floorDiv((int) Math.floor(mc.player.getZ()), RegionPos.REGION_SIZE * 16);

        return Math.abs(regionPos.regX - centerX) <= regionRange && Math.abs(regionPos.regZ - centerZ) <= regionRange;
    }

    //ceiling, not floor: a floored range under-covers region-max-dist
    private int regionRange() {
        return (regionMaxDist.get() + (RegionPos.REGION_SIZE * 16) - 1) / (RegionPos.REGION_SIZE * 16);
    }

    //whether the server has put the account somewhere yet -- until its position packet lands the
    //account stands at 0,0,0 and a sweep from there would load and unload the wrong regions
    private boolean playerPositioned() {
        return ChunkLoading.playerPlaced();
    }

    /** Saves and drops the regions out of range, loads the ones in range, in the account's dimension. */
    private void sweepRegions() {
        if (!playerPositioned()) return;

        Dimension dimension = PlayerUtils.getDimension();
        var regionList = getDimensionRegionList(dimension);
        Set<RegionPos> loaded = ConcurrentHashMap.newKeySet();

        for (ChunkDataRegion region : regionList.values()) {
            //the same test the loading below uses, so a region is never dropped and read straight back
            if (!sweepWouldLoad(region.regionPos, dimension)) {
                evict(region, dimension);
            } else {
                loaded.add(region.regionPos);
            }
        }

        int regionRange = regionRange();
        int centerX = Math.floorDiv((int) Math.floor(mc.player.getX()), RegionPos.REGION_SIZE * 16);
        int centerZ = Math.floorDiv((int) Math.floor(mc.player.getZ()), RegionPos.REGION_SIZE * 16);

        for (int i = centerX - regionRange; i <= centerX + regionRange; i++) {
            for (int j = centerZ - regionRange; j <= centerZ + regionRange; j++) {
                RegionPos regionPos = new RegionPos(i, j);
                if (!loaded.contains(regionPos)) loadIntoMemory(regionPos, dimension);
            }
        }
    }

    //--- writing region files, off the client thread ------------------------------------------------

    //one thread, so two saves of the same region never land out of order
    private final ExecutorService regionWriter = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "addon-chunk-data-writer");
        thread.setDaemon(true);
        return thread;
    });

    //saves queued or running, per region
    private final ConcurrentHashMap<String, Integer> outstandingWrites = new ConcurrentHashMap<>();

    //regions the sweep has taken out of memory whose save has not landed yet
    private final ConcurrentHashMap<String, ChunkDataRegion> evictedUnsaved = new ConcurrentHashMap<>();

    //SHA-256 of the JSON last written for each region this session, so an unchanged region is not rewritten
    private final ConcurrentHashMap<String, byte[]> writtenDigests = new ConcurrentHashMap<>();

    /** Takes a region out of memory with its save queued; false while an async load is still merging into it. */
    private boolean evict(ChunkDataRegion region, Dimension dimension) {
        String key = regionKey(region.regionPos, dimension);
        if (loadingRegions.contains(key)) return false;

        queueWrite(key, region, dimension, true);
        goalDataChanged();
        return true;
    }

    private void queueWrite(String key, ChunkDataRegion region, Dimension dimension, boolean evicting) {
        outstandingWrites.merge(key, 1, Integer::sum);

        if (evicting) {
            evictedUnsaved.put(key, region);
            getDimensionRegionList(dimension).remove(region.regionPos, region);
        }

        Runnable write = () -> {
            boolean written = false;
            try {
                written = writeRegionFile(key, region, dimension);
            } finally {
                finishWrite(key, dimension, written);
            }
        };

        try {
            regionWriter.execute(write);
        } catch (RejectedExecutionException e) {
            //the writer has been shut down, the game is closing: write it here rather than lose it
            write.run();
        }
    }

    private void finishWrite(String key, Dimension dimension, boolean written) {
        outstandingWrites.compute(key, (k, outstanding) -> {
            if (outstanding == null || outstanding <= 1) {
                ChunkDataRegion unsaved = evictedUnsaved.get(k);

                //a failed last write puts the region back into memory for the next sweep to try again
                if (!written && unsaved != null) {
                    getDimensionRegionList(dimension).putIfAbsent(unsaved.regionPos, unsaved);
                    goalDataChanged();
                }

                evictedUnsaved.remove(k);
                return null;
            }

            return outstanding - 1;
        });
    }

    private static Path regionDir(Dimension dimension) {
        return Paths.get(DATA_DIR, dimension.toString());
    }

    private static Path regionFile(RegionPos regionPos, Dimension dimension) {
        return regionDir(dimension).resolve(regionPos.toString() + ".json");
    }

    /** Serializes a region and puts it on disk, unless it is exactly what was last written for it. */
    private boolean writeRegionFile(String key, ChunkDataRegion region, Dimension dimension) {
        if (!saveRegions.get()) return true;

        String json = regionToJson(region);
        if (json == null) return false;

        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        byte[] digest = sha256(bytes);

        if (digest != null && Arrays.equals(digest, writtenDigests.get(key))) return true;

        try {
            Files.createDirectories(regionDir(dimension));

            Path file = regionFile(region.regionPos, dimension);
            Path temp = regionDir(dimension).resolve(region.regionPos.toString() + ".json.tmp");

            //written beside the real file and moved over it, so a crash leaves the previous file whole
            Files.write(temp, bytes);

            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }

            if (digest != null) writtenDigests.put(key, digest);
            return true;
        } catch (IOException e) {
            HighwayScanAddon.LOG.error("ChunkDataManager: could not write region {}", key, e);
            mc.execute(() -> chat.important("[ChunkData] saving a region failed, see the log"));
            return false;
        }
    }

    private static String regionToJson(ChunkDataRegion region) {
        StringWriter out = new StringWriter();

        try (JsonWriter writer = new JsonWriter(out)) {
            region.writeJson(writer);
        } catch (IOException e) {
            HighwayScanAddon.LOG.error("ChunkDataManager: could not serialize region {}", region.regionPos, e);
            return null;
        }

        return out.toString();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    private void drainRegionWriter() {
        regionWriter.shutdown();

        try {
            regionWriter.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reads a region's file, or null when there is none. */
    private ChunkDataRegion loadRegion(RegionPos regionPos, Dimension dimension) {
        Path file = regionFile(regionPos, dimension);
        if (!Files.exists(file)) return null;

        try (JsonReader reader = new JsonReader(new BufferedReader(new FileReader(file.toFile())))) {
            return ChunkDataRegion.fromJson(reader, regionPos, dimension);
        } catch (IOException | RuntimeException e) {
            HighwayScanAddon.LOG.error("ChunkDataManager: could not read region file {}", file, e);
            return null;
        }
    }

    /** Queues a resident region to be written; false when it is not resident or still being loaded. */
    private boolean saveRegion(RegionPos regionPos, Dimension dimension) {
        String key = regionKey(regionPos, dimension);
        if (loadingRegions.contains(key)) return false;

        ChunkDataRegion region = getDimensionRegionList(dimension).get(regionPos);
        if (region == null) return false;

        queueWrite(key, region, dimension, false);
        return true;
    }

    private void saveAll() {
        for (Dimension dimension : Dimension.values()) {
            for (ChunkDataRegion region : getDimensionRegionList(dimension).values()) {
                saveRegion(region.regionPos, dimension);
            }
        }
    }

    //--- put / get -------------------------------------------------------------------------------------

    public int getTerrainAge(ChunkPos chunkPos) {
        return accessRegion(chunkPos).terrainAge.getOrDefault(new ChunkPosSerializable(chunkPos), -1);
    }

    public void putTerrainAge(ChunkPos chunkPos, int age) {
        accessRegion(chunkPos).terrainAge.put(new ChunkPosSerializable(chunkPos), age);
    }

    /** Whether the analysis has read this chunk before: anything above -1 is ground this machine has had in hand. */
    public boolean seen(ChunkPos chunkPos) {
        return getTerrainAge(chunkPos) > -1;
    }

    public int getOldChunk(ChunkPos chunkPos) {
        return accessRegion(chunkPos).oldChunks.getOrDefault(new ChunkPosSerializable(chunkPos), -1);
    }

    public void putOldChunk(ChunkPos chunkPos, int val) {
        accessRegion(chunkPos).oldChunks.putIfAbsent(new ChunkPosSerializable(chunkPos), val);
        goalDataChanged();
    }

    private static boolean insideWorld(ChunkPos chunkPos) {
        return Math.abs(chunkPos.x) <= 30_000_000 / 16 && Math.abs(chunkPos.z) <= 30_000_000 / 16;
    }

    public void putRecentGoal(ChunkPos chunkPos, int val) {
        if (!insideWorld(chunkPos)) return;
        accessRegion(chunkPos).goalsRecent.put(new ChunkPosSerializable(chunkPos), val);
        goalDataChanged();
    }

    public void put1d12Goal(ChunkPos chunkPos, int val) {
        if (!insideWorld(chunkPos)) return;
        accessRegion(chunkPos).goals1d12.put(new ChunkPosSerializable(chunkPos), val);
        goalDataChanged();
    }

    public void putAncientGoal(ChunkPos chunkPos, int val) {
        if (!insideWorld(chunkPos)) return;
        accessRegion(chunkPos).goalsAncient.put(new ChunkPosSerializable(chunkPos), val);
        goalDataChanged();
    }

    public void removeGoalRecent(ChunkPos chunkPos) {
        if (accessRegion(chunkPos).goalsRecent.remove(new ChunkPosSerializable(chunkPos)) != null) goalDataChanged();
    }

    public void removeGoal1d12(ChunkPos chunkPos) {
        if (accessRegion(chunkPos).goals1d12.remove(new ChunkPosSerializable(chunkPos)) != null) goalDataChanged();
    }

    public void removeGoalAncient(ChunkPos chunkPos) {
        if (accessRegion(chunkPos).goalsAncient.remove(new ChunkPosSerializable(chunkPos)) != null) goalDataChanged();
    }

    //--- the edge scan ---------------------------------------------------------------------------------
    //
    //A border is kept once, under the chunk on its west or north side: wallEast under (x, z) is the
    //border between (x, z) and (x + 1, z), wallSouth the one between (x, z) and (x, z + 1). The value
    //is the size of the largest connected piece of wall face the edge scan measured on the border.

    /** The wall piece size measured on the border east or south of a chunk, -1 while it has not been scanned. */
    public int getWall(ChunkPos chunkPos, boolean east) {
        ChunkDataRegion region = accessRegion(chunkPos);
        return (east ? region.wallEast : region.wallSouth).getOrDefault(new ChunkPosSerializable(chunkPos), -1);
    }

    /** Writes the wall piece size measured on the border east or south of a chunk. */
    public void putWall(ChunkPos chunkPos, boolean east, int size) {
        ChunkDataRegion region = accessRegion(chunkPos);
        (east ? region.wallEast : region.wallSouth).put(new ChunkPosSerializable(chunkPos), size);
    }

    //--- the phase trail -------------------------------------------------------------------------------
    //
    //goalsPhase holds PHASE_DETECTED for a chunk the edge scan found a seam at, negated once the
    //account has been there, so the chunk stays on the map but is no goal any more.
    public static final int PHASE_DETECTED = 2;

    /** A chunk's phase value, 0 when it has none: positive a goal, negative a visited one. */
    public int getPhaseGoal(ChunkPos chunkPos) {
        return accessRegion(chunkPos).goalsPhase.getOrDefault(new ChunkPosSerializable(chunkPos), 0);
    }

    public void putPhaseGoal(ChunkPos chunkPos, int value) {
        if (!insideWorld(chunkPos)) return;
        accessRegion(chunkPos).goalsPhase.put(new ChunkPosSerializable(chunkPos), value);
        goalDataChanged();
    }

    /**
     * Every phase goal within a radius of a point, in the account's dimension, marked visited: no
     * goal any more, but still a known piece of the trail. Returns how many were.
     */
    public int markPhaseVisitedWithin(double x, double z, double radius) {
        Dimension dimension = PlayerUtils.getDimension();
        int chunkRadius = (int) Math.ceil(radius / 16) + 1;
        int centreChunkX = Math.floorDiv((int) Math.floor(x), 16);
        int centreChunkZ = Math.floorDiv((int) Math.floor(z), 16);

        int marked = 0;
        for (int regX = RegionPos.toRegionCoord(centreChunkX - chunkRadius); regX <= RegionPos.toRegionCoord(centreChunkX + chunkRadius); regX++) {
            for (int regZ = RegionPos.toRegionCoord(centreChunkZ - chunkRadius); regZ <= RegionPos.toRegionCoord(centreChunkZ + chunkRadius); regZ++) {
                ChunkDataRegion region = accessRegion(new ChunkPos(RegionPos.toChunkCoords(regX), RegionPos.toChunkCoords(regZ)), dimension);
                marked += markVisitedWithin(region.goalsPhase, x, z, radius);
            }
        }

        if (marked > 0) goalDataChanged();
        return marked;
    }

    private static int markVisitedWithin(ConcurrentHashMap<ChunkPosSerializable, Integer> goals, double x, double z, double radius) {
        int marked = 0;
        for (Map.Entry<ChunkPosSerializable, Integer> entry : goals.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            ChunkPos chunk = entry.getKey().toChunkPos();
            if (Math.hypot(chunk.getCenterX() - x, chunk.getCenterZ() - z) > radius) continue;
            goals.put(entry.getKey(), -entry.getValue());
            marked++;
        }
        return marked;
    }

    /**
     * Every goal of every source within a radius of a point, in the account's dimension, taken out
     * -- phase goals marked visited instead, since a phase chunk stays a piece of its trail -- the
     * hunt's sweep at the investigate radius. The regions the radius reaches are made resident
     * first, so no goal escapes by lying in one still on disk. Returns how many went.
     */
    public int removeGoalsWithin(double x, double z, double radius) {
        Dimension dimension = PlayerUtils.getDimension();
        int chunkRadius = (int) Math.ceil(radius / 16) + 1;
        int centreChunkX = Math.floorDiv((int) Math.floor(x), 16);
        int centreChunkZ = Math.floorDiv((int) Math.floor(z), 16);

        int removed = 0;
        for (int regX = RegionPos.toRegionCoord(centreChunkX - chunkRadius); regX <= RegionPos.toRegionCoord(centreChunkX + chunkRadius); regX++) {
            for (int regZ = RegionPos.toRegionCoord(centreChunkZ - chunkRadius); regZ <= RegionPos.toRegionCoord(centreChunkZ + chunkRadius); regZ++) {
                ChunkDataRegion region = accessRegion(new ChunkPos(RegionPos.toChunkCoords(regX), RegionPos.toChunkCoords(regZ)), dimension);
                removed += removeWithin(region.goalsRecent, x, z, radius);
                removed += removeWithin(region.goals1d12, x, z, radius);
                removed += removeWithin(region.goalsAncient, x, z, radius);
                removed += markVisitedWithin(region.goalsPhase, x, z, radius);
            }
        }

        if (removed > 0) goalDataChanged();
        return removed;
    }

    private static int removeWithin(ConcurrentHashMap<ChunkPosSerializable, Integer> goals, double x, double z, double radius) {
        int before = goals.size();
        goals.keySet().removeIf(key -> {
            ChunkPos chunk = key.toChunkPos();
            return Math.hypot(chunk.getCenterX() - x, chunk.getCenterZ() - z) <= radius;
        });
        return before - goals.size();
    }

    //--- the tick --------------------------------------------------------------------------------------

    private int tickCounter = 0;
    private boolean sweepPending = false;

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        tickCounter++;

        if (sweepPending && playerPositioned()) {
            sweepPending = false;
            sweepRegions();
        }

        if (tickCounter % SWEEP_INTERVAL == 0) sweepRegions();
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        //the world is gone with the account: what is in memory goes to disk now, not at the next sweep
        saveAll();
    }

    @Override
    public void onActivate() {
        //Meteor calls this at every world join, before the server has said where the account is;
        //the tick runs the sweep as soon as there is a position to sweep around
        sweepPending = true;
    }

    @Override
    public void onDeactivate() {
        saveAll();
    }
}
