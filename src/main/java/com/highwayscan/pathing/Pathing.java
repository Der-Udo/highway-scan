package com.highwayscan.pathing;

import com.highwayscan.HighwayScanAddon;
import meteordevelopment.meteorclient.systems.modules.Module;
import com.highwayscan.utils.ChatLog;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.util.math.BlockPos;

import java.util.Optional;

/**
 * The addon's one door to Baritone. No module names a Baritone class: every walk is asked for here,
 * and the code that talks to Baritone sits in {@link BaritoneBridge}, a class the game never loads
 * unless Baritone is there. Any Baritone build that ships the {@code baritone.api} package will do:
 * the official jar (mod id "baritone"), Meteor's own build ("baritone-meteor") or a fork.
 */
public final class Pathing {
    private Pathing() {
    }

    /** Where to walk, said without Baritone's goal classes. */
    public sealed interface Target permits XZ, Near, Block, WithinReach {
    }

    /** Any height at these x and z. */
    public record XZ(int x, int z) implements Target {
    }

    /** Within range blocks of a position. */
    public record Near(BlockPos pos, int range) implements Target {
    }

    /** Standing on this position. */
    public record Block(BlockPos pos) implements Target {
    }

    /** Anywhere a block can be used from: its box within reach of where the eyes would be. */
    public record WithinReach(BlockPos of, double reach) implements Target {
    }

    private static Boolean present;

    /** Whether a Baritone with the API package is loaded. Looked up once: mods do not come and go. */
    public static boolean available() {
        if (present == null) {
            try {
                Class.forName("baritone.api.BaritoneAPI", false, Pathing.class.getClassLoader());
                present = true;
            } catch (ClassNotFoundException | LinkageError e) {
                present = false;
            }
        }

        return present;
    }

    /** The loaded Baritone's mod id and version for the log, or "none". */
    public static String describe() {
        for (String id : new String[]{"baritone", "baritone-meteor"}) {
            Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer(id);
            if (mod.isPresent()) return id + " " + mod.get().getMetadata().getVersion().getFriendlyString();
        }

        return available() ? "a Baritone build under another mod id" : "none";
    }

    /**
     * True when Baritone is there. Otherwise the module says in chat what is missing, switches
     * itself off again and gets false back -- the first line of every Baritone-using module's
     * onActivate.
     */
    public static boolean require(Module module, ChatLog chat) {
        if (available()) return true;

        chat.importantError(module.title,"needs Baritone: no Baritone jar for Minecraft 1.21.11 is loaded. Turning off again.");
        HighwayScanAddon.LOG.warn("{} switched off: Baritone is not loaded", module.name);
        if (module.isActive()) module.toggle();
        return false;
    }

    /** Drops whatever Baritone was doing and sends it towards the target. */
    public static void pathTo(Target target) {
        if (available()) BaritoneBridge.pathTo(target);
    }

    /** Stops Baritone, goal and path. */
    public static void cancel() {
        if (available()) BaritoneBridge.cancel();
    }

    /** Whether Baritone is walking a path or still holds a goal it works towards. */
    public static boolean busy() {
        return available() && BaritoneBridge.busy();
    }
}
