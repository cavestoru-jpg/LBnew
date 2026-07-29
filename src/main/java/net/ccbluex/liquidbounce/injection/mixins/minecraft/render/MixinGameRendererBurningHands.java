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

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.ccbluex.liquidbounce.render.burninghands.BurningHandsRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * BurningHands (exploit-client port): captures the first-person hands into an offscreen mask FBO.
 *
 * In 26.1.2 {@link ItemInHandRenderer#renderHandsWithItems} only SUBMITS render nodes; the
 * actual rasterization happens in {@link FeatureRenderDispatcher#renderAllFeatures()}, which
 * honors {@code RenderSystem.outputColorTextureOverride}/{@code outputDepthTextureOverride}
 * (see {@code RenderType}'s draw path). Vanilla flushes the hand nodes in {@code renderLevel}
 * right after {@code renderItemInHand} returns. The hook sequence per frame is:
 *
 * 1. HEAD: drop last frame's stashed pose (covers frames where the hands are not drawn).
 * 2. BEFORE the {@code renderHandsWithItems} invoke: stash a copy of the hand {@link PoseStack}
 *    (it already contains the inverse view matrix and camera bobbing applied by vanilla).
 * 3. TAIL (model-view stack is back to the state vanilla's own flush would see):
 *    a. redirect output into the HAND_MASK FBO and flush — the vanilla-submitted hand nodes
 *       are rasterized into the mask and the submit storage is cleared;
 *    b. re-submit the hands with the stashed pose and flush again (overrides cleared), so the
 *       hands still land on the main framebuffer — vanilla's later flush becomes a no-op;
 *    c. run the glow -> trail -> composite passes onto the main framebuffer.
 */
@Mixin(GameRenderer.class)
public abstract class MixinGameRendererBurningHands {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    public ItemInHandRenderer itemInHandRenderer;

    @Shadow
    @Final
    private RenderBuffers renderBuffers;

    @Shadow
    @Final
    private FeatureRenderDispatcher featureRenderDispatcher;

    @Unique
    private PoseStack liquidbounce$burningHandsPose;

    @Inject(method = "renderItemInHand", at = @At("HEAD"))
    private void liquidbounce$burningHandsResetPose(CameraRenderState cameraRenderState, float tickDelta,
                                                    Matrix4fc positionMatrix, CallbackInfo ci) {
        this.liquidbounce$burningHandsPose = null;
    }

    @Inject(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    private void liquidbounce$burningHandsStashPose(CameraRenderState cameraRenderState, float tickDelta,
                                                    Matrix4fc positionMatrix, CallbackInfo ci,
                                                    @Local PoseStack poseStack) {
        if (!BurningHandsRenderer.canCapture()) {
            return;
        }
        var copy = new PoseStack();
        copy.last().set(poseStack.last());
        this.liquidbounce$burningHandsPose = copy;
    }

    @Inject(method = "renderItemInHand", at = @At("TAIL"))
    private void liquidbounce$burningHandsCapture(CameraRenderState cameraRenderState, float tickDelta,
                                                  Matrix4fc positionMatrix, CallbackInfo ci) {
        var pose = this.liquidbounce$burningHandsPose;
        this.liquidbounce$burningHandsPose = null;
        if (pose == null || !BurningHandsRenderer.canCapture()) {
            return;
        }

        // (a) Rasterize the vanilla-submitted hand nodes into the HAND_MASK FBO.
        if (!BurningHandsRenderer.beginMaskCapture()) {
            // Mask capture unavailable: leave the submit storage untouched so vanilla's
            // own flush still draws the hands to the main framebuffer.
            return;
        }
        try {
            this.featureRenderDispatcher.renderAllFeatures();
            this.renderBuffers.bufferSource().endBatch();
        } finally {
            BurningHandsRenderer.endMaskCapture();
        }

        // (b) Re-submit the hands (step (a) consumed the vanilla submissions) and draw them
        // onto the main framebuffer right away, preserving the source's draw order
        // (hands first, composite glow on top).
        this.itemInHandRenderer.renderHandsWithItems(
                tickDelta,
                pose,
                this.featureRenderDispatcher.getSubmitNodeStorage(),
                this.minecraft.player,
                this.minecraft.getEntityRenderDispatcher().getPackedLightCoords(this.minecraft.player, tickDelta)
        );
        this.featureRenderDispatcher.renderAllFeatures();
        this.renderBuffers.bufferSource().endBatch();

        // (c) Glow -> trail -> composite.
        BurningHandsRenderer.runPasses();
    }
}
