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
package net.ccbluex.liquidbounce.render.burninghands

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleBurningHands
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.render.clearColor
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.client.renderer.state.GameRenderState

/**
 * FBO orchestration for [ModuleBurningHands] — a port of the exploit client's
 * `BurningHandsRenderer` + `BurningHandsPipeline` (fire glow/trail around the
 * first-person hands and held items).
 *
 * Per frame, driven by the mixin hooks in
 * `net.ccbluex.liquidbounce.injection.mixins.minecraft.render.MixinGameRendererBurningHands`:
 *
 * 1. Right after the vanilla `ItemInHandRenderer.renderHandsWithItems` invoke, the mixin calls
 *    it a SECOND time with the SAME [com.mojang.blaze3d.vertex.PoseStack] object (guarded by
 *    push/popPose, since `renderHandsWithItems` mutates the pose) and the SAME light vanilla
 *    passes — but submitting into [submitStorage], a private node storage. Vanilla then draws
 *    the on-screen hands from its own storage exactly as usual.
 * 2. After vanilla's hand flush in `renderLevel`, [flushCapturedGeometry] clears the
 *    window-sized HAND_MASK target (color + depth), points
 *    [RenderSystem.outputColorTextureOverride] / [RenderSystem.outputDepthTextureOverride] at it
 *    and flushes [submitStorage] through a private [FeatureRenderDispatcher] — `RenderType`
 *    honors the overrides, so the identical hand copy is rasterized into HAND_MASK with the
 *    same matrices vanilla just used for the on-screen copy.
 * 3. [runPasses] executes the shader chain, all fullscreen triangle-pairs (`draw(0, 6)`):
 *    glow (HAND_MASK -> GLOW_BUFFER, radial fire halo) ->
 *    trail (GLOW_BUFFER + previous trail -> next trail, ping-pong TRAIL_A/TRAIL_B with decay) ->
 *    composite (glow + trail additively onto the main framebuffer).
 *
 * Unlike the source, no dummy vertex buffer is bound: the burn vertex shaders generate their
 * positions from `gl_VertexID`, so the pipelines use [com.mojang.blaze3d.vertex.DefaultVertexFormat.EMPTY]
 * (same idiom as the hawen ESP passes).
 */
object BurningHandsRenderer {

    /**
     * Private submit-node storage that receives the second, identical hand submission.
     * Flushed once per frame into HAND_MASK by [flushCapturedGeometry]; cleared defensively
     * whenever the capture cannot run so stale nodes never accumulate.
     */
    private val submitStorage = SubmitNodeStorage()

    /**
     * Private dispatcher wrapping [submitStorage], reusing the shared buffer sources.
     * Constructed like `GameRenderer`'s own dispatcher (same constructor arguments).
     * NEVER closed — it shares the game's buffer sources, so [AutoCloseable.close] would
     * tear down vanilla state; it simply lives as long as the game.
     */
    private var featureDispatcher: FeatureRenderDispatcher? = null

    /** Hand silhouette + colors, captured with depth so held items occlude correctly. */
    private val handMask = LazyRenderTargetHolder("LiquidBounce BurningHands HandMask", useDepth = true)

    /** Trail accumulation targets. NOT auto-cleared — the trail must persist across frames. */
    private var trailTargets: Array<TextureTarget>? = null

    /** Glow buffer; fully overwritten every frame by the REPLACE-blended glow pass. */
    private var glowTarget: TextureTarget? = null

    /** Persistent single-frame UBO (64 bytes std140), written once per frame in [runPasses]. */
    private val burnUbo by lazy { ClientUniformDefine.BURN_DATA.createSingleBuffer() }

    private val linearSampler by lazy {
        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
    }

    private var trailValid = false
    private var writeTrailA = true
    private var failureLogged = false

    /** Trail decay is hardcoded in the source (not exposed as a setting). */
    private const val TRAIL_DECAY = 0.94f

    @JvmStatic
    fun canCapture(): Boolean =
        ModuleBurningHands.running &&
            mc.player != null &&
            mc.level != null &&
            mc.mainRenderTarget.colorTextureView != null &&
            RenderSystem.isOnRenderThread()

    /** The private storage the mixin submits the second hand copy into. */
    @JvmStatic
    fun submitStorage(): SubmitNodeStorage = submitStorage

    private fun dispatcher(gameRenderState: GameRenderState): FeatureRenderDispatcher =
        featureDispatcher ?: FeatureRenderDispatcher(
            submitStorage,
            mc.modelManager,
            mc.gameRenderer.renderBuffers.bufferSource(),
            mc.atlasManager,
            mc.gameRenderer.renderBuffers.outlineBufferSource(),
            mc.gameRenderer.renderBuffers.crumblingBufferSource(),
            mc.font,
            gameRenderState,
        ).also { featureDispatcher = it }

    /**
     * Flushes the captured hand nodes into HAND_MASK (output overrides).
     * Called by the mixin immediately BEFORE vanilla's own
     * `FeatureRenderDispatcher.renderAllFeatures()` invoke in `renderLevel`, so the
     * RenderSystem model-view stack and the HUD 3D projection are bit-identical to what
     * vanilla's hand rasterization is about to use. [runPasses] is invoked separately,
     * after vanilla's flush.
     */
    @JvmStatic
    fun captureMask(gameRenderState: GameRenderState) {
        if (!canCapture()) {
            submitStorage.clear()
            return
        }
        if (!beginMaskCapture()) {
            submitStorage.clear()
            return
        }
        try {
            dispatcher(gameRenderState).renderAllFeatures()
            mc.gameRenderer.renderBuffers.bufferSource().endBatch()
        } finally {
            endMaskCapture()
        }
    }

    /** Drops captured nodes without rendering (capture aborted this frame). */
    @JvmStatic
    fun clearCapturedGeometry() {
        submitStorage.clear()
    }

    /**
     * Prepares all targets and redirects the render output into HAND_MASK.
     * Must be paired with [endMaskCapture].
     */
    @JvmStatic
    fun beginMaskCapture(): Boolean {
        if (!canCapture()) {
            return false
        }
        return try {
            // initAndGet() resizes on window changes and clears color+depth every frame.
            val mask = handMask.initAndGet()
            ensureSizedTargets()
            RenderSystem.outputColorTextureOverride = mask.colorTextureView
            RenderSystem.outputDepthTextureOverride = mask.depthTextureView
            RenderSystem.outputColorTextureOverride != null && RenderSystem.outputDepthTextureOverride != null
        } catch (@Suppress("SwallowedException") t: Throwable) {
            endMaskCapture()
            false
        }
    }

    @JvmStatic
    fun endMaskCapture() {
        RenderSystem.outputColorTextureOverride = null
        RenderSystem.outputDepthTextureOverride = null
    }

    /**
     * Runs the glow -> trail -> composite chain onto the main framebuffer.
     * Call after the mask capture finished and the hands were re-drawn on screen.
     */
    @JvmStatic
    fun runPasses() {
        val mask = handMask.raw ?: return
        val glow = glowTarget ?: return
        val trails = trailTargets ?: return
        val maskView = mask.colorTextureView ?: return
        val glowView = glow.colorTextureView ?: return
        val mainView = mc.mainRenderTarget.colorTextureView ?: return

        try {
            if (!trailValid) {
                for (target in trails) {
                    target.colorTexture?.clearColor(0)
                }
                trailValid = true
                writeTrailA = true
            }

            val module = ModuleBurningHands
            val width = mask.width
            val height = mask.height
            val fire = module.fireColor
            val time = (System.currentTimeMillis() % 100000L).toFloat() / 1000.0f

            burnUbo.writeStd140 {
                // Screen
                putFloat(width.toFloat())
                putFloat(height.toFloat())
                putFloat(time)
                putFloat(if (module.fillHands) 1.0f else 0.0f)
                // GlowParams
                putFloat(module.radius)
                putFloat(module.strength)
                putFloat(module.speed)
                putFloat(module.colorMix)
                // TrailParams (flowSpeed mirrors the fire speed, as in the source)
                putFloat(TRAIL_DECAY)
                putFloat(module.flameHeight)
                putFloat(module.speed)
                putFloat(module.trailStrength)
                // FireParams
                putFloat(fire.r / 255.0f)
                putFloat(fire.g / 255.0f)
                putFloat(fire.b / 255.0f)
                putFloat(module.strength)
            }

            // 1. Glow: hand mask -> glow buffer.
            glow.createRenderPass({ "BurningHands Glow" }).use { pass ->
                pass.setPipeline(ClientRenderPipelines.BurnGlow)
                pass.bindTexture("HandSampler", maskView, linearSampler)
                pass.bindTexture("MaskSampler", maskView, linearSampler)
                pass.setUniform(ClientUniformDefine.BURN_DATA.uboName, burnUbo)
                pass.draw(0, 6)
            }

            // 2. Trail: previous trail + glow -> next trail (ping-pong).
            val previousTrail = trails[if (writeTrailA) 1 else 0]
            val nextTrail = trails[if (writeTrailA) 0 else 1]
            val previousTrailView = previousTrail.colorTextureView ?: return
            val nextTrailView = nextTrail.colorTextureView ?: return

            nextTrail.createRenderPass({ "BurningHands Trail" }).use { pass ->
                pass.setPipeline(ClientRenderPipelines.BurnTrail)
                pass.bindTexture("TrailSampler", previousTrailView, linearSampler)
                pass.bindTexture("GlowSampler", glowView, linearSampler)
                pass.bindTexture("HandSampler", maskView, linearSampler)
                pass.bindTexture("MaskSampler", maskView, linearSampler)
                pass.setUniform(ClientUniformDefine.BURN_DATA.uboName, burnUbo)
                pass.draw(0, 6)
            }

            // 3. Composite: glow + trail additively onto the main framebuffer (color-only pass).
            mc.mainRenderTarget.createRenderPass({ "BurningHands Composite" }, useDepthAttachment = false)
                .use { pass ->
                    pass.setPipeline(ClientRenderPipelines.BurnComposite)
                    pass.bindTexture("MaskSampler", maskView, linearSampler)
                    pass.bindTexture("GlowSampler", glowView, linearSampler)
                    pass.bindTexture("TrailSampler", nextTrailView, linearSampler)
                    pass.setUniform(ClientUniformDefine.BURN_DATA.uboName, burnUbo)
                    pass.draw(0, 6)
                }

            writeTrailA = !writeTrailA
        } catch (t: Throwable) {
            trailValid = false
            if (!failureLogged) {
                failureLogged = true
                logger.error("BurningHands pass failed — the fire effect is disabled until the next reset", t)
            }
        } finally {
            endMaskCapture()
        }
    }

    /** Resets all temporal state (module toggle, capture abort). GPU targets are kept. */
    @JvmStatic
    fun reset() {
        trailValid = false
        writeTrailA = true
        failureLogged = false
        endMaskCapture()
    }

    /** Releases all GPU targets (module disable). */
    @JvmStatic
    fun release() {
        reset()
        submitStorage.clear()
        handMask.close()
        glowTarget?.destroyBuffers()
        glowTarget = null
        trailTargets?.forEach { it.destroyBuffers() }
        trailTargets = null
    }

    /**
     * Keeps the glow buffer and the trail ping-pong pair at window size.
     * A resize invalidates the trail history, exactly like the source.
     */
    private fun ensureSizedTargets() {
        val width = mc.window.width.coerceAtLeast(1)
        val height = mc.window.height.coerceAtLeast(1)

        val glow = glowTarget
        if (glow == null || glow.width != width || glow.height != height) {
            glow?.destroyBuffers()
            glowTarget = TextureTarget("LiquidBounce BurningHands Glow", width, height, false)
        }

        val trails = trailTargets
        if (trails == null || trails[0].width != width || trails[0].height != height) {
            trails?.forEach { it.destroyBuffers() }
            trailTargets = arrayOf(
                TextureTarget("LiquidBounce BurningHands Trail A", width, height, false),
                TextureTarget("LiquidBounce BurningHands Trail B", width, height, false),
            )
            trailValid = false
            writeTrailA = true
        }
    }
}
