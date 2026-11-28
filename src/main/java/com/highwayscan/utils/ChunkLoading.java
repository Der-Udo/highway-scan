package com.highwayscan.utils;

import net.minecraft.util.math.ChunkPos;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/** How well the server's chunk loading is keeping up with the account. */
public final class ChunkLoading {
    private ChunkLoading() {
    }

    /**
     * How far the nearest chunk that is not loaded is, as a Manhattan distance in chunks, or
     * radius + 1 when every chunk within radius is loaded. Searched a ring at a time, so the first
     * miss is the nearest one and the rest of the square is never looked at.
     */
    public static int distanceToUnloaded(int radius) {
        if (mc.world == null || mc.player == null) return radius + 1;

        ChunkPos center = mc.player.getChunkPos();

        for (int distance = 0; distance <= radius; distance++) {
            for (int x = -distance; x <= distance; x++) {
                int spread = distance - Math.abs(x);
                int[] zs = spread == 0 ? new int[]{0} : new int[]{-spread, spread};

                for (int z : zs) {
                    if (!mc.world.getChunkManager().isChunkLoaded(center.x + x, center.z + z)) return distance;
                }
            }
        }

        return radius + 1;
    }

    /**
     * Whether the server has put the account somewhere: the chunk under it is loaded. Until the
     * position packet of a join or a portal lands, the account stands at 0,0,0 with nothing loaded
     * around it, and anything measuring the loaded ground from there reads it as hopelessly behind.
     */
    public static boolean playerPlaced() {
        if (mc.world == null || mc.player == null) return false;
        ChunkPos at = mc.player.getChunkPos();
        return mc.world.getChunkManager().isChunkLoaded(at.x, at.z);
    }

    /** How much of the square of chunks of the given radius around the account is loaded, 0 to 1. */
    public static double loadedRatio(int radius) {
        if (mc.world == null || mc.player == null) return 1;

        ChunkPos center = mc.player.getChunkPos();
        int loaded = 0;
        int total = 0;

        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                total++;
                if (mc.world.getChunkManager().isChunkLoaded(center.x + x, center.z + z)) loaded++;
            }
        }

        return total == 0 ? 1 : (double) loaded / total;
    }
}
