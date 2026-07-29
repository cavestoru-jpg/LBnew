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
import net.minecraft.client.renderer.state.GameRenderState;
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
 * In 26.1.2 {@link ItemInHandRenderer#renderHandsWithItems} only SUBMITS render nodes
 * (each node stores a {@code PoseStack.Pose.copy()}); rasterization happens later in
 * {@code FeatureRenderDispatcher.renderAllFeatures()}, which honors
 * {@code RenderSystem.outputColorTextureOverride}/{@code outputDepthTextureOverride}
 * (see {@code RenderType#draw}).
 *
 * The hook sequence per frame is:
 *
 * 1. BEFORE the vanilla {@code renderHandsWithItems} invoke: push the hand {@link PoseStack}
 *    (the method mutates the passed pose with the xBob/yBob rotations and does NOT restore it —
 *    verified in bytecode: 0 pushPose/0 popPose in {@code renderHandsWithItems} itself).
 * 2. AFTER the invoke: pop back to the exact pose vanilla saw, then call
 *    {@code renderHandsWithItems} a SECOND time with the SAME pose object and the SAME light
 *    vanilla computes at the call site
 *    ({@code minecraft.getEntityRenderDispatcher().getPackedLightCoords(player, tickDelta)}),
 *    but submitting into the module's PRIVATE {@code SubmitNodeStorage}. The stored pose copies
 *    are therefore byte-identical to vanilla's.
 * 3. IMMEDIATELY BEFORE vanilla's own {@code renderAllFeatures} invoke in {@code renderLevel}
 *    (state bit-identical to vanilla's hand rasterization — model-view stack untouched since
 *    {@code renderItemInHand}'s pop, HUD 3D projection set just before the hand section):
 *    flush the private storage through the module's private {@code FeatureRenderDispatcher}
 *    with the output overrides pointing at HAND_MASK.
 * 4. AFTER vanilla's flush + {@code endBatch} (hands on screen): run the
 *    glow -> trail -> composite passes onto the main framebuffer.
 *    Vanilla draws the on-screen hands entirely by itself — no custom re-draw on the main
 *    framebuffer.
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
    private GameRenderState gameRenderState;

    @Unique
    private boolean liquidbounce$burningHandsGuarded;

    @Inject(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    private void liquidbounce$burningHandsGuardPose(CameraRenderState cameraRenderState, float tickDelta,
                                                    Matrix4fc positionMatrix, CallbackInfo ci,
                                                    @Local PoseStack poseStack) {
        this.liquidbounce$burningHandsGuarded = false;
        if (!BurningHandsRenderer.canCapture()) {
            return;
        }
        // renderHandsWithItems mutates the top pose and does not restore it; keep a copy on
        // the stack so the second call sees the identical entry pose.
        poseStack.pushPose();
        this.liquidbounce$burningHandsGuarded = true;
    }

    @Inject(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsSubmitCopy(CameraRenderState cameraRenderState, float tickDelta,
                                                     Matrix4fc positionMatrix, CallbackInfo ci,
                                                     @Local PoseStack poseStack) {
        if (!this.liquidbounce$burningHandsGuarded) {
            return;
        }
        this.liquidbounce$burningHandsGuarded = false;
        // Restore the exact pose vanilla's call saw, then submit an identical second copy
        // into the module's private storage.
        poseStack.popPose();
        this.itemInHandRenderer.renderHandsWithItems(
                tickDelta,
                poseStack,
                BurningHandsRenderer.submitStorage(),
                this.minecraft.player,
                this.minecraft.getEntityRenderDispatcher().getPackedLightCoords(this.minecraft.player, tickDelta)
        );
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures()V"))
    private void liquidbounce$burningHandsCaptureMask(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!BurningHandsRenderer.canCapture()) {
            BurningHandsRenderer.clearCapturedGeometry();
            return;
        }
        // Immediately before vanilla's own hand flush: the RenderSystem model-view stack and
        // the HUD 3D projection are exactly what vanilla's hand rasterization is about to use.
        BurningHandsRenderer.captureMask(this.gameRenderState);
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endBatch()V",
            shift = At.Shift.AFTER))
    private void liquidbounce$burningHandsComposite(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!BurningHandsRenderer.canCapture()) {
            return;
        }
        // Vanilla's hands are on screen, the mask is captured: glow -> trail -> composite.
        BurningHandsRenderer.runPasses();
    }
}
