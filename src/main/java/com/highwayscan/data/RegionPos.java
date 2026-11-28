package com.highwayscan.data;

import net.minecraft.util.math.ChunkPos;

/** A 32x32 chunk region, the unit the chunk data is saved and loaded in. */
public class RegionPos {
    public static final int REGION_SIZE = 32;

    public final int regX;
    public final int regZ;

    public RegionPos(ChunkPos chunkPos) {
        this.regX = toRegionCoord(chunkPos.x);
        this.regZ = toRegionCoord(chunkPos.z);
    }

    public RegionPos(int x, int z) {
        this.regX = x;
        this.regZ = z;
    }

    /**
     * The region a chunk coordinate belongs to. floorDiv, not '/': plain int division truncates
     * toward zero, which would put chunks -31..-1 into region 0 together with chunks 0..31.
     */
    public static int toRegionCoord(int chunkCoord) {
        return Math.floorDiv(chunkCoord, REGION_SIZE);
    }

    public static int toChunkCoords(int regCoord) {
        return regCoord * REGION_SIZE;
    }

    public static int toPlayerCoords(int regCoord) {
        return toChunkCoords(regCoord) * 16;
    }

    @Override
    public String toString() {
        return "x" + regX + "z" + regZ;
    }

    @Override
    public int hashCode() {
        return ChunkPosSerializable.hash(regX, regZ);
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) return true;
        if (!(object instanceof RegionPos other)) return false;
        return this.regX == other.regX && this.regZ == other.regZ;
    }
}
