package com.highwayscan.mixin;

import com.highwayscan.modules.elytrafly.AddonElytraFly;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bounce's recast on landing for the addon's own ElytraFly, the same hook the client's
 * LivingEntityMixin.recastOnLand gives its own module: the tick isGliding() turns false for the
 * player, the glide is started again and the call answers true.
 */
@Mixin(LivingEntity.class)
public abstract class ElytraRecastMixin {
    @Unique
    private boolean highwayScan$previousGliding = false;

    @Inject(method = "isGliding", at = @At("TAIL"), cancellable = true)
    private void highwayScan$recastOnLand(CallbackInfoReturnable<Boolean> cir) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if ((Object) this != mc.player) return;

        boolean gliding = cir.getReturnValue();
        if (highwayScan$previousGliding && !gliding) {
            AddonElytraFly efly = Modules.get() == null ? null : Modules.get().get(AddonElytraFly.class);
            if (efly != null && efly.recastOnLand()) cir.setReturnValue(true);
        }
        highwayScan$previousGliding = gliding;
    }
}
