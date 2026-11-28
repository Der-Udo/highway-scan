package com.highwayscan.modules;

import java.util.ArrayList;
import java.util.List;

/**
 * Static reference data for 2b2t's Nether highway network, extracted from
 * https://2b2t.miraheze.org/wiki/Nether_highways. All coordinates are Nether block coordinates
 * (1 Nether block = 8 Overworld blocks). Pure data plus geometry -- no Module, no settings -- so the
 * highway stuck detector, the hunt's way back onto the road and the radar all read the same lines.
 *
 * What's modelled:
 *  - The 4 cardinal highways: rays from (0,0) along +-X/+-Z out to the Nether world border.
 *  - The 4 diagonal highways: rays from (0,0) along X=+-Z, one per quadrant, same reach.
 *  - The square ring roads at a fixed set of named radii (see RING_RADII).
 *  - The world border road: the two-block-wide roads along the border, blocks 29,999,999 and
 *    30,000,000 on |X| or |Z|, as one square ring whose line is the shared edge of those two blocks.
 *  - The diamond highway (|X| + |Z| = radius) at its named radii, plus 3,750,000.
 *  - The 100k x 100k grid: every 5000 blocks out to 50,000.
 *  - Two named highways with their own one-off lines: the -4444 Highway and the Konata Izumi Road.
 */
public class NetherHighways {

    private static final double WORLD_BORDER = 30_000_000;

    //the roads along the world border, two blocks wide: blocks 29,999,999 and 30,000,000, whose shared
    //edge the ring's line runs along
    private static final double WORLD_BORDER_ROAD = 30_000_000;
    private static final String WORLD_BORDER_ROAD_LABEL = "world border road";

    /** The closest point on some highway to a queried position, how far away it is, and which highway it's on. */
    public static class Nearest {
        public final double x, z;
        public final double distance;
        public final String label;

        public Nearest(double x, double z, double distance, String label) {
            this.x = x;
            this.z = z;
            this.distance = distance;
            this.label = label;
        }
    }

    //a line fixed on one axis, spanning a range on the other
    private static class AxisSegment {
        final boolean fixedIsX; //true: fixed X, spans Z. false: fixed Z, spans X
        final double fixedCoord;
        final double rangeStart, rangeEnd;
        final String label;

        AxisSegment(boolean fixedIsX, double fixedCoord, double rangeStart, double rangeEnd, String label) {
            this.fixedIsX = fixedIsX;
            this.fixedCoord = fixedCoord;
            this.rangeStart = rangeStart;
            this.rangeEnd = rangeEnd;
            this.label = label;
        }

        Nearest nearest(double x, double z) {
            double along = fixedIsX ? z : x;
            double lo = Math.min(rangeStart, rangeEnd);
            double hi = Math.max(rangeStart, rangeEnd);
            double clamped = Math.max(lo, Math.min(hi, along));

            double px = fixedIsX ? fixedCoord : clamped;
            double pz = fixedIsX ? clamped : fixedCoord;

            return new Nearest(px, pz, Math.hypot(x - px, z - pz), label);
        }
    }

    //one quadrant leg of a diagonal highway: points (sx*t, sz*t) for t in [0, maxRadius]
    private static class DiagonalSegment {
        final int sx, sz;
        final double maxRadius;
        final String label;

        DiagonalSegment(int sx, int sz, double maxRadius, String label) {
            this.sx = sx;
            this.sz = sz;
            this.maxRadius = maxRadius;
            this.label = label;
        }

        Nearest nearest(double x, double z) {
            double t = (x * sx + z * sz) / 2.0;
            t = Math.max(0, Math.min(maxRadius, t));

            double px = sx * t;
            double pz = sz * t;

            return new Nearest(px, pz, Math.hypot(x - px, z - pz), label);
        }
    }

    //a complete square loop
    private static class SquareRing {
        final double radius;
        final String label;

        SquareRing(double radius) {
            this(radius, "ring " + fmt(radius));
        }

        SquareRing(double radius, String label) {
            this.radius = radius;
            this.label = label;
        }

        Nearest nearest(double x, double z) {
            Nearest best = null;

            for (int sx : new int[]{-1, 1}) {
                double px = sx * radius;
                double pz = Math.max(-radius, Math.min(radius, z));
                double dist = Math.hypot(x - px, z - pz);
                if (best == null || dist < best.distance) best = new Nearest(px, pz, dist, label);
            }

            for (int sz : new int[]{-1, 1}) {
                double pz = sz * radius;
                double px = Math.max(-radius, Math.min(radius, x));
                double dist = Math.hypot(x - px, z - pz);
                if (best == null || dist < best.distance) best = new Nearest(px, pz, dist, label);
            }

            return best;
        }
    }

    //the diamond ring |X| + |Z| = radius, as its 4 diagonal edges
    private static class DiamondRing {
        final double radius;

        DiamondRing(double radius) {
            this.radius = radius;
        }

        Nearest nearest(double x, double z) {
            Nearest best = null;

            for (int sx : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    double ex1 = sx * radius, ez1 = 0;
                    double ex2 = 0, ez2 = sz * radius;

                    double dx = ex2 - ex1, dz = ez2 - ez1;
                    double lenSq = dx * dx + dz * dz;
                    double t = lenSq == 0 ? 0 : ((x - ex1) * dx + (z - ez1) * dz) / lenSq;
                    t = Math.max(0, Math.min(1, t));

                    double px = ex1 + t * dx;
                    double pz = ez1 + t * dz;
                    double dist = Math.hypot(x - px, z - pz);

                    if (best == null || dist < best.distance) best = new Nearest(px, pz, dist, "diamond " + fmt(radius));
                }
            }

            return best;
        }
    }

    //the 100k x 100k grid: lines every `spacing` blocks out to +-extent on both axes, excluding 0
    private static class Grid {
        final double spacing, extent;

        Grid(double spacing, double extent) {
            this.spacing = spacing;
            this.extent = extent;
        }

        Nearest nearest(double x, double z) {
            Nearest best = null;

            double xLine = nearestNonZeroMultiple(x);
            if (Math.abs(xLine) <= extent) {
                double pz = Math.max(-extent, Math.min(extent, z));
                best = new Nearest(xLine, pz, Math.hypot(x - xLine, z - pz), "grid X=" + fmt(xLine));
            }

            double zLine = nearestNonZeroMultiple(z);
            if (Math.abs(zLine) <= extent) {
                double px = Math.max(-extent, Math.min(extent, x));
                double dist = Math.hypot(x - px, z - zLine);
                if (best == null || dist < best.distance) best = new Nearest(px, zLine, dist, "grid Z=" + fmt(zLine));
            }

            return best;
        }

        private double nearestNonZeroMultiple(double v) {
            double rounded = Math.round(v / spacing) * spacing;
            if (rounded == 0) rounded = v >= 0 ? spacing : -spacing;
            return rounded;
        }
    }

    private static String fmt(double v) {
        return String.valueOf((long) v);
    }

    private static final double[] RING_RADII = {
        1000, 2000, 2500, 3131, 5000, 10_000, 15_000, 20_000, 25_000, 30_000,
        50_000, 75_000, 125_000, 250_000, 325_000, 500_000, 750_000,
        1_000_000, 1_875_000, 2_500_000, 3_750_000
    };

    private static final double[] DIAMOND_RADII = {25_000, 50_000, 125_000, 250_000, 500_000, 3_750_000};

    private static final List<AxisSegment> AXIS_SEGMENTS = new ArrayList<>();
    private static final List<DiagonalSegment> DIAGONAL_SEGMENTS = new ArrayList<>();
    private static final List<SquareRing> SQUARE_RINGS = new ArrayList<>();
    private static final List<DiamondRing> DIAMOND_RINGS = new ArrayList<>();
    private static final double GRID_SPACING = 5000, GRID_EXTENT = 50_000;
    private static final Grid GRID = new Grid(GRID_SPACING, GRID_EXTENT);

    static {
        AXIS_SEGMENTS.add(new AxisSegment(false, 0, 0, WORLD_BORDER, "+X cardinal"));
        AXIS_SEGMENTS.add(new AxisSegment(false, 0, 0, -WORLD_BORDER, "-X cardinal"));
        AXIS_SEGMENTS.add(new AxisSegment(true, 0, 0, WORLD_BORDER, "+Z cardinal"));
        AXIS_SEGMENTS.add(new AxisSegment(true, 0, 0, -WORLD_BORDER, "-Z cardinal"));

        AXIS_SEGMENTS.add(new AxisSegment(true, -4444, 0, 444_000, "-4444 Highway"));
        AXIS_SEGMENTS.add(new AxisSegment(true, 28_500, 0, WORLD_BORDER, "Konata Izumi Road"));

        DIAGONAL_SEGMENTS.add(new DiagonalSegment(1, 1, WORLD_BORDER, "SE diagonal"));
        DIAGONAL_SEGMENTS.add(new DiagonalSegment(1, -1, WORLD_BORDER, "NE diagonal"));
        DIAGONAL_SEGMENTS.add(new DiagonalSegment(-1, 1, WORLD_BORDER, "SW diagonal"));
        DIAGONAL_SEGMENTS.add(new DiagonalSegment(-1, -1, WORLD_BORDER, "NW diagonal"));

        for (double r : RING_RADII) SQUARE_RINGS.add(new SquareRing(r));
        SQUARE_RINGS.add(new SquareRing(WORLD_BORDER_ROAD, WORLD_BORDER_ROAD_LABEL));
        for (double r : DIAMOND_RADII) DIAMOND_RINGS.add(new DiamondRing(r));
    }

    /** One highway as a polyline to draw: its corners in order, and whether the last joins back up with the first. */
    public static class Highway {
        public final String label;
        public final double[] xs, zs;
        public final boolean closed;

        public Highway(String label, boolean closed, double[] xs, double[] zs) {
            this.label = label;
            this.closed = closed;
            this.xs = xs;
            this.zs = zs;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final List<Highway> LINES = new ArrayList<>();

    static {
        LINES.add(line("+X cardinal", 0, 0, WORLD_BORDER, 0));
        LINES.add(line("-X cardinal", 0, 0, -WORLD_BORDER, 0));
        LINES.add(line("+Z cardinal", 0, 0, 0, WORLD_BORDER));
        LINES.add(line("-Z cardinal", 0, 0, 0, -WORLD_BORDER));

        LINES.add(line("SE diagonal", 0, 0, WORLD_BORDER, WORLD_BORDER));
        LINES.add(line("NE diagonal", 0, 0, WORLD_BORDER, -WORLD_BORDER));
        LINES.add(line("SW diagonal", 0, 0, -WORLD_BORDER, WORLD_BORDER));
        LINES.add(line("NW diagonal", 0, 0, -WORLD_BORDER, -WORLD_BORDER));

        LINES.add(line("-4444 Highway", -4444, 0, -4444, 444_000));
        LINES.add(line("Konata Izumi Road", 28_500, 0, 28_500, WORLD_BORDER));

        for (double r : RING_RADII) {
            LINES.add(new Highway("ring " + fmt(r), true,
                new double[]{r, r, -r, -r},
                new double[]{-r, r, r, -r}));
        }

        LINES.add(new Highway(WORLD_BORDER_ROAD_LABEL, true,
            new double[]{WORLD_BORDER_ROAD, WORLD_BORDER_ROAD, -WORLD_BORDER_ROAD, -WORLD_BORDER_ROAD},
            new double[]{-WORLD_BORDER_ROAD, WORLD_BORDER_ROAD, WORLD_BORDER_ROAD, -WORLD_BORDER_ROAD}));

        for (double r : DIAMOND_RADII) {
            LINES.add(new Highway("diamond " + fmt(r), true,
                new double[]{r, 0, -r, 0},
                new double[]{0, r, 0, -r}));
        }

        for (double k = GRID_SPACING; k <= GRID_EXTENT; k += GRID_SPACING) {
            for (double sign : new double[]{1, -1}) {
                LINES.add(line("grid X=" + fmt(sign * k), sign * k, -GRID_EXTENT, sign * k, GRID_EXTENT));
                LINES.add(line("grid Z=" + fmt(sign * k), -GRID_EXTENT, sign * k, GRID_EXTENT, sign * k));
            }
        }
    }

    private static Highway line(String label, double x1, double z1, double x2, double z2) {
        return new Highway(label, false, new double[]{x1, x2}, new double[]{z1, z2});
    }

    /** Every highway, as lines to draw. */
    public static List<Highway> all() {
        return LINES;
    }

    /**
     * The closest point on any known highway to (x, z), with its distance and a human-readable
     * label. Never null -- every category has a finite nearest point somewhere, even if it's far
     * away; callers decide their own "close enough" cutoff.
     */
    public static Nearest nearest(double x, double z) {
        Nearest best = null;

        for (AxisSegment s : AXIS_SEGMENTS) best = closer(best, s.nearest(x, z));
        for (DiagonalSegment s : DIAGONAL_SEGMENTS) best = closer(best, s.nearest(x, z));
        for (SquareRing s : SQUARE_RINGS) best = closer(best, s.nearest(x, z));
        for (DiamondRing s : DIAMOND_RINGS) best = closer(best, s.nearest(x, z));
        best = closer(best, GRID.nearest(x, z));

        return best;
    }

    private static Nearest closer(Nearest a, Nearest b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.distance < a.distance ? b : a;
    }
}
