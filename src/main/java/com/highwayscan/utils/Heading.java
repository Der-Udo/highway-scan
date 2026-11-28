package com.highwayscan.utils;

import net.minecraft.util.math.MathHelper;

/**
 * The eight highway headings, as a dropdown. The yaw follows the player's convention: 0 looks
 * along +Z (south), -90 along +X (east), 90 along -X (west), 180 along -Z (north).
 */
public enum Heading {
    North(180, 0, -1),
    NorthEast(-135, 1, -1),
    East(-90, 1, 0),
    SouthEast(-45, 1, 1),
    South(0, 0, 1),
    SouthWest(45, -1, 1),
    West(90, -1, 0),
    NorthWest(135, -1, -1);

    private final float yaw;
    private final int dx;
    private final int dz;

    Heading(float yaw, int dx, int dz) {
        this.yaw = yaw;
        this.dx = dx;
        this.dz = dz;
    }

    /** The heading as a yaw in -180..180. */
    public float yaw() {
        return yaw;
    }

    /** The x step of the heading, -1, 0 or 1. */
    public int dx() {
        return dx;
    }

    /** The z step of the heading, -1, 0 or 1. */
    public int dz() {
        return dz;
    }

    /** The heading nearest a yaw: the yaw snapped to 45 degrees. */
    public static Heading nearest(double yaw) {
        Heading best = South;
        double bestOff = Double.MAX_VALUE;

        for (Heading heading : values()) {
            double off = Math.abs(MathHelper.wrapDegrees(yaw - heading.yaw));
            if (off < bestOff) {
                bestOff = off;
                best = heading;
            }
        }

        return best;
    }
}
