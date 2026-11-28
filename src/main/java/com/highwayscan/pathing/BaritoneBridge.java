package com.highwayscan.pathing;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalXZ;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * The Baritone side of {@link Pathing}: the only class in the addon that names Baritone's types,
 * so it is the only one the game cannot load without Baritone. {@link Pathing} touches it only
 * after {@link Pathing#available()} has said yes.
 *
 * Everything here is in {@code baritone.api}, which the official Baritone, Meteor's build and the
 * known forks share: the primary IBaritone, its custom goal process and pathing behavior, and the
 * Goal classes.
 */
final class BaritoneBridge {
    private BaritoneBridge() {
    }

    private static IBaritone baritone() {
        return BaritoneAPI.getProvider().getPrimaryBaritone();
    }

    static void pathTo(Pathing.Target target) {
        IBaritone baritone = baritone();
        baritone.getPathingBehavior().cancelEverything();
        baritone.getCustomGoalProcess().setGoalAndPath(goal(target));
    }

    static void cancel() {
        baritone().getPathingBehavior().cancelEverything();
    }

    static boolean busy() {
        IBaritone baritone = baritone();
        return baritone.getCustomGoalProcess().isActive() || baritone.getPathingBehavior().isPathing();
    }

    private static Goal goal(Pathing.Target target) {
        return switch (target) {
            case Pathing.XZ t -> new GoalXZ(t.x(), t.z());
            case Pathing.Near t -> new GoalNear(t.pos(), t.range());
            case Pathing.Block t -> new GoalBlock(t.pos());
            case Pathing.WithinReach t -> new WithinReachOf(t.of(), t.reach());
        };
    }

    /** In goal wherever the block can be used from: its box within reach of where the eyes would be. */
    private static final class WithinReachOf implements Goal {
        private final BlockPos of;
        private final double reach;

        WithinReachOf(BlockPos of, double reach) {
            this.of = of;
            this.reach = reach;
        }

        private double distance(int x, int y, int z) {
            return Math.sqrt(new Box(of).squaredMagnitude(new Vec3d(x + 0.5, y + 1.62, z + 0.5)));
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return distance(x, y, z) < reach;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return GoalBlock.calculate(x - of.getX(), y - of.getY(), z - of.getZ());
        }
    }
}
