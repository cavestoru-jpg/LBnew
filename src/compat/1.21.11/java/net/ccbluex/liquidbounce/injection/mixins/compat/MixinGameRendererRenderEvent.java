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

import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.GameRenderEvent;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 1.21.11 only: where {@link GameRenderEvent} fires. On 26.1 it fires at {@code GameRenderer.render} HEAD, which runs
 * after {@code extract} has updated the camera and its render state (26.1.2 Minecraft.java:1367 extract, :1371 render;
 * GameRenderer.java:435 extractCamera). Listeners submit entities relative to
 * {@code levelRenderState.cameraRenderState.pos} (BlinkEspMode, ModuleLagRange), so they need THIS frame's camera.
 * On 1.21.11 render HEAD comes before both {@code updateCamera} (GameRenderer.java:505) and {@code extractCamera}
 * (renderLevel :754), so the event fires right after updateCamera instead, with the camera render state filled the
 * way renderLevel's own {@code extractCamera} will fill it (pure assignments from mainCamera, :812-819). A frame
 * FrameSync skips still fires nothing, as on 26.1 (MixinGameRenderer cancels render at HEAD).
 */
@Mixin(GameRenderer.class)
public abstract class MixinGameRendererRenderEvent {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private Camera mainCamera;

    @Shadow
    protected abstract void extractCamera(float partialTicks);

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;updateCamera(Lnet/minecraft/client/DeltaTracker;)V", shift = At.Shift.AFTER))
    private void hookGameRenderEvent(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (this.minecraft.level != null && this.mainCamera.isInitialized() && this.mainCamera.entity() != null) {
            this.extractCamera(deltaTracker.getGameTimeDeltaPartialTick(true));
        }
        EventManager.INSTANCE.callEvent(GameRenderEvent.INSTANCE);
    }

}
