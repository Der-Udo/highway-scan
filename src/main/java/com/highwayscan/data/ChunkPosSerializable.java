package com.highwayscan.data;

import net.minecraft.util.math.ChunkPos;

/**
 * A chunk coordinate as the region maps key it: mutable, so one probe instance can be reused
 * while scanning, and hashed the way minecraft hashes its own ChunkPos.
 */
public class ChunkPosSerializable {
    public int x = 0;
    public int z = 0;

    public ChunkPosSerializable() {
    }

    public ChunkPosSerializable(int x, int z) {
        this.x = x;
        this.z = z;
    }

    public ChunkPosSerializable(ChunkPos chunkPos) {
        this.x = chunkPos.x;
        this.z = chunkPos.z;
    }

    @Override
    public int hashCode() {
        return hash(this.x, this.z);
    }

    public static int hash(int x, int z) {
        int i = 1664525 * x + 1013904223;
        int j = 1664525 * (z ^ -559038737) + 1013904223;
        return i ^ j;
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) return true;
        if (!(object instanceof ChunkPosSerializable other)) return false;
        return this.x == other.x && this.z == other.z;
    }

    @Override
    public String toString() {
        return "[" + this.x + ", " + this.z + "]";
    }

    public int getStartX() {
        return this.x * 16;
    }

    public int getStartZ() {
        return this.z * 16;
    }

    public ChunkPos toChunkPos() {
        return new ChunkPos(x, z);
    }
}
