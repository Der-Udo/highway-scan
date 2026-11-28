package com.highwayscan;

import com.highwayscan.hud.ChunkRadar;
import com.highwayscan.modules.AnchorAlert;
import com.highwayscan.modules.AutoRegear;
import com.highwayscan.modules.HighwayScan;
import com.highwayscan.modules.AutoTimer;
import com.highwayscan.modules.ChunkAnalysis;
import com.highwayscan.modules.ChunkDataManager;
import com.highwayscan.modules.elytrafly.AddonElytraFly;
import com.highwayscan.pathing.Pathing;
import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudGroup;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.slf4j.Logger;

/**
 * Highway Scan: flies a nether highway in the addon's elytra Bounce mode, detects trails of
 * previously loaded chunks and old terrain beside it, investigates them on foot with baritone and
 * comes back to the road -- with the regear, timer and alerts that keep such a run going.
 *
 * Nothing in this addon talks to anything outside the game: it has no network traffic of its own.
 */
public class HighwayScanAddon extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORY = new Category("Highway Scan");
    public static final HudGroup HUD_GROUP = new HudGroup("Highway Scan");

    @Override
    public void onInitialize() {
        LOG.info("Initializing Highway Scan");
        LOG.info("Highway Scan: Baritone is {} -- highway-scan, auto-regear and addon-elytra-fly need it", Pathing.describe());

        //the data and the analysis first: the modules after them look them up in their constructors
        Modules.get().add(new ChunkDataManager());
        Modules.get().add(new ChunkAnalysis());
        Modules.get().add(new HighwayScan());
        Modules.get().add(new AddonElytraFly());
        Modules.get().add(new AutoRegear());
        Modules.get().add(new AutoTimer());
        Modules.get().add(new AnchorAlert());

        Hud.get().register(ChunkRadar.INFO);
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.highwayscan";
    }

    @Override
    public GithubRepo getRepo() {
        return new GithubRepo("MeteorDevelopment", "meteor-addon-template");
    }
}
