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
import net.minecraft.client.DeltaTracker;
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
 * (see {@code RenderType#draw}). Vanilla flushes the hand nodes in {@code renderLevel} right
 * after {@code renderItemInHand} returns (and the screen effects are submitted).
 *
 * The hook sequence per frame is:
 *
 * 1. HEAD of {@code renderItemInHand}: drop last frame's stashed pose (covers frames where
 *    the hands are not drawn at all — third person, spectator, hidden GUI, ...).
 * 2. BEFORE the {@code renderHandsWithItems} invoke: stash a copy of the hand {@link PoseStack}
 *    (it already contains the inverse view-rotation and camera bobbing applied by vanilla) and
 *    the tick delta, so the hands can be re-submitted identically later.
 * 3. AFTER vanilla's own hand flush in {@code renderLevel} (the {@code renderAllFeatures} +
 *    {@code endBatch} pair right after {@code renderItemInHand} and the screen effects) — the
 *    hands are now on screen, drawn by vanilla itself with its own matrices (no custom re-draw
 *    on the main framebuffer — an earlier version flushed the re-submit manually inside
 *    {@code renderItemInHand}, which produced a duplicated, world-detached hand copy):
 *    a. point the output overrides at the HAND_MASK FBO;
 *    b. re-submit the hands with the stashed pose and flush — the nodes are rasterized into
 *       the mask with the very same model-view/projection state vanilla just used;
 *    c. clear the overrides and run the glow -> trail -> composite passes onto the main
 *       framebuffer.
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

    @Unique
    private float liquidbounce$burningHandsTickDelta;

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
        this.liquidbounce$burningHandsTickDelta = tickDelta;
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endBatch()V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsCapture(DeltaTracker deltaTracker, CallbackInfo ci) {
        var pose = this.liquidbounce$burningHandsPose;
        this.liquidbounce$burningHandsPose = null;
        if (pose == null || !BurningHandsRenderer.canCapture()) {
            return;
        }
        if (!BurningHandsRenderer.beginMaskCapture()) {
            return;
        }
        try {
            // Vanilla's flush above already drew the hands to the main framebuffer and cleared
            // the submit storage. Re-submit an identical copy so it can be rasterized into the
            // HAND_MASK FBO with the same matrices vanilla just used.
            this.itemInHandRenderer.renderHandsWithItems(
                    this.liquidbounce$burningHandsTickDelta,
                    pose,
                    this.featureRenderDispatcher.getSubmitNodeStorage(),
                    this.minecraft.player,
                    this.minecraft.getEntityRenderDispatcher()
                            .getPackedLightCoords(this.minecraft.player, this.liquidbounce$burningHandsTickDelta)
            );
            this.featureRenderDispatcher.renderAllFeatures();
            this.renderBuffers.bufferSource().endBatch();
        } finally {
            BurningHandsRenderer.endMaskCapture();
        }

        // Glow -> trail -> composite onto the main framebuffer.
        BurningHandsRenderer.runPasses();
    }
}
