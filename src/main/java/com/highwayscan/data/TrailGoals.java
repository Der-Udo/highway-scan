package com.highwayscan.data;

import com.highwayscan.modules.ChunkDataManager;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.Dimension;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;

import java.util.Map;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Reads the trail goals out of the chunk data and picks the one to fly at.
 *
 * Four sources, each a map in the regions: the recent trail (chunks that had already been loaded
 * when they arrived, written by ChunkAnalysis as it tells old chunks from new ones), the 1.12 trail
 * (chunks whose terrain carries a 1.12-era marker block), the ancient trail (chunks with no marker
 * block from 1.12 or later) and the phase trail (chunks the edge scan found a seam at; a phase goal
 * the account has visited is kept in the map as a negative number and is no goal here). Each is accumulated over every resident region of
 * the account's dimension into one map, and that map is kept until the chunk data changes.
 *
 * Two picks: the investigation goal -- a goal behind the account, off to the side of the highway,
 * which is what a trail crossing the road looks like from the road -- and the close goal, the one
 * best in line with a heading within follow range, which is how a trail is followed goal by goal.
 */
public final class TrailGoals {
    public enum Source { Recent, Old, Ancient, Phase }

    private final ChunkDataManager chunkData;

    public TrailGoals(ChunkDataManager chunkData) {
        this.chunkData = chunkData;
    }

    //--- the accumulated maps --------------------------------------------------------------------------

    private record Cached(long version, Dimension dimension, Map<ChunkPos, Integer> map) {}

    private final ConcurrentHashMap<Source, Cached> caches = new ConcurrentHashMap<>();

    /** The goals of one source in the account's dimension, shared and read-only: only the analysis adds or removes goals. */
    public Map<ChunkPos, Integer> goals(Source source) {
        long version = chunkData.goalDataVersion();
        Dimension dimension = PlayerUtils.getDimension();

        Cached cached = caches.get(source);
        if (cached != null && cached.version() == version && cached.dimension() == dimension) return cached.map();

        Map<ChunkPos, Integer> map = new ConcurrentHashMap<>();

        for (ChunkDataRegion region : chunkData.getDimensionRegionList(dimension).values()) {
            Map<ChunkPosSerializable, Integer> stored = switch (source) {
                case Recent -> region.goalsRecent;
                case Old -> region.goals1d12;
                case Ancient -> region.goalsAncient;
                case Phase -> region.goalsPhase;
            };

            for (Map.Entry<ChunkPosSerializable, Integer> entry : stored.entrySet()) {
                if (entry.getValue() == null || entry.getValue() <= 0) continue;
                map.put(entry.getKey().toChunkPos(), entry.getValue());
            }
        }

        caches.put(source, new Cached(version, dimension, map));
        return map;
    }

    /** How many goals the last close-goal search found within range, for whoever asks what is out there. */
    public int goalsInRange = 0;

    /** What the last investigation pick saw: goals between min and max range, and of those, goals far enough off the heading. */
    public int candidatesInRange = 0;
    public int candidatesBehind = 0;

    //--- the picks ---------------------------------------------------------------------------------------

    /**
     * Whether a goal lies on a side the account passes by: left or right of the heading (a yaw), as
     * seen from the position asked about. A goal dead ahead or dead behind is on neither side.
     */
    private static boolean onPassedSide(double goalX, double goalZ, double fromX, double fromZ, double yaw, boolean passLeft, boolean passRight) {
        if (!passLeft && !passRight) return false;

        //the heading's horizontal vector is (-sin(yaw), cos(yaw)); its left hand points along (dirZ, -dirX)
        double dirX = -Math.sin(Math.toRadians(yaw));
        double dirZ = Math.cos(Math.toRadians(yaw));
        double lateral = (goalX - fromX) * dirZ - (goalZ - fromZ) * dirX;

        if (lateral > 0) return passLeft;
        if (lateral < 0) return passRight;
        return false;
    }

    /** The signed difference between two yaws, in -180..180. */
    public static double angleDiff(double a1, double a2) {
        return MathHelper.wrapDegrees(a1 - a2);
    }

    /** Minecraft's yaw towards (dx, dz): the horizontal look vector of a yaw is (-sin(yaw), cos(yaw)). */
    public static double yawTowards(double dx, double dz) {
        return -Math.toDegrees(Math.atan2(dx, dz));
    }

    /**
     * The goal of a source that lies furthest behind the heading: more than minAngle off it, between
     * minRange and maxRange blocks from the position asked about, and not on a side that is passed.
     * Null when there is none.
     */
    public ChunkPos investigationGoal(ChunkPos from, double yaw, Source source, double minRange, double maxRange,
                                      double minAngle, boolean passLeft, boolean passRight, Predicate<ChunkPos> skip) {
        double fromX = from.getCenterX();
        double fromZ = from.getCenterZ();

        ChunkPos best = null;
        double bestAngle = 0;

        candidatesInRange = 0;
        candidatesBehind = 0;

        for (Map.Entry<ChunkPos, Integer> entry : goals(source).entrySet()) {
            ChunkPos goal = entry.getKey();
            if (skip.test(goal)) continue;
            double goalX = goal.getCenterX();
            double goalZ = goal.getCenterZ();

            double dist = Math.hypot(goalX - fromX, goalZ - fromZ);
            if (dist <= minRange || dist >= maxRange) continue;
            candidatesInRange++;

            if (onPassedSide(goalX, goalZ, fromX, fromZ, yaw, passLeft, passRight)) continue;

            double off = Math.abs(angleDiff(yaw, yawTowards(goalX - fromX, goalZ - fromZ)));
            if (off <= minAngle) continue;
            candidatesBehind++;

            if (off > bestAngle) {
                bestAngle = off;
                best = goal;
            }
        }

        return best;
    }

    /**
     * The goal of a source best in line with a heading, between minRange and maxRange blocks of the
     * account and not skipped. Null when there is none.
     */
    public ChunkPos closeGoal(double yaw, Source source, double minRange, double maxRange, Predicate<ChunkPos> skip) {
        if (mc.player == null) return null;

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        ChunkPos best = null;
        double bestAngle = Double.MAX_VALUE;

        goalsInRange = 0;

        for (Map.Entry<ChunkPos, Integer> entry : goals(source).entrySet()) {
            ChunkPos goal = entry.getKey();
            if (skip.test(goal)) continue;

            double dx = goal.getCenterX() - playerX;
            double dz = goal.getCenterZ() - playerZ;
            double dist = Math.hypot(dx, dz);
            if (dist <= minRange || dist >= maxRange) continue;

            goalsInRange++;

            double off = Math.abs(angleDiff(yaw, yawTowards(dx, dz)));
            if (off < bestAngle) {
                bestAngle = off;
                best = goal;
            }
        }

        return best;
    }

    /** The source a goal in hand came from, by which stored map still holds it; null when none does. */
    public Source sourceOf(ChunkPos goal) {
        if (goal == null) return null;
        for (Source source : Source.values()) {
            if (goals(source).containsKey(goal)) return source;
        }
        return null;
    }
}
