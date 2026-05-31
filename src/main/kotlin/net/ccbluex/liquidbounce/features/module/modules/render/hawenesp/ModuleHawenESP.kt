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
package net.ccbluex.liquidbounce.features.module.modules.render.hawenesp

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import com.mojang.blaze3d.textures.GpuTextureView
import net.ccbluex.liquidbounce.additions.awaitAndRotate
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.combat.shouldBeShown
import net.ccbluex.liquidbounce.utils.entity.cameraDistanceSq
import net.ccbluex.liquidbounce.utils.entity.interpolateCurrentPosition
import net.ccbluex.liquidbounce.utils.math.sq
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB

/**
 * Hawen-style ESP — fully isolated from Minecraft's vanilla glow / outline path.
 *
 * Each frame, while enabled:
 *  1. Filled colored boxes per visible enemy are drawn into our own framebuffer
 *     (`silhouetteHolder`). We never read from or write to MC's entity outline
 *     framebuffer and never schedule MC's outline post-chain.
 *  2. A Kawase dual-filter blur pyramid (N down + N up) turns each crisp box
 *     into a soft glowing bulb. Width = `Bloom.iterations` × `Bloom.offset`.
 *  3. The blurred result is composited onto the main framebuffer with an
 *     additive premultiplied blend so the halo brightens the scene without ever
 *     darkening it. A chams-style overlay is drawn where coverage is saturated.
 */
object ModuleHawenESP : ClientModule("HawenESP", ModuleCategories.RENDER) {

    private val color by color("Color", Color4b(170, 0, 70, 255))
    private val maxDistance by float("MaxDistance", 96f, 8f..256f)

    object Bloom : ToggleableValueGroup(this@ModuleHawenESP, "Bloom", true) {
        val iterations by int("Iterations", 5, 1..8)
        val offset by float("Offset", 2.0f, 0.5f..4f)
        val intensity by float("Intensity", 1.8f, 0.1f..3f)
        val useCustomTint by boolean("UseCustomTint", false)
        val tint by color("Tint", Color4b(170, 0, 70, 255))
    }

    object Chams : ToggleableValueGroup(this@ModuleHawenESP, "Chams", false) {
        val alpha by float("Alpha", 0.35f, 0f..1f)
        val threshold by float("Threshold", 0.5f, 0.1f..0.95f)
        val useCustomTint by boolean("UseCustomTint", false)
        val tint by color("Tint", Color4b(255, 255, 255, 200))
    }

    private val silhouetteHolder = LazyRenderTargetHolder("Hawen Silhouette FB", useDepth = false)
    private val pyramid = KawaseBlurPyramid("Hawen Kawase")

    private val kawaseUbo = ClientUniformDefine.HAWEN_KAWASE.createRingBuffer()
    private val compositeUbo = ClientUniformDefine.HAWEN_COMPOSITE.createSingleBuffer()

    private val sampler get() = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)

    override fun onDisabled() {
        silhouetteHolder.close()
        pyramid.close()
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val world = mc.level ?: return@handler

        val maxSq = maxDistance.toDouble().sq()
        val targets = world.entitiesForRendering().filter { entity ->
            entity is LivingEntity &&
                entity !== mc.cameraEntity &&
                entity.shouldBeShown() &&
                entity.position().cameraDistanceSq() <= maxSq
        }
        if (targets.isEmpty()) return@handler

        val silhouetteFb = silhouetteHolder.initAndGet()
        val tintArgb = color.argb

        renderEnvironmentForWorld(event.matrixStack, silhouetteFb) {
            for (entity in targets) {
                val pos = entity.interpolateCurrentPosition(event.partialTicks)
                val dim = entity.getDimensions(entity.pose)
                val halfW = dim.width.toDouble() / 2.0
                val box = AABB(-halfW, 0.0, -halfW, halfW, dim.height.toDouble(), halfW)
                withPositionRelativeToCamera(pos) {
                    drawBox(box, Color4b(tintArgb), null)
                }
            }
        }

        val blurredView = runKawasePyramid(silhouetteFb) ?: return@handler
        compositeToMain(blurredView)
    }

    private fun runKawasePyramid(src: RenderTarget): GpuTextureView? {
        val levels = pyramid.configure(src.width, src.height, Bloom.iterations)
        if (levels < 1) return null
        val offset = Bloom.offset

        // Down: src → L0, L0 → L1, ..., L(n-2) → L(n-1)
        kawasePass(pyramid.level(0), src.colorTextureView!!, isDown = true, offset)
        for (i in 0 until levels - 1) {
            kawasePass(
                pyramid.level(i + 1),
                pyramid.level(i).colorTextureView!!,
                isDown = true,
                offset,
            )
        }
        // Up: L(n-1) → L(n-2), ..., L1 → L0
        for (i in (levels - 1) downTo 1) {
            kawasePass(
                pyramid.level(i - 1),
                pyramid.level(i).colorTextureView!!,
                isDown = false,
                offset,
            )
        }
        return pyramid.level(0).colorTextureView
    }

    private fun kawasePass(dst: RenderTarget, srcView: GpuTextureView, isDown: Boolean, offset: Float) {
        val pipeline = if (isDown) ClientRenderPipelines.HawenKawaseDown else ClientRenderPipelines.HawenKawaseUp
        kawaseUbo.awaitAndRotate()
        val slice = kawaseUbo.currentBuffer().slice()
        slice.writeStd140 {
            putVec4(1f / dst.width.toFloat(), 1f / dst.height.toFloat(), offset, 0f)
        }
        dst.createRenderPass({ "Hawen Kawase pass" }).use { pass ->
            pass.setPipeline(pipeline)
            pass.bindTexture("texture0", srcView, sampler)
            pass.setUniform(ClientUniformDefine.HAWEN_KAWASE.uboName, slice)
            pass.draw(0, 3)
        }
    }

    private fun compositeToMain(blurredView: GpuTextureView) {
        val bloomTint = if (Bloom.enabled && Bloom.useCustomTint) Bloom.tint else null
        val chamsTint = if (Chams.enabled && Chams.useCustomTint) Chams.tint else null
        val bloomOn = Bloom.enabled
        val bloomIntensity = if (bloomOn) Bloom.intensity else 0f
        val chamsAlpha = if (Chams.enabled) Chams.alpha else 0f
        val chamsThreshold = Chams.threshold

        compositeUbo.writeStd140 {
            putVec4Tint(bloomTint)
            putVec4Tint(chamsTint)
            putVec4(bloomIntensity, chamsAlpha, chamsThreshold, if (bloomOn) 1f else 0f)
        }

        val mainRT = mc.mainRenderTarget
        mainRT.createRenderPass({ "Hawen composite" }).use { pass ->
            pass.setPipeline(ClientRenderPipelines.HawenComposite)
            pass.bindTexture("texture0", blurredView, sampler)
            pass.setUniform(ClientUniformDefine.HAWEN_COMPOSITE.uboName, compositeUbo)
            pass.draw(0, 3)
        }
    }
}

private fun com.mojang.blaze3d.buffers.Std140Builder.putVec4Tint(c: Color4b?) {
    if (c == null) {
        putVec4(0f, 0f, 0f, 0f)
    } else {
        putVec4(c.r / 255f, c.g / 255f, c.b / 255f, c.a / 255f)
    }
}
