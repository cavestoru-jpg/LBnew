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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.render;

import net.ccbluex.liquidbounce.render.burninghands.BurningHandsRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * BurningHands (exploit-client port), capture-by-redirect: VANILLA itself rasterizes the
 * first-person hands into the module's HAND_MASK FBO, so the capture state (HUD 3D
 * projection, model-view, pose, light) is bit-correct by construction — no pose stashing,
 * no re-submission, no private dispatcher.
 *
 * {@code RenderType#draw} honors {@code RenderSystem.outputColorTextureOverride} /
 * {@code outputDepthTextureOverride} when rasterizing buffered meshes, so redirecting the
 * output around vanilla's hand flush captures everything it draws:
 *
 * 1. BEFORE the {@code renderAllFeatures} invoke in {@code renderLevel} (the hand flush):
 *    clear HAND_MASK and point the overrides at it. Vanilla then rasterizes the hand submit
 *    nodes into the mask with its own guaranteed-correct state. (The storage at that point
 *    can also contain screen-effect submits — nausea/portal/fire overlays; they land in the
 *    mask too and are blitted back 1:1 by the blit pass, which is visually identical.)
 * 2. AFTER the invoke: restore the overrides to null (the following vanilla
 *    {@code endBatch} and the rest of the frame render normally).
 * 3. AFTER the {@code endBatch} invoke: run the passes — blit the mask back onto the main
 *    framebuffer (hands reappear on screen), then glow -> trail -> composite.
 */
@Mixin(GameRenderer.class)
public abstract class MixinGameRendererBurningHands {

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures()V"))
    private void liquidbounce$burningHandsBeginCapture(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (BurningHandsRenderer.canCapture()) {
            BurningHandsRenderer.beginMaskCapture();
        }
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures()V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsEndCapture(DeltaTracker deltaTracker, CallbackInfo ci) {
        BurningHandsRenderer.endMaskCapture();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endBatch()V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsComposite(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!BurningHandsRenderer.canCapture()) {
            return;
        }
        // Vanilla's hands are captured in the mask: blit them back, then glow -> trail -> composite.
        BurningHandsRenderer.runPasses();
    }
}
