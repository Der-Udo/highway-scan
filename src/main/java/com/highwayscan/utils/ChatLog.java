package com.highwayscan.utils;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;

/**
 * A module's chat output in two stages, each with its own switch in the module's "Chat" group:
 *
 *  - log-important (on by default): findings, warnings, errors and why the account logs off.
 *  - log-debug (off by default): the routine steps and what the module sees along the way.
 *
 * A module only gets the switches for the stages it actually uses. A message for a stage the
 * module has no switch for is not shown.
 *
 * Only the chat is switched: what the modules write to the game log is not affected.
 */
public final class ChatLog {
    private final Setting<Boolean> important;
    private final Setting<Boolean> debug;

    private ChatLog(Module module, boolean withImportant, boolean withDebug, boolean debugByDefault) {
        SettingGroup sg = module.settings.createGroup("Chat");

        important = !withImportant ? null : sg.add(new BoolSetting.Builder()
            .name("log-important")
            .description("Say in chat what matters: findings, warnings, errors and why the account logs off.")
            .defaultValue(true)
            .build()
        );

        debug = !withDebug ? null : sg.add(new BoolSetting.Builder()
            .name("log-debug")
            .description("Say in chat the routine steps and what the module sees along the way.")
            .defaultValue(debugByDefault)
            .build()
        );
    }

    /** Both switches, log-important and log-debug. */
    public static ChatLog both(Module module) {
        return new ChatLog(module, true, true, false);
    }

    /** Only log-important, for a module that has nothing routine to say. */
    public static ChatLog importantOnly(Module module) {
        return new ChatLog(module, true, false, false);
    }

    /** Only log-debug, for a module whose every message is routine. */
    public static ChatLog debugOnly(Module module) {
        return new ChatLog(module, false, true, false);
    }

    public boolean importantOn() {
        return important != null && important.get();
    }

    public boolean debugOn() {
        return debug != null && debug.get();
    }

    public void important(String message) {
        if (importantOn()) ChatUtils.info(message);
    }

    public void importantError(String prefix, String message) {
        if (importantOn()) ChatUtils.errorPrefix(prefix, message);
    }

    public void debug(String message) {
        if (debugOn()) ChatUtils.info(message);
    }
}
