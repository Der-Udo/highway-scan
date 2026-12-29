package com.highwayscan.hud;

import com.highwayscan.HighwayScanAddon;
import com.highwayscan.data.ChunkDataRegion;
import com.highwayscan.data.ChunkPosSerializable;
import com.highwayscan.data.RegionPos;
import com.highwayscan.data.TrailGoals;
import com.highwayscan.modules.HighwayScan;
import com.highwayscan.modules.ChunkDataManager;
import com.highwayscan.modules.NetherHighways;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.Dimension;
import net.minecraft.util.math.ChunkPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * A map of the chunks around the account: the terrain age and the old chunks the analysis has
 * written down, the trail goals the hunt follows -- the phase trails among them -- the hunt's goal
 * and return spot, the highway network, and the account itself with its travel direction.
 */
public class ChunkRadar extends HudElement {
    public static final HudElementInfo<ChunkRadar> INFO = new HudElementInfo<>(HighwayScanAddon.HUD_GROUP, "chunk-radar", "Shows the chunk data around the account.", ChunkRadar::new);

    private static final int TERRAIN_AGE_ANCIENT = 0;
    private static final int TERRAIN_AGE_1_12 = 1;
    private static final int TERRAIN_AGE_1_19 = 2;

    private static final int OLD_CHUNK = 1;
    private static final int NEW_CHUNK = 0;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Colors");

    private final Setting<SettingColor> backgroundColor = sgGeneral.add(new ColorSetting.Builder()
        .name("background-color")
        .description("Color of the background.")
        .defaultValue(new SettingColor(0, 0, 0, 0))
        .build()
    );

    private final Setting<Double> backgroundScale = sgGeneral.add(new DoubleSetting.Builder()
        .name("background-scale")
        .description("The size of the element.")
        .defaultValue(400.0)
        .min(0.1)
        .sliderRange(1, 1500)
        .build()
    );

    private final Setting<Double> chunkScale = sgGeneral.add(new DoubleSetting.Builder()
        .name("chunk-scale")
        .description("Pixels per chunk.")
        .defaultValue(5.0)
        .min(0.1)
        .sliderRange(1, 10)
        .build()
    );

    private final Setting<Double> dist = sgGeneral.add(new DoubleSetting.Builder()
        .name("render-distance")
        .description("Radius of chunk rendering, in chunks.")
        .defaultValue(320.173)
        .min(1)
        .sliderRange(10, 1500)
        .build()
    );

    private final Setting<Boolean> showTerrain = sgGeneral.add(new BoolSetting.Builder()
        .name("render-terrain-age")
        .description("Shows the terrain age: 1.19+, 1.12 or ancient, from the marker blocks the chunk holds.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderOldChunks = sgGeneral.add(new BoolSetting.Builder()
        .name("render-old-chunks")
        .description("Shows chunks that had been loaded before the account came by.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderNewChunks = sgGeneral.add(new BoolSetting.Builder()
        .name("render-new-chunks")
        .description("Shows chunks that were generated for the account.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderTrailGoals = sgGeneral.add(new BoolSetting.Builder()
        .name("render-trail-goals")
        .description("Shows the trail goals: where the recent, 1.12 and ancient trails reach the edge of what has been seen, and the phase trails' chunks, visited ones fainter.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderHighways = sgGeneral.add(new BoolSetting.Builder()
        .name("render-highways")
        .description("Draws the nether highway network: the cardinals and the diagonals, the ring roads, the diamonds, the 100k grid and the two named roads (see NetherHighways). In the overworld they are drawn on the ground they answer to, eight blocks to the nether block.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderReturnArea = sgGeneral.add(new BoolSetting.Builder()
        .name("render-return-area")
        .description("Shows the hunt's return spot and the area ahead of it an investigated trail must not lead back into.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderGoal = sgGeneral.add(new BoolSetting.Builder()
        .name("render-goal")
        .description("Shows the hunt's current goal.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderTravelDir = sgGeneral.add(new BoolSetting.Builder()
        .name("render-travel-dir")
        .description("Draw a line from the account along the hunt's travel direction.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> travelDirLineLength = sgGeneral.add(new DoubleSetting.Builder()
        .name("travel-dir-line-length")
        .description("Length of that line, in pixels.")
        .defaultValue(40)
        .sliderRange(5, 200)
        .build()
    );

    private final Setting<Boolean> showInvestigateRange = sgGeneral.add(new BoolSetting.Builder()
        .name("show-investigate-range")
        .description("Draws the hunt's HW-investigate-activation-range as a circle around the account, at that distance in the map's scale, and the two edges of the scan-highway-min-angle cone about the travel direction as lines from the account: a trail goal counts when it is inside the circle and outside the cone. Drawn like the chunks are, beyond the element's square when it is wider than that.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> renderPlayer = sgGeneral.add(new BoolSetting.Builder()
        .name("render-player")
        .description("Draws the account as an arrow in the middle.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> ancientTerrainColor = sgColors.add(new ColorSetting.Builder()
        .name("ancient-terrain-color")
        .description("Color of terrain older than 1.12.")
        .defaultValue(new SettingColor(118, 35, 2, 168))
        .build()
    );

    private final Setting<SettingColor> oldTerrainColor = sgColors.add(new ColorSetting.Builder()
        .name("old-terrain-color")
        .description("Color of 1.12 terrain.")
        .defaultValue(new SettingColor(0, 174, 255, 204))
        .build()
    );

    private final Setting<SettingColor> newTerrainColor = sgColors.add(new ColorSetting.Builder()
        .name("new-terrain-color")
        .description("Color of 1.19+ terrain.")
        .defaultValue(new SettingColor(0, 38, 204, 182))
        .build()
    );

    private final Setting<SettingColor> oldChunkColor = sgColors.add(new ColorSetting.Builder()
        .name("old-chunk-color")
        .description("Color of chunks that had been loaded before.")
        .defaultValue(new SettingColor(0, 0, 0, 122))
        .build()
    );

    private final Setting<SettingColor> newChunkColor = sgColors.add(new ColorSetting.Builder()
        .name("new-chunk-color")
        .description("Color of chunks generated for the account; fully transparent by default, so only what was already there stands out.")
        .defaultValue(new SettingColor(0, 22, 133, 0))
        .build()
    );

    private final Setting<SettingColor> recentGoalColor = sgColors.add(new ColorSetting.Builder()
        .name("recent-goal-color")
        .description("Color of the recent trail's goals.")
        .defaultValue(new SettingColor(255, 240, 0, 255))
        .build()
    );

    private final Setting<SettingColor> oldGoalColor = sgColors.add(new ColorSetting.Builder()
        .name("1-12-goal-color")
        .description("Color of the 1.12 trail's goals.")
        .defaultValue(new SettingColor(0, 255, 121, 255))
        .build()
    );

    private final Setting<SettingColor> ancientGoalColor = sgColors.add(new ColorSetting.Builder()
        .name("ancient-goal-color")
        .description("Color of the ancient trail's goals.")
        .defaultValue(new SettingColor(255, 120, 40, 255))
        .build()
    );

    private final Setting<SettingColor> phaseGoalColor = sgColors.add(new ColorSetting.Builder()
        .name("phase-goal-color")
        .description("Color of the phase chunks the edge scan found; visited ones are drawn fainter.")
        .defaultValue(new SettingColor(120, 255, 150, 255))
        .build()
    );

    private final Setting<SettingColor> highwayColor = sgColors.add(new ColorSetting.Builder()
        .name("highway-color")
        .description("Color of the highway lines.")
        .defaultValue(new SettingColor(255, 255, 255, 70))
        .build()
    );

    private final Setting<SettingColor> returnAreaColor = sgColors.add(new ColorSetting.Builder()
        .name("return-area-color")
        .description("Color of the return area.")
        .defaultValue(new SettingColor(214, 150, 4, 23))
        .build()
    );

    private final Setting<SettingColor> returnGoalColor = sgColors.add(new ColorSetting.Builder()
        .name("return-goal-color")
        .description("Color of the return spot.")
        .defaultValue(new SettingColor(250, 124, 125, 255))
        .build()
    );

    private final Setting<SettingColor> goalColor = sgColors.add(new ColorSetting.Builder()
        .name("goal-color")
        .description("Color of the goal.")
        .defaultValue(new SettingColor(56, 212, 73, 255))
        .build()
    );

    private final Setting<SettingColor> travelDirColor = sgColors.add(new ColorSetting.Builder()
        .name("travel-dir-color")
        .description("Color of the travel direction line.")
        .defaultValue(new SettingColor(255, 190, 60, 220))
        .build()
    );

    private final Setting<SettingColor> playerColor = sgColors.add(new ColorSetting.Builder()
        .name("player-color")
        .description("Color of the account's arrow.")
        .defaultValue(new SettingColor(255, 255, 255))
        .build()
    );

    public ChunkRadar() {
        super(INFO);
    }

    private ChunkDataManager chunkData() {
        return Modules.get().get(ChunkDataManager.class);
    }

    private HighwayScan hunt() {
        return Modules.get().get(HighwayScan.class);
    }

    @Override
    public void render(HudRenderer renderer) {
        //the same square it has always been: 162 "background units" per 132 pixels of scale
        double size = 162 * 0.5 * backgroundScale.get() / 132;
        setSize(size, size);

        double x = this.x, y = this.y;
        renderer.quad(x, y, getWidth(), getHeight(), backgroundColor.get());

        if (mc.player == null || mc.world == null) return;

        ChunkDataManager chunkData = chunkData();
        HighwayScan hunt = hunt();
        if (chunkData == null) return;

        Dimension dim = PlayerUtils.getDimension();
        double scale = chunkScale.get();
        double range = dist.get() * scale;
        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();
        int half = getWidth() / 2;

        //one quad per screen position, the layers composited into it in order, so a chunk with
        //several layers is one blended quad rather than several overlapping ones
        Map<ScreenKey, PendingQuad> quads = new LinkedHashMap<>();
        Pass pass = new Pass(quads, x, y, scale, playerX, playerZ, range, half);

        for (ChunkDataRegion region : visibleRegions(chunkData, dim, playerX, playerZ, range)) {
            emitRegionLayers(pass, region);
        }

        if (hunt != null) emitHuntLayers(pass, hunt);

        for (PendingQuad q : quads.values()) renderer.quad(q.x, q.y, q.w, q.h, q.color);

        //lines on top of the chunks
        if (renderHighways.get()) {
            Color col = highwayColor.get();
            int toThisDimension = dim == Dimension.Overworld ? 8 : 1;

            for (NetherHighways.Highway highway : NetherHighways.all()) {
                int points = highway.xs.length;
                int segments = highway.closed ? points : points - 1;

                for (int i = 0; i < segments; i++) {
                    int from = i;
                    int to = (i + 1) % points;

                    lineBetweenWorldPoints(renderer,
                        highway.xs[from] * toThisDimension, highway.zs[from] * toThisDimension,
                        highway.xs[to] * toThisDimension, highway.zs[to] * toThisDimension,
                        x, y, half, scale, playerX, playerZ, col);
                }
            }
        }

        if (showInvestigateRange.get() && hunt != null) {
            drawInvestigateRange(renderer, hunt, x, y, half, scale, playerX, playerZ);
        }

        double centerX = x + getWidth() / 2.0;
        double centerY = y + getHeight() / 2.0;

        if (renderTravelDir.get() && hunt != null) {
            double yaw = hunt.travelDirYaw();
            double length = travelDirLineLength.get();

            renderer.line(centerX, centerY,
                centerX - Math.sin(Math.toRadians(yaw)) * length,
                centerY + Math.cos(Math.toRadians(yaw)) * length,
                travelDirColor.get());
        }

        if (renderPlayer.get()) {
            double yaw = mc.player.getYaw();

            double forwardX = centerX - Math.sin(Math.toRadians(yaw)) * 6.2;
            double forwardY = centerY + Math.cos(Math.toRadians(yaw)) * 6.2;
            double backLx = centerX - Math.sin(Math.toRadians(yaw + 135)) * 6.2;
            double backLy = centerY + Math.cos(Math.toRadians(yaw + 135)) * 6.2;
            double backRx = centerX - Math.sin(Math.toRadians(yaw - 135)) * 6.2;
            double backRy = centerY + Math.cos(Math.toRadians(yaw - 135)) * 6.2;

            //the HUD pipeline culls back faces, so both halves of the arrow are wound the same way
            //(the way Meteor's own quads are): centre, then round towards the tip
            renderer.triangle(centerX, centerY, backLx, backLy, forwardX, forwardY, playerColor.get());
            renderer.triangle(centerX, centerY, forwardX, forwardY, backRx, backRy, playerColor.get());
        }
    }

    //the zone a trail goal beside the road is turned for: the activation range as a circle round the
    //account, at that distance in the map's scale, and the two edges of the min-angle cone about the
    //heading as rays from the account -- a goal counts inside the circle and outside the cone. Drawn
    //as the chunks are, without regard to the element's square: a circle wider than it runs outside
    private static final Color INVESTIGATE_RANGE_COLOR = new Color(120, 200, 255, 210);
    private static final int INVESTIGATE_RANGE_SEGMENTS = 128;

    private void drawInvestigateRange(HudRenderer renderer, HighwayScan hunt, double originX, double originY, int half,
                                      double scale, double playerX, double playerZ) {
        double radius = hunt.hwInvestigateActivationRange.get();
        double heading = hunt.travelDirYaw();
        double minAngle = hunt.scanHighwayMinAngle.get();
        if (radius <= 0) return;

        double step = 360.0 / INVESTIGATE_RANGE_SEGMENTS;
        for (int i = 0; i < INVESTIGATE_RANGE_SEGMENTS; i++) {
            double a1 = i * step;
            double a2 = a1 + step;

            lineUnclipped(renderer,
                playerX + Math.cos(Math.toRadians(a1)) * radius, playerZ + Math.sin(Math.toRadians(a1)) * radius,
                playerX + Math.cos(Math.toRadians(a2)) * radius, playerZ + Math.sin(Math.toRadians(a2)) * radius,
                originX, originY, half, scale, playerX, playerZ, INVESTIGATE_RANGE_COLOR);
        }

        for (double edge : new double[]{heading - minAngle, heading + minAngle}) {
            lineUnclipped(renderer, playerX, playerZ,
                playerX - Math.sin(Math.toRadians(edge)) * radius, playerZ + Math.cos(Math.toRadians(edge)) * radius,
                originX, originY, half, scale, playerX, playerZ, INVESTIGATE_RANGE_COLOR);
        }
    }

    /** A line between two world points in the map's scale, drawn whole wherever it falls, as the chunk quads are. */
    private void lineUnclipped(HudRenderer renderer, double worldX1, double worldZ1, double worldX2, double worldZ2,
                               double originX, double originY, int half, double scale,
                               double playerX, double playerZ, Color color) {
        double x1 = (worldX1 - playerX) / 16 * scale + half + originX;
        double y1 = (worldZ1 - playerZ) / 16 * scale + half + originY;
        double x2 = (worldX2 - playerX) / 16 * scale + half + originX;
        double y2 = (worldZ2 - playerZ) / 16 * scale + half + originY;
        renderer.line(x1, y1, x2, y2, color);
    }

    //only the regions the visible window touches, looked up rather than created
    private Collection<ChunkDataRegion> visibleRegions(ChunkDataManager chunkData, Dimension dimension, double playerX, double playerZ, double range) {
        ConcurrentHashMap<RegionPos, ChunkDataRegion> regionList = chunkData.getDimensionRegionList(dimension);

        int minRx = RegionPos.toRegionCoord((int) Math.floor((playerX - range) / 16.0));
        int maxRx = RegionPos.toRegionCoord((int) Math.ceil((playerX + range) / 16.0));
        int minRz = RegionPos.toRegionCoord((int) Math.floor((playerZ - range) / 16.0));
        int maxRz = RegionPos.toRegionCoord((int) Math.ceil((playerZ + range) / 16.0));

        long cells = (long) (maxRx - minRx + 1) * (long) (maxRz - minRz + 1);
        if (cells > regionList.size()) return regionList.values();

        ArrayList<ChunkDataRegion> visible = new ArrayList<>();
        for (int rx = minRx; rx <= maxRx; rx++) {
            for (int rz = minRz; rz <= maxRz; rz++) {
                ChunkDataRegion region = regionList.get(new RegionPos(rx, rz));
                if (region != null) visible.add(region);
            }
        }
        return visible;
    }

    //one frame's mapping from chunk coordinates to the widget
    private static final class Pass {
        final Map<ScreenKey, PendingQuad> acc;
        final double originX, originY, scale, playerX, playerZ, range;
        final int half;

        Pass(Map<ScreenKey, PendingQuad> acc, double originX, double originY, double scale, double playerX, double playerZ, double range, int half) {
            this.acc = acc;
            this.originX = originX;
            this.originY = originY;
            this.scale = scale;
            this.playerX = playerX;
            this.playerZ = playerZ;
            this.range = range;
            this.half = half;
        }

        boolean visible(int startX, int startZ) {
            return Math.abs(playerX - startX) < range && Math.abs(playerZ - startZ) < range;
        }

        void quadAt(double worldX, double worldZ, Color c) {
            if (c == null || c.a <= 0) return;

            double screenX = (worldX - playerX) / 16 * scale + half + originX;
            double screenY = (worldZ - playerZ) / 16 * scale + half + originY;

            ScreenKey key = new ScreenKey(screenX, screenY);
            PendingQuad existing = acc.get(key);

            if (existing == null) {
                acc.put(key, new PendingQuad(screenX, screenY, scale, scale, c));
            } else {
                existing.color = compositeOver(existing.color, c);
            }
        }

        void quad(ChunkPosSerializable chunkPos, Color c) {
            if (visible(chunkPos.getStartX(), chunkPos.getStartZ())) quadAt(chunkPos.getStartX(), chunkPos.getStartZ(), c);
        }

        void quad(ChunkPos chunkPos, Color c) {
            if (visible(chunkPos.getStartX(), chunkPos.getStartZ())) quadAt(chunkPos.getStartX(), chunkPos.getStartZ(), c);
        }
    }

    //the layer sequence, which is also the z-order
    private void emitRegionLayers(Pass p, ChunkDataRegion region) {
        if (showTerrain.get()) {
            Color newColor = newTerrainColor.get();
            Color oldColor = oldTerrainColor.get();
            Color ancientColor = ancientTerrainColor.get();

            for (Map.Entry<ChunkPosSerializable, Integer> entry : region.terrainAge.entrySet()) {
                int v = entry.getValue();
                Color col = v == TERRAIN_AGE_1_19 ? newColor : v == TERRAIN_AGE_1_12 ? oldColor : ancientColor;
                p.quad(entry.getKey(), col);
            }
        }

        if (renderOldChunks.get()) {
            Color col = oldChunkColor.get();
            for (Map.Entry<ChunkPosSerializable, Integer> entry : region.oldChunks.entrySet()) {
                if (entry.getValue() == OLD_CHUNK) p.quad(entry.getKey(), col);
            }
        }

        if (renderNewChunks.get()) {
            Color col = newChunkColor.get();
            for (Map.Entry<ChunkPosSerializable, Integer> entry : region.oldChunks.entrySet()) {
                if (entry.getValue() == NEW_CHUNK) p.quad(entry.getKey(), col);
            }
        }

        //the phase trail is drawn from the region, not from the hunt's goal map, so the visited
        //chunks -- no goals any more -- stay on the map
        if (renderTrailGoals.get()) {
            Color detected = phaseGoalColor.get();
            Color visited = new Color(detected.r, detected.g, detected.b, detected.a * 2 / 5);

            for (Map.Entry<ChunkPosSerializable, Integer> entry : region.goalsPhase.entrySet()) {
                int value = entry.getValue();
                if (value == 0) continue;
                p.quad(entry.getKey(), value < 0 ? visited : detected);
            }
        }
    }

    private void emitHuntLayers(Pass p, HighwayScan hunt) {
        if (renderTrailGoals.get()) {
            TrailGoals trails = hunt.trails();

            Color recent = recentGoalColor.get();
            Color old = oldGoalColor.get();
            Color ancient = ancientGoalColor.get();

            for (ChunkPos goal : trails.goals(TrailGoals.Source.Ancient).keySet()) p.quad(goal, ancient);
            for (ChunkPos goal : trails.goals(TrailGoals.Source.Old).keySet()) p.quad(goal, old);
            for (ChunkPos goal : trails.goals(TrailGoals.Source.Recent).keySet()) p.quad(goal, recent);
        }

        if (renderReturnArea.get()) {
            Color col = returnAreaColor.get();
            for (ChunkPos chunkPos : hunt.returnArea) p.quad(chunkPos, col);

            if (hunt.returnGoal != null) p.quad(hunt.returnGoal, returnGoalColor.get());
        }

        if (renderGoal.get() && hunt.goal != null) p.quad(hunt.goal, goalColor.get());
    }

    /**
     * One line between two world positions, clipped to the element's own box: a highway is thirty
     * million blocks long, and unclipped it is a line across the whole screen. Liang-Barsky against
     * the four edges, which also throws away the lines that miss the box altogether.
     */
    private void lineBetweenWorldPoints(HudRenderer renderer, double worldX1, double worldZ1, double worldX2, double worldZ2,
                                        double originX, double originY, int half, double scale,
                                        double playerX, double playerZ, Color color) {
        double x1 = (worldX1 - playerX) / 16 * scale + half + originX;
        double y1 = (worldZ1 - playerZ) / 16 * scale + half + originY;
        double x2 = (worldX2 - playerX) / 16 * scale + half + originX;
        double y2 = (worldZ2 - playerZ) / 16 * scale + half + originY;

        double dx = x2 - x1;
        double dy = y2 - y1;

        double left = originX;
        double right = originX + getWidth();
        double top = originY;
        double bottom = originY + getHeight();

        double[] edge = {-dx, dx, -dy, dy};
        double[] room = {x1 - left, right - x1, y1 - top, bottom - y1};

        double from = 0;
        double to = 1;

        for (int i = 0; i < 4; i++) {
            if (edge[i] == 0) {
                if (room[i] < 0) return;
                continue;
            }

            double at = room[i] / edge[i];

            if (edge[i] < 0) {
                if (at > to) return;
                if (at > from) from = at;
            } else {
                if (at < from) return;
                if (at < to) to = at;
            }
        }

        renderer.line(x1 + from * dx, y1 + from * dy, x1 + to * dx, y1 + to * dy, color);
    }

    private record ScreenKey(long bitsX, long bitsY) {
        ScreenKey(double x, double y) {
            this(Double.doubleToLongBits(x), Double.doubleToLongBits(y));
        }
    }

    private static final class PendingQuad {
        final double x, y, w, h;
        Color color;

        PendingQuad(double x, double y, double w, double h, Color color) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.color = color;
        }
    }

    //Porter-Duff "src over dst", computed once rather than drawn and blended twice
    private static Color compositeOver(Color dst, Color src) {
        if (src == null || src.a <= 0) return dst;
        if (dst == null || dst.a <= 0) return src;

        double srcA = src.a / 255.0;
        double dstA = dst.a / 255.0;
        double outA = srcA + dstA * (1.0 - srcA);

        if (outA <= 0.0) return new Color(0, 0, 0, 0);

        int outR = (int) Math.round((src.r * srcA + dst.r * dstA * (1.0 - srcA)) / outA);
        int outG = (int) Math.round((src.g * srcA + dst.g * dstA * (1.0 - srcA)) / outA);
        int outB = (int) Math.round((src.b * srcA + dst.b * dstA * (1.0 - srcA)) / outA);

        return new Color(outR, outG, outB, (int) Math.round(outA * 255.0));
    }
}
