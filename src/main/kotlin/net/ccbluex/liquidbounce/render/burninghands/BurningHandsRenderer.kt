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

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleBurningHands
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.utils.client.gpuDevice
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.render.clearColor
import net.ccbluex.liquidbounce.utils.render.clearColorAndDepth
import net.ccbluex.liquidbounce.utils.render.mapBuffer
import net.ccbluex.liquidbounce.utils.render.writeStd140

/**
 * FBO orchestration for [ModuleBurningHands] — a port of the exploit client's
 * `BurningHandsRenderer` + `BurningHandsPipeline` (fire glow/trail around the
 * first-person hands and held items).
 *
 * Capture-by-redirect: VANILLA itself rasterizes the hands into the mask FBO, so the
 * capture state (HUD 3D projection, model-view, pose, light) is bit-correct by
 * construction. Per frame, driven by the mixin hooks in
 * `net.ccbluex.liquidbounce.injection.mixins.minecraft.render.MixinGameRendererBurningHands`:
 *
 * 1. Immediately BEFORE vanilla's `FeatureRenderDispatcher.renderAllFeatures()` invoke in
 *    `renderLevel` (the hand flush), [beginMaskCapture] clears the window-sized HAND_MASK
 *    target (color + depth) and points [RenderSystem.outputColorTextureOverride] /
 *    [RenderSystem.outputDepthTextureOverride] at it — `RenderType` honors the overrides,
 *    so vanilla's own flush rasterizes the hands into HAND_MASK instead of the screen.
 *    (The storage at that point can also contain screen-effect submits — nausea/portal/fire
 *    overlays; those land in the mask too and are blitted back below, which is visually
 *    identical to vanilla.) [endMaskCapture] restores the overrides right after the invoke.
 * 2. [runPasses] executes the shader chain, all fullscreen triangle-pairs (`draw(0, 6)`):
 *    blit (HAND_MASK -> main framebuffer, alpha-blended 1:1 — puts the hands back on
 *    screen) -> glow (HAND_MASK -> GLOW_BUFFER, radial fire halo) ->
 *    trail (GLOW_BUFFER + previous trail -> next trail, ping-pong TRAIL_A/TRAIL_B with decay) ->
 *    composite (glow + trail additively onto the main framebuffer).
 *
 * Unlike the source, no dummy vertex buffer is bound: the burn vertex shaders generate their
 * positions from `gl_VertexID`, so the pipelines use [com.mojang.blaze3d.vertex.DefaultVertexFormat.EMPTY]
 * (same idiom as the hawen ESP passes).
 */
object BurningHandsRenderer {

    /**
     * Hand silhouette + colors, captured with depth so held items occlude correctly.
     * Managed manually (like the trail targets): cleared exactly ONCE per frame in
     * [beginMaskCapture], right before vanilla's redirected hand flush — never between
     * the capture and [runPasses].
     */
    private var maskTarget: TextureTarget? = null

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

    /** One-shot checkpoint messages (re-armed on [reset]) so a silent death is visible once. */
    private val checkpointsLogged = HashSet<String>()

    private fun logCheckpoint(key: String, message: String) {
        if (checkpointsLogged.add(key)) {
            logger.info("[BurningHands] $message")
        }
    }

    /** Trail decay is hardcoded in the source (not exposed as a setting). */
    private const val TRAIL_DECAY = 0.94f

    @JvmStatic
    fun canCapture(): Boolean =
        ModuleBurningHands.running &&
            mc.player != null &&
            mc.level != null &&
            mc.mainRenderTarget.colorTextureView != null &&
            RenderSystem.isOnRenderThread()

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
            val mask = ensureMaskTarget()
            ensureSizedTargets()
            // The ONLY clear of the frame: vanilla's redirected flush draws into the mask
            // right after this, and nothing touches the mask again until runPasses().
            mask.clearColorAndDepth()
            RenderSystem.outputColorTextureOverride = mask.colorTextureView
            RenderSystem.outputDepthTextureOverride = mask.depthTextureView
            val ok = RenderSystem.outputColorTextureOverride != null && RenderSystem.outputDepthTextureOverride != null
            if (ok) {
                logCheckpoint("capture", "mask capture started (override set, ${mask.width}x${mask.height})")
            } else {
                logCheckpoint("capture-fail", "mask capture FAILED: texture views are null")
            }
            ok
        } catch (t: Throwable) {
            logCheckpoint("capture-throw", "mask capture threw: $t")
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
     * Runs the blit -> glow -> trail -> composite chain onto the main framebuffer.
     * Call after vanilla's hand flush was redirected into HAND_MASK and the overrides
     * were restored.
     */
    @JvmStatic
    fun runPasses() {
        val mask = maskTarget ?: return logCheckpoint("no-mask", "runPasses: early return (no mask target)")
        val glow = glowTarget ?: return logCheckpoint("no-glow", "runPasses: early return (no glow target)")
        val trails = trailTargets ?: return logCheckpoint("no-trails", "runPasses: early return (no trail targets)")
        val maskView = mask.colorTextureView ?: return logCheckpoint("no-maskview", "runPasses: early return (mask colorTextureView null)")
        val glowView = glow.colorTextureView ?: return logCheckpoint("no-glowview", "runPasses: early return (glow colorTextureView null)")
        mc.mainRenderTarget.colorTextureView ?: return logCheckpoint("no-mainview", "runPasses: early return (main colorTextureView null)")
        logCheckpoint("blit", "runPasses: views ok, blitting ${mask.width}x${mask.height}")
        scheduleMaskReadback(mask)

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

            // 1. Blit: put the captured hands back onto the main framebuffer (they were
            // redirected into the mask during vanilla's flush). Alpha-blended 1:1 copy.
            mc.mainRenderTarget.createRenderPass({ "BurningHands Blit" }, useDepthAttachment = false)
                .use { pass ->
                    pass.setPipeline(ClientRenderPipelines.BurnBlit)
                    pass.bindTexture("MaskSampler", maskView, linearSampler)
                    pass.draw(0, 6)
                }

            // 2. Glow: hand mask -> glow buffer.
            glow.createRenderPass({ "BurningHands Glow" }).use { pass ->
                pass.setPipeline(ClientRenderPipelines.BurnGlow)
                pass.bindTexture("HandSampler", maskView, linearSampler)
                pass.bindTexture("MaskSampler", maskView, linearSampler)
                pass.setUniform(ClientUniformDefine.BURN_DATA.uboName, burnUbo)
                pass.draw(0, 6)
            }

            // 3. Trail: previous trail + glow -> next trail (ping-pong).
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

            // 4. Composite: glow + trail additively onto the main framebuffer (color-only pass).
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
        checkpointsLogged.clear()
        endMaskCapture()
    }

    /** Releases all GPU targets (module disable). */
    @JvmStatic
    fun release() {
        reset()
        maskTarget?.destroyBuffers()
        maskTarget = null
        glowTarget?.destroyBuffers()
        glowTarget = null
        trailTargets?.forEach { it.destroyBuffers() }
        trailTargets = null
    }

    /** Keeps the hand mask at window size (resize recreates the target). */
    private fun ensureMaskTarget(): TextureTarget {
        val width = mc.window.width.coerceAtLeast(1)
        val height = mc.window.height.coerceAtLeast(1)
        val current = maskTarget
        if (current == null || current.width != width || current.height != height) {
            current?.destroyBuffers()
            maskTarget = TextureTarget("LiquidBounce BurningHands HandMask", width, height, true)
        }
        return maskTarget!!
    }

    /**
     * TEMPORARY diagnostic: one-shot GPU readback of the mask color texture right after
     * vanilla's redirected flush. Logs the texture format, dimensions, alpha coverage and
     * max RGB — proves whether the hands actually landed in the mask (coverage > 0),
     * whether they landed without alpha (maxAlpha == 0 but maxRGB > 0), or whether the
     * mask is genuinely empty (all zeros).
     */
    private fun scheduleMaskReadback(mask: TextureTarget) {
        if (checkpointsLogged.contains("readback")) {
            return
        }
        val texture = mask.colorTexture ?: return
        checkpointsLogged.add("readback")

        val width = mask.width
        val height = mask.height
        val format = texture.format
        val buffer = try {
            gpuDevice.createBuffer(
                { "LiquidBounce BurningHands Readback" },
                GpuBuffer.USAGE_MAP_READ or GpuBuffer.USAGE_COPY_DST,
                width.toLong() * height.toLong() * 4L,
            )
        } catch (t: Throwable) {
            logCheckpoint("readback-fail", "mask readback buffer creation failed: $t")
            return
        }

        try {
            gpuDevice.createCommandEncoder().copyTextureToBuffer(texture, buffer, 0L, {
                try {
                    buffer.mapBuffer(true, false).use { view ->
                        val data = view.data()
                        var covered = 0
                        var total = 0
                        var maxAlpha = 0
                        var maxRgb = 0
                        val stride = 16
                        var y = 0
                        while (y < height) {
                            var x = 0
                            while (x < width) {
                                val idx = (y * width + x) * 4
                                if (idx + 3 < data.limit()) {
                                    val r = data.get(idx).toInt() and 0xFF
                                    val g = data.get(idx + 1).toInt() and 0xFF
                                    val b = data.get(idx + 2).toInt() and 0xFF
                                    val a = data.get(idx + 3).toInt() and 0xFF
                                    if (a > maxAlpha) maxAlpha = a
                                    val rgbMax = maxOf(r, g, b)
                                    if (rgbMax > maxRgb) maxRgb = rgbMax
                                    if (a > 3) covered++
                                    total++
                                }
                                x += stride
                            }
                            y += stride
                        }
                        val pct = if (total > 0) 100.0 * covered / total else 0.0
                        logger.info(
                            "[BurningHands] mask readback: format=$format ${width}x$height, " +
                                "sampled=$total, alpha>3 px=$covered (${"%.1f".format(pct)}%), " +
                                "maxAlpha=$maxAlpha, maxRGB=$maxRgb"
                        )
                    }
                } catch (t: Throwable) {
                    logger.info("[BurningHands] mask readback mapping failed: $t")
                } finally {
                    buffer.close()
                }
            }, 0)
        } catch (t: Throwable) {
            buffer.close()
            logCheckpoint("readback-enqueue-fail", "mask readback enqueue failed: $t")
        }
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
