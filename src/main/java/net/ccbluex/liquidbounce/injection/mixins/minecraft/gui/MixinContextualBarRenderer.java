/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui;

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud2;
import net.minecraft.client.gui.contextualbar.ContextualBarRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides the vanilla experience level number while Hud2's own hotbar renders it instead.
 */
@Mixin(ContextualBarRenderer.class)
public interface MixinContextualBarRenderer {

    //? if >=26.1 {
    @Inject(method = "extractExperienceLevel", at = @At("HEAD"), cancellable = true)
    //?} else {
    /*@Inject(method = "renderExperienceLevel", at = @At("HEAD"), cancellable = true)
    *///?}
    private static void hud2$hideLevel(CallbackInfo ci) {
        if (ModuleHud2.shouldHideVanillaXp()) {
            ci.cancel();
        }
    }

}
