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
package net.ccbluex.liquidbounce.injection.mixins.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.PerspectiveEvent;
import net.minecraft.client.CameraType;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 1.21.11 only: the camera type the fire / water / in-wall overlays are drawn for. On 26.1 they take it from the
 * extracted options state (GameRenderer.extractOptions, which MixinGameRenderer's PerspectiveEvent hook covers;
 * {@code renderScreenEffect(optionsState.cameraType.isFirstPerson(), ...)}, 26.1.2 GameRenderer.java:762). 1.21.11's
 * ScreenEffectRenderer reads the option itself (ScreenEffectRenderer.java:61), so the same event is applied there:
 * FreeLook / FreeCam / QuickPerspectiveSwap get the same overlays on both versions.
 */
@Mixin(ScreenEffectRenderer.class)
public abstract class MixinScreenEffectRendererPerspective {

    @ModifyExpressionValue(method = "renderScreenEffect", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getCameraType()Lnet/minecraft/client/CameraType;"))
    private CameraType hookPerspectiveEvent(CameraType original) {
        return EventManager.INSTANCE.callEvent(new PerspectiveEvent(original)).getPerspective();
    }

}
