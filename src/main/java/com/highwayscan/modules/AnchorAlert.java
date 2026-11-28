package com.highwayscan.modules;

import com.highwayscan.utils.ChatLog;
import com.highwayscan.HighwayScanAddon;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.AutoReconnect;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.block.RespawnAnchorBlock;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.network.packet.s2c.common.DisconnectS2CPacket;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.Set;

public class AnchorAlert extends Module {
    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    private final Setting<Integer> radius = sgGeneral.add(new IntSetting.Builder()
        .name("radius")
        .description("Radius to scan around.")
        .defaultValue(2)
        .sliderRange(2, 10)
        .build()
    );

    private final Setting<Integer> pingBelow = sgGeneral.add(new IntSetting.Builder()
        .name("ping-below")
        .description("Ping if the anchor is below this charge level.")
        .defaultValue(2)
        .sliderRange(1, 4)
        .build()
    );

    public final Setting<Boolean> alertSound = sgGeneral.add(new BoolSetting.Builder()
        .name("alert-sound")
        .description("Sends sound alerts.")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> logOffIfUncharged = sgGeneral.add(new BoolSetting.Builder()
        .name("logout-if-uncharged")
        .description("Logs off when an uncharged anchor is found. Really can't miss it that way.")
        .defaultValue(false)
        .build()
    );

    //the warning is the only thing this module says
    private final ChatLog chat = ChatLog.importantOnly(this);

    public AnchorAlert() {
        super(HighwayScanAddon.CATEGORY, "anchor-alert", "Gives warning if your respawn anchor is uncharged.");
    }

    //anchors already warned about, so one uncharged anchor is one chat line rather than one per tick
    private final Set<BlockPos> alerted = new HashSet<>();

    @Override
    public void onActivate() {
        alerted.clear();
    }

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        scanSurrounding();
    }

    private void disconnect() {
        //an uncharged anchor is still uncharged after a reconnect
        AutoReconnect autoReconnect = Modules.get().get(AutoReconnect.class);
        if (autoReconnect.isActive()) autoReconnect.toggle();

        mc.player.networkHandler.onDisconnect(new DisconnectS2CPacket(Text.literal("[AnchorAlert] RESPAWN ANCHOR UNCHARGED")));
    }

    private void scanSurrounding() {
        if (mc.player == null || mc.world == null) return;

        int rad = radius.get();
        BlockPos playerPos = mc.player.getBlockPos();

        for (int x = -rad; x <= rad; x++) {
            for (int y = -rad; y <= rad; y++) {
                for (int z = -rad; z <= rad; z++) {
                    BlockPos checkPos = playerPos.add(x, y, z);
                    var state = mc.world.getBlockState(checkPos);

                    if (!state.isOf(Blocks.RESPAWN_ANCHOR)) continue;

                    int charges = state.get(RespawnAnchorBlock.CHARGES);

                    if (charges < pingBelow.get()) {
                        if (!alerted.add(checkPos)) continue;

                        chat.important("WARNING: RESPAWN ANCHOR UNCHARGED (" + charges + " REMAINING)");

                        if (alertSound.get()) {
                            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.2f, 1));
                        }

                        if (logOffIfUncharged.get()) {
                            disconnect();
                            return;
                        }
                    } else {
                        //charged back up: warn again if it is ever drained
                        alerted.remove(checkPos);
                    }
                }
            }
        }
    }
}
