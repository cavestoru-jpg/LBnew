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

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.GameRenderEvent;
import net.ccbluex.liquidbounce.event.events.PerspectiveEvent;
import net.ccbluex.liquidbounce.event.events.ScreenRenderEvent;
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent;
import net.ccbluex.liquidbounce.features.module.modules.fun.ModuleDankBobbing;
import net.ccbluex.liquidbounce.features.module.modules.render.*;
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment;
import net.ccbluex.liquidbounce.utils.collection.Pools;
import net.ccbluex.liquidbounce.utils.render.WorldToScreen;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
//? if >=26.1 {
import net.minecraft.client.renderer.Lightmap;
//?} else {
/*import net.minecraft.client.renderer.LightTexture;
*///?}
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if <26.1 {
/*import net.ccbluex.liquidbounce.features.module.modules.combat.aimbot.ModuleDroneControl;
import net.ccbluex.liquidbounce.features.module.modules.render.frageffects.ModuleFragEffects;
import net.minecraft.client.player.AbstractClientPlayer;
import org.joml.Quaternionf;
*///?}

@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    public abstract Minecraft getMinecraft();

    @Shadow
    @Final
    private Camera mainCamera;

    @Shadow
    public abstract void tick();

    //? if >=26.1 {
    @Shadow
    @Final
    private Lightmap lightmap;
    //?} else {
    /*@Shadow
    @Final
    private LightTexture lightTexture;
    *///?}

    //? if >=26.1 {
    /**
     * FrameSync decides once per loop iteration whether this frame's extract+render pair
     * runs. Cancelling extract skips the CPU-side render-state build; the paired check in
     * {@link #hookGameRender} skips the GPU submission. The client loop itself keeps
     * spinning, so input polling, picking and ticks stay at full rate.
     */
    @Inject(method = "extract", at = @At("HEAD"), cancellable = true)
    private void hookFrameSyncExtract(CallbackInfo ci) {
        if (ModuleFrameSync.INSTANCE.startFrame()) {
            ci.cancel();
        }
    }
    //?} else {
    /*// 1.21.11 has no GameRenderer.extract, and Minecraft.runTick clears the main target before render: FrameSync
    // decides the frame at that clear instead (compat MixinMinecraftFrameSync).
    *///?}

    /**
     * Hook game render event
     */
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    public void hookGameRender(CallbackInfo callbackInfo) {
        // 1.21.11: a skipped frame also skips render's camera update and focus-loss pause check
        // (GameRenderer.java:491-505); 26.1 runs both outside the skippable pair (GameRenderer.update, Minecraft.java:1419).
        if (ModuleFrameSync.INSTANCE.isFrameSkipped()) {
            callbackInfo.cancel();
            return;
        }
        // 1.21.11 fires it after this frame's camera update instead (compat MixinGameRendererRenderEvent): there render
        // HEAD comes before updateCamera and extractCamera, 26.1 extracts the camera before render.
        //? if >=26.1 {
        EventManager.INSTANCE.callEvent(GameRenderEvent.INSTANCE);
        //?}
    }

    //? if >=26.1 {
    @Inject(method = "extractCamera", at = @At("TAIL"))
    private void hookWorldToScreenMatricesInExtract(
        DeltaTracker deltaTracker,
        float worldPartialTicks,
        float cameraEntityPartialTicks,
        CallbackInfo ci,
        @Local(name = "cameraState") CameraRenderState cameraState
    ) {
        WorldToScreen.setMatrices(cameraState.projectionMatrix, cameraState.viewRotationMatrix, cameraState.pos);
    }
    //?} else {
    /*// 1.21.11 has no extractCamera(DeltaTracker, float, float), and its CameraRenderState carries no matrices
    // (state/CameraRenderState.java:15-19). Same three inputs as 26.1's extractCamera TAIL, taken where renderLevel
    // builds them: the projection BEFORE bob and nausea (renderLevel mutates this returned matrix in place right after,
    // GameRenderer.java:765-777; setMatrices copies it now), the camera rotation matrix renderLevel builds at :781-782,
    // and the camera position. hookBasicProjectionMatrix (aspect) has already run inside getProjectionMatrix, as
    // MixinProjection had on 26.1.
    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;getProjectionMatrix(F)Lorg/joml/Matrix4f;"))
    private Matrix4f hookWorldToScreenMatricesInExtract(Matrix4f projectionMatrix) {
        WorldToScreen.setMatrices(
            projectionMatrix,
            new Matrix4f().rotation(this.mainCamera.rotation().conjugate(new Quaternionf())),
            this.mainCamera.position()
        );
        return projectionMatrix;
    }
    *///?}

    /**
     * Hook world render event
     */
    //? if >=26.1 {
    @Inject(method = "renderLevel", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/state/level/CameraEntityRenderState;isSleeping:Z", opcode = Opcodes.GETFIELD))
    public void hookWorldRender(
        DeltaTracker deltaTracker,
        CallbackInfo ci,
        @Local(name = "projectionMatrix") Matrix4f projectionMatrix,
        @Local(name = "modelViewMatrix") Matrix4fc modelViewMatrix
    ) {
    //?} else {
    /*// 1.21.11 has no CameraEntityRenderState. Same point as 26.1's isSleeping read: right after popPush("hand")
    // (GameRenderer.java:794, bc @510), which is unconditional - the LivingEntity.isSleeping call after it is not.
    // Matrix4f locals there: slot 7 = the projection (ordinal 0), slot 14 = matrix4f2, the camera rotation (ordinal 1).
    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=hand", shift = At.Shift.AFTER))
    public void hookWorldRender(
        DeltaTracker deltaTracker,
        CallbackInfo ci,
        @Local(ordinal = 1) Matrix4f modelViewMatrix
    ) {
    *///?}
        var newMatStack = Pools.MatStack.borrow();
        try {
            newMatStack.mulPose(modelViewMatrix);
            WorldRenderEnvironment.beginWorldFrame(minecraft.getMainRenderTarget(), newMatStack, this.mainCamera);
            EventManager.INSTANCE.callEvent(
                new WorldRenderEvent(newMatStack, this.mainCamera, deltaTracker.getGameTimeDeltaPartialTick(false))
            );
        } finally {
            WorldRenderEnvironment.endWorldFrame();
            Pools.MatStack.recycle(newMatStack);
        }
    }

    @ModifyArg(
        method = "renderLevel",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/fog/FogRenderer;getBuffer(Lnet/minecraft/client/renderer/fog/FogRenderer$FogMode;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;")
    )
    private FogRenderer.FogMode disableFog(FogRenderer.FogMode fogMode) {
        var fogValueGroup = ModuleCustomAmbience.FogValueGroup.INSTANCE;
        if (fogValueGroup.getRunning() && ModuleCustomAmbience.FogValueGroup.INSTANCE.getDisableWorldFog()) {
            return FogRenderer.FogMode.NONE;
        }
        return fogMode;
    }

    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    public void drawItemCharms(ItemInHandRenderer instance, float frameInterp, PoseStack poseStack,
                               SubmitNodeCollector submitNodeCollector, LocalPlayer player, int lightCoords,
                               Operation<Void> original) {
        //? if >=26.1 {
        ModuleItemChams.Lightmap.INSTANCE.applyToTexture(this.lightmap.getTextureView());
        original.call(instance, frameInterp, poseStack, submitNodeCollector, player, lightCoords);
        ModuleItemChams.Lightmap.INSTANCE.resetTexture(this.lightmap.getTextureView());
        //?} else {
        /*ModuleItemChams.Lightmap.INSTANCE.applyToTexture(this.lightTexture.getTextureView());
        original.call(instance, frameInterp, poseStack, submitNodeCollector, player, lightCoords);
        ModuleItemChams.Lightmap.INSTANCE.resetTexture(this.lightTexture.getTextureView());
        *///?}
    }

    /**
     * Hook screen render event
     */
    //? if >=26.1 {
    @Inject(method = "extractGui", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;extractRenderStateWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
            shift = At.Shift.AFTER))
    public void hookScreenRender(DeltaTracker deltaTracker, boolean shouldRenderLevel, boolean resourcesLoaded,
        CallbackInfo ci, @Local(name = "graphics") GuiGraphicsExtractor graphics) {
    //?} else {
    /*// 1.21.11 has no extractGui: the screen is drawn inside render (GameRenderer.java:558, bc @627, the only call).
    // GuiGraphics is the only local of its type in render (slot 8).
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;renderWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
            shift = At.Shift.AFTER))
    public void hookScreenRender(DeltaTracker deltaTracker, boolean advanceGameTime,
        CallbackInfo ci, @Local GuiGraphics graphics) {
    *///?}
        EventManager.INSTANCE.callEvent(new ScreenRenderEvent(graphics, deltaTracker.getGameTimeDeltaPartialTick(false)));
    }

    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    //? if >=26.1 {
    private void injectHurtCam(CameraRenderState cameraState, PoseStack poseStack, CallbackInfo ci) {
    //?} else {
    /*private void injectHurtCam(PoseStack poseStack, float partialTicks, CallbackInfo ci) {
    *///?}
        if (ModuleNoHurtCam.INSTANCE.getRunning()) {
            ci.cancel();
        }
    }

    /**
     * Keeps the vanilla 26.1 walk interpolation inputs while applying the custom bobbing strength.
     *
     * @see net.minecraft.client.renderer.GameRenderer#bobView(net.minecraft.client.renderer.state.level.CameraRenderState, com.mojang.blaze3d.vertex.PoseStack)
     * @see net.minecraft.client.Camera#extractRenderState(net.minecraft.client.renderer.state.level.CameraRenderState, float)
     * @see net.minecraft.client.renderer.state.level.CameraEntityRenderState#backwardsInterpolatedWalkDistance
     * @see net.minecraft.client.renderer.state.level.CameraEntityRenderState#bob
     */
    @Inject(method = "bobView", at = @At("HEAD"), cancellable = true)
    //? if >=26.1 {
    private void injectBobView(CameraRenderState cameraState, PoseStack poseStack, CallbackInfo ci) {
    //?} else {
    /*private void injectBobView(PoseStack poseStack, float partialTicks, CallbackInfo ci) {
    *///?}
        if (ModuleNoBob.INSTANCE.getRunning() ||
            ModuleTracers.INSTANCE.getRunning() ||
            (ModuleItemESP.INSTANCE.getRunning() && ModuleItemESP.INSTANCE.getShowTracers()) ||
            ModuleStorageESP.INSTANCE.showTracers()) {

            ci.cancel();
            return;
        }

        if (!ModuleDankBobbing.INSTANCE.getRunning()) {
            return;
        }

        //? if >=26.1 {
        final var entityRenderState = cameraState.entityRenderState;
        if (!entityRenderState.isPlayer) {
            return;
        }

        float additionalBobbing = ModuleDankBobbing.INSTANCE.getMotion();
        float g = entityRenderState.backwardsInterpolatedWalkDistance;
        float h = entityRenderState.bob;
        //?} else {
        /*// 1.21.11 has no CameraEntityRenderState: the same values vanilla bobView reads (GameRenderer.java:432-435).
        if (!(this.minecraft.getCameraEntity() instanceof AbstractClientPlayer player)) {
            return;
        }

        float additionalBobbing = ModuleDankBobbing.INSTANCE.getMotion();
        final var avatarState = player.avatarState();
        float g = avatarState.getBackwardsInterpolatedWalkDistance(partialTicks);
        float h = avatarState.getInterpolatedBob(partialTicks);
        *///?}
        poseStack.translate(Mth.sin(g * Mth.PI) * h * 0.5f, -Math.abs(Mth.cos(g * Mth.PI) * h), 0.0f);
        poseStack.mulPose(Axis.ZP.rotationDegrees(Mth.sin(h * Mth.PI) * h * (3.0F + additionalBobbing)));
        poseStack.mulPose(Axis.XP.rotationDegrees(Math.abs(Mth.cos(h * Mth.PI - (0.2F + additionalBobbing)) * h) * 5.0F));

        ci.cancel();
    }

    @Inject(method = "resize", at = @At("HEAD"))
    private void hookBlurEffectResize(int width, int height, CallbackInfo ci) {
    }

    @Inject(method = "displayItemActivation", at = @At("HEAD"), cancellable = true)
    private void hookShowFloatingItem(ItemStack floatingItem, CallbackInfo ci) {
        if (!ModuleAntiBlind.canRender(DoRender.FLOATING_ITEMS)) {
            ci.cancel();
        }
    }

    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Ljava/lang/Math;max(FF)F", ordinal = 0, remap = false))
    private float hookAntiNausea(float original) {
        if (!ModuleAntiBlind.canRender(DoRender.NAUSEA)) {
            return 0f;
        }

        return original;
    }

    //? if >=26.1 {
    @ModifyExpressionValue(method = "extractOptions",
    //?} else {
    /*// 1.21.11 has no extractOptions; the reads of the camera type its 26.1 value fed are made directly: in
    // renderItemInHand (GameRenderer.java:456) and the 3D crosshair in renderLevel (:811), plus updateCamera's two
    // (:743), which stand in for 26.1's Camera.alignWithEntity reads that MixinCamera hooks there.
    @ModifyExpressionValue(method = {"updateCamera", "renderItemInHand", "renderLevel"},
    *///?}
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/Options;getCameraType()Lnet/minecraft/client/CameraType;"
            )
    )
    private CameraType hookPerspectiveEventOnCamera(CameraType original) {
        return EventManager.INSTANCE.callEvent(new PerspectiveEvent(original)).getPerspective();
    }
    //? if <26.1 {
    /*// 1.21.11 counterpart of MixinCamera's 26.1 hookGetFov: the world fov's intValue (getFov(Camera, float, boolean),
    // GameRenderer.java:390, read only for the world fov; the counterpart of Camera.calculateFov) and the culling
    // projection's (getProjectionMatrixForCulling, :827; the counterpart of Camera.createProjectionMatrixForCulling).
    @ModifyExpressionValue(method = {"getFov", "getProjectionMatrixForCulling"}, at = @At(value = "INVOKE", target = "Ljava/lang/Integer;intValue()I", remap = false))
    private int hookGetFov(int original) {
        int result;

        if (ModuleZoom.INSTANCE.getRunning()) {
            return ModuleZoom.INSTANCE.getFov(true, 0);
        } else {
            result = ModuleZoom.INSTANCE.getFov(false, original);
        }

        if (ModuleNoFov.INSTANCE.getRunning() && result == original) {
            return ModuleNoFov.INSTANCE.getFov(result);
        }

        return result;
    }

    // 1.21.11 counterpart of MixinCamera's 26.1 Camera.getFov() return hook. On 26.1.2 the only caller of
    // Camera.getFov() is GameRenderer.projectHorizonToScreen (26.1.2 GameRenderer.java:875); the rendered projection
    // reads the field (26.1.2 Camera.java:107, :112). This hooks the same single site on 1.21.11 (GameRenderer.java:886),
    // so the DroneControl zoom factor and the FragEffects FOV punch reach exactly what they reach on 26.1.
    @ModifyExpressionValue(method = "projectHorizonToScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;getFov(Lnet/minecraft/client/Camera;FZ)F"))
    private float injectShit(float original) {
        var screen = ModuleDroneControl.INSTANCE.getScreen();

        if (screen != null) {
            return Math.min(120f, original / screen.getZoomFactor());
        }

        return ModuleFragEffects.applyFovPunch(original);
    }

    // ModuleAspect for the world projection. getProjectionMatrix (:475-479) builds the rendered level projection
    // (renderLevel, :758), the cull frustum's (getProjectionMatrixForCulling, :828) and projectPointToScreen's (:868):
    // on 26.1 that is MixinProjection (render) plus MixinCamera.hookBasicProjectionMatrix (culling), one division each.
    // The hand and panorama projections are compat/MixinCachedPerspectiveProjectionMatrixBuffer.
    @ModifyArg(method = "getProjectionMatrix", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;", remap = false), index = 1)
    private float hookBasicProjectionMatrix(float aspectRatio) {
        if (ModuleAspect.INSTANCE.getRunning()) {
            return aspectRatio / ModuleAspect.getRatioMultiplier();
        }

        return aspectRatio;
    }
    *///?}

}
