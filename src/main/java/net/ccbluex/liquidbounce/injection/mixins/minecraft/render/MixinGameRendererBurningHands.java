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
 * Key mechanic (verified in 26.1.2 bytecode): {@code RenderType#draw} honors
 * {@code RenderSystem.outputColorTextureOverride}/{@code outputDepthTextureOverride}, BUT
 * {@code FeatureRenderDispatcher.renderAllFeatures()} and every feature renderer contain
 * ZERO {@code endBatch} calls — they only build meshes into the shared buffer source and
 * clear the submit storage. The actual rasterization of the hand submits happens at the
 * {@code MultiBufferSource$BufferSource.endBatch()} invoke in {@code renderLevel} that
 * FOLLOWS the {@code renderAllFeatures} call. Therefore the override window must span
 * BOTH invokes:
 *
 * 1. BEFORE the {@code renderAllFeatures} invoke: clear HAND_MASK and point the overrides
 *    at it. Vanilla then builds the hand meshes (storage cleared) and rasterizes them at
 *    the following {@code endBatch} — into HAND_MASK, with vanilla's own matrices.
 *    (Anything else pending in the buffer source at that point — screen effects, glint,
 *    leftover world meshes — lands in the mask too and is blitted back 1:1, which is
 *    visually identical: alpha compositing over transparent black is exactly reproduced
 *    by the blit's premultiplied-alpha blend.)
 * 2. AFTER the {@code endBatch} invoke: restore the overrides to null, then run the
 *    passes — blit the mask back onto the main framebuffer (hands reappear on screen),
 *    then glow -> trail -> composite.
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
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endBatch()V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsEndCaptureAndComposite(DeltaTracker deltaTracker, CallbackInfo ci) {
        // The hand meshes were just rasterized into HAND_MASK (overrides were still set).
        BurningHandsRenderer.endMaskCapture();
        if (!BurningHandsRenderer.canCapture()) {
            return;
        }
        // Blit the captured hands back onto the screen, then glow -> trail -> composite.
        BurningHandsRenderer.runPasses();
    }
}
