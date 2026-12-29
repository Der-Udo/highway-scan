package com.highwayscan.data;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.highwayscan.modules.ChunkDataManager;
import meteordevelopment.meteorclient.utils.world.Dimension;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The chunk data of one 32x32 chunk region, as it is kept in memory and written to disk.
 *
 * Only what the highway scan reads is kept: the terrain age of every chunk the analysis has seen,
 * whether a chunk had been generated before (the packet palette), what the edge scan measured along
 * the chunk borders, and the four goal maps the trails are followed by. The file format:
 * {@code regX}, {@code regZ}, {@code dimension} and a {@code maps} object with one object per
 * populated map, keyed {@code "x,z"}; maps under other names are skipped on reading.
 *
 * Values: terrainAge is 0 (ancient: no marker block from 1.12 or later), 1 (a 1.12-era marker
 * block) or 2 (a 1.19+ marker block). oldChunks is 1 for a chunk that had already been generated
 * when it arrived and 0 for one generated for the account. wallEast under (x, z) is the size of the
 * largest connected piece of wall face the edge scan found on the border between chunks (x, z) and
 * (x + 1, z), wallSouth the same for the border to (x, z + 1). The goal maps hold a positive number
 * for a goal still to be flown to; goalsPhase holds 2 for a phase chunk the edge scan found and -2
 * once the account has been there. The maps an earlier version kept -- the border mismatch counts
 * edgeEast, edgeSouth and edgeValues -- are skipped on reading, and the phase goals it predicted
 * (1, -1 visited) are dropped.
 */
public class ChunkDataRegion {
    public RegionPos regionPos;
    public Dimension dimension;

    public ConcurrentHashMap<ChunkPosSerializable, Integer> terrainAge;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> oldChunks;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> goalsRecent;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> goals1d12;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> goalsAncient;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> wallEast;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> wallSouth;
    public ConcurrentHashMap<ChunkPosSerializable, Integer> goalsPhase;

    public ChunkDataRegion(RegionPos regionPos, Dimension dimension) {
        this.regionPos = regionPos;
        this.dimension = dimension;

        this.terrainAge = new ConcurrentHashMap<>();
        this.oldChunks = new ConcurrentHashMap<>();
        this.goalsRecent = new ConcurrentHashMap<>();
        this.goals1d12 = new ConcurrentHashMap<>();
        this.goalsAncient = new ConcurrentHashMap<>();
        this.wallEast = new ConcurrentHashMap<>();
        this.wallSouth = new ConcurrentHashMap<>();
        this.goalsPhase = new ConcurrentHashMap<>();
    }

    /**
     * Writes this region as JSON. Each populated map is written as its own object keyed by "x,z"
     * chunk coordinates, so the file stays proportional to what is stored.
     */
    public void writeJson(JsonWriter writer) throws IOException {
        writer.beginObject();

        writer.name("regX").value(regionPos.regX);
        writer.name("regZ").value(regionPos.regZ);
        writer.name("dimension").value(dimension.name());

        writer.name("maps").beginObject();

        for (Field field : ChunkDataRegion.class.getDeclaredFields()) {
            if (!ConcurrentHashMap.class.equals(field.getType())) continue;

            ConcurrentHashMap<?, ?> map;
            try {
                map = (ConcurrentHashMap<?, ?>) field.get(this);
            } catch (IllegalAccessException e) {
                continue;
            }
            if (map == null || map.isEmpty()) continue;

            writer.name(field.getName());
            writer.beginObject();

            for (Map.Entry<?, ?> entry : map.entrySet()) {
                ChunkPosSerializable key = (ChunkPosSerializable) entry.getKey();
                writer.name(key.x + "," + key.z);
                writer.value((Integer) entry.getValue());
            }

            writer.endObject();
        }

        writer.endObject();
        writer.endObject();
    }

    public static ChunkDataRegion fromJson(JsonReader reader, RegionPos regionPos, Dimension dimension) throws IOException {
        ChunkDataRegion region = new ChunkDataRegion(regionPos, dimension);

        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (name.equals("maps")) {
                readMaps(reader, region);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();

        //the goals an earlier version predicted along the phase trails are dropped: the prediction is
        //gone, and they were never ground anybody saw
        region.goalsPhase.values().removeIf(value -> Math.abs(value) != ChunkDataManager.PHASE_DETECTED);

        return region;
    }

    private static void readMaps(JsonReader reader, ChunkDataRegion region) throws IOException {
        reader.beginObject();
        while (reader.hasNext()) {
            String fieldName = reader.nextName();

            Field field;
            try {
                field = ChunkDataRegion.class.getDeclaredField(fieldName);
            } catch (NoSuchFieldException e) {
                //a map this class has no field for
                reader.skipValue();
                continue;
            }

            if (!ConcurrentHashMap.class.equals(field.getType())) {
                reader.skipValue();
                continue;
            }

            ConcurrentHashMap<ChunkPosSerializable, Integer> map = new ConcurrentHashMap<>();

            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                int comma = key.indexOf(',');
                int x = Integer.parseInt(key.substring(0, comma));
                int z = Integer.parseInt(key.substring(comma + 1));

                //every kept map holds integers; a boolean or a decimal from another map's
                //namesake is read as 1/0 or truncated rather than refused
                Integer value;
                switch (reader.peek()) {
                    case BOOLEAN -> value = reader.nextBoolean() ? 1 : 0;
                    case NUMBER -> value = (int) reader.nextDouble();
                    default -> {
                        reader.skipValue();
                        continue;
                    }
                }

                map.put(new ChunkPosSerializable(x, z), value);
            }
            reader.endObject();

            try {
                field.set(region, map);
            } catch (IllegalAccessException e) {
                //keep the default empty map from the constructor
            }
        }
        reader.endObject();
    }

    /** Whether nothing has been recorded in this region at all. */
    public boolean isEmpty() {
        return terrainAge.isEmpty() && oldChunks.isEmpty() && goalsRecent.isEmpty()
            && goals1d12.isEmpty() && goalsAncient.isEmpty()
            && wallEast.isEmpty() && wallSouth.isEmpty() && goalsPhase.isEmpty();
    }

    /**
     * Overlays data loaded from disk onto this (already resident, possibly freshly started) region.
     * Entries written in memory while the load was in flight are kept; whatever the disk also holds
     * is taken from the disk.
     */
    public void mergeFrom(ChunkDataRegion diskRegion) {
        terrainAge.putAll(diskRegion.terrainAge);
        oldChunks.putAll(diskRegion.oldChunks);
        goalsRecent.putAll(diskRegion.goalsRecent);
        goals1d12.putAll(diskRegion.goals1d12);
        goalsAncient.putAll(diskRegion.goalsAncient);
        wallEast.putAll(diskRegion.wallEast);
        wallSouth.putAll(diskRegion.wallSouth);
        goalsPhase.putAll(diskRegion.goalsPhase);
    }
}
