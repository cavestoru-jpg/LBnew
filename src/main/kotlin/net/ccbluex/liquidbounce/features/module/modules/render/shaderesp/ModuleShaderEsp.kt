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
package net.ccbluex.liquidbounce.features.module.modules.render.shaderesp

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import com.mojang.blaze3d.textures.GpuTextureView
import net.ccbluex.liquidbounce.additions.awaitAndRotate
import net.ccbluex.liquidbounce.config.types.group.Mode
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.hawenesp.KawaseBlurPyramid
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.createRenderPass
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawHorizontalLine
import net.ccbluex.liquidbounce.render.drawQuad
import net.ccbluex.liquidbounce.render.drawVerticalLine
import net.ccbluex.liquidbounce.render.engine.LazyRenderTargetHolder
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.render.withPush
import net.ccbluex.liquidbounce.utils.entity.RenderedEntities
import net.ccbluex.liquidbounce.utils.entity.getActualHealth
import net.ccbluex.liquidbounce.utils.entity.interpolateBodyYaw
import net.ccbluex.liquidbounce.utils.entity.interpolateCurrentPosition
import net.ccbluex.liquidbounce.utils.entity.interpolateCurrentRotation
import net.ccbluex.liquidbounce.utils.render.WireframePlayer
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.ccbluex.liquidbounce.utils.render.putVec4
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.util.Mth

/**
 * ShaderEsp module
 *
 * Player/entity highlight ported from the hawen client. Offers a 3D box, a projected
 * 2D box with stats, and a shader-based model glow/outline/chams mode.
 *
 * Ported from hawen (`dev.sk3d.client...Esp` / `ShaderEsp`).
 */
object ModuleShaderEsp : ClientModule("ShaderEsp", ModuleCategories.RENDER) {

    val color by color("Color", Color4b(0, 160, 255, 255))
    val friendColor by color("FriendColor", Color4b(0, 255, 0, 255))
    private val hurtFlash by boolean("HurtFlash", true)

    private val modes = modes(this, "Mode") {
        arrayOf(
            EspMode.Box3D(it),
            EspMode.Box2D(it),
            EspMode.Shader(it),
        )
    }

    init {
        RenderedEntities.subscribe(this)
    }

    override fun onDisabled() {
        RenderedEntities.unsubscribe(this)
        super.onDisabled()
    }

    /**
     * Friend-aware, hurt-flash aware color for an entity.
     */
    fun colorFor(entity: LivingEntity): Color4b {
        if (hurtFlash && entity.hurtTime > 0) {
            return Color4b.RED
        }
        if (entity is Player && FriendManager.isFriend(entity)) {
            return friendColor
        }
        return color
    }

    sealed class EspMode(name: String) : Mode(name) {

        class Box3D(override val parent: ModeValueGroup<*>) : EspMode("3D-Box") {

            private val fillAlpha by int("FillAlpha", 50, 0..150)
            private val outline by boolean("Outline", true)
            private val outlineAlpha by int("OutlineAlpha", 180, 0..255)

            @Suppress("unused")
            private val renderHandler = handler<WorldRenderEvent> { event ->
                renderEnvironmentForWorld(event.matrixStack) {
                    for (entity in RenderedEntities) {
                        val base = colorFor(entity)
                        val pos = entity.interpolateCurrentPosition(event.partialTicks)
                        val dim = entity.getDimensions(entity.pose)
                        val halfW = dim.width.toDouble() / 2.0
                        val box = AABB(
                            -halfW, 0.0, -halfW,
                            halfW, dim.height.toDouble(), halfW,
                        )

                        withPositionRelativeToCamera(pos) {
                            drawBox(
                                box,
                                base.with(a = fillAlpha),
                                if (outline) base.with(a = outlineAlpha) else null,
                            )
                        }
                    }
                }
            }
        }

        class Box2D(override val parent: ModeValueGroup<*>) : EspMode("2D-Box") {

            private val fill by boolean("Fill", true)
            private val fillAlpha by int("FillAlpha", 40, 0..150)
            private val healthBar by boolean("HealthBar", true)

            @Suppress("unused")
            private val renderHandler = handler<OverlayRenderEvent> { event ->
                for (entity in RenderedEntities) {
                    val box = entity.boundingBox
                    val rect = WorldToScreen.calculateScreenRect(box) ?: continue
                    val base = colorFor(entity)
                    val black = Color4b.BLACK

                    val guiScale = mc.options.guiScale().get().coerceAtLeast(1)
                    val px = 1f / guiScale

                    with(event.context) {
                        pose().withPush {
                            translate(rect.x1, rect.y1)
                            val w = rect.w
                            val h = rect.h

                            if (fill) {
                                drawQuad(0f, 0f, w, h, fillColor = base.with(a = fillAlpha))
                            }

                            // Outline with a 1px black border underneath for readability
                            fun border(x1: Float, y1: Float, x2: Float, y2: Float) {
                                drawHorizontalLine(x1 - px, x2 + px, y1 - px, px, black)
                                drawHorizontalLine(x1 - px, x2 + px, y2, px, black)
                                drawVerticalLine(x1 - px, y1 - px, y2 + px, px, black)
                                drawVerticalLine(x2, y1 - px, y2 + px, px, black)
                            }
                            border(0f, 0f, w, h)
                            drawHorizontalLine(0f, w, 0f, px, base)
                            drawHorizontalLine(0f, w, h - px, px, base)
                            drawVerticalLine(0f, 0f, h, px, base)
                            drawVerticalLine(w - px, 0f, h, px, base)

                            // Vertical health bar on the left side
                            if (healthBar) {
                                val maxHp = entity.maxHealth.coerceAtLeast(1f)
                                val frac = (entity.getActualHealth() / maxHp).coerceIn(0f, 1f)
                                val barX = -3f * px
                                val barW = 2f * px
                                drawQuad(barX - px, -px, barX + barW + px, h + px, fillColor = black)
                                val filledTop = h * (1f - frac)
                                val hpColor = Color4b(
                                    ((1f - frac) * 255).toInt(),
                                    (frac * 255).toInt(),
                                    0,
                                    255,
                                )
                                drawQuad(barX, filledTop, barX + barW, h, fillColor = hpColor)
                            }
                        }
                    }
                }
            }
        }

        /**
         * Model-silhouette bloom glow. Renders a posed, filled [WireframePlayer] silhouette
         * per target into an offscreen render target, then applies a Kawase blur pyramid and
         * composites the bloom additively onto the scene. No vanilla outline involved.
         */
        class Shader(override val parent: ModeValueGroup<*>) : EspMode("Shader") {

            private val glowMode by enumChoice("GlowMode", GlowMode.INNER)
            private val bodyRotation by enumChoice("BodyRotation", BodyRotMode.SMOOTH)
            private val iterations by int("Iterations", 4, 1..8)
            private val offset by float("BlurStrength", 2.0f, 0.5f..4f)
            private val intensity by float("Intensity", 1.8f, 0.1f..3f)
            private val outline by boolean("Outline", true)
            private val outlineColor by color("OutlineColor", Color4b(0, 200, 255, 255))
            private val outlineSize by float("OutlineSize", 0.12f, 0.02f..0.3f)
            private val lineGlow by float("LineGlow", 0.4f, 0f..2f)
            private val chams by boolean("Chams", false)
            private val chamsAlpha by float("ChamsAlpha", 0.5f, 0f..1f)

            private val silhouetteHolder = LazyRenderTargetHolder("ShaderEsp Silhouette FB", useDepth = false)
            private val pyramid = KawaseBlurPyramid("ShaderEsp Kawase")
            private val kawaseUbo = ClientUniformDefine.HAWEN_KAWASE.createRingBuffer()
            private val compositeUbo = ClientUniformDefine.SHADER_ESP_COMPOSITE.createSingleBuffer()
            private val wireframe = WireframePlayer()

            private val sampler get() = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)

            override fun disable() {
                silhouetteHolder.close()
                pyramid.close()
                super.disable()
            }

            @Suppress("unused")
            private val renderHandler = handler<WorldRenderEvent> { event ->
                val targets = RenderedEntities.filterIsInstance<Player>()
                if (targets.isEmpty()) return@handler

                val silhouetteFb = silhouetteHolder.initAndGet()

                val partial = event.partialTicks
                renderEnvironmentForWorld(event.matrixStack, silhouetteFb) {
                    for (player in targets) {
                        val rot = player.interpolateCurrentRotation(partial)
                        wireframe.pos = player.interpolateCurrentPosition(partial)
                        if (bodyRotation == BodyRotMode.REALISTIC) {
                            // Match the vanilla model: torso follows the body yaw (has a ~45° deadzone
                            // snap), head turns toward the look direction.
                            val bodyYaw = player.interpolateBodyYaw(partial)
                            wireframe.yRot = bodyYaw
                            wireframe.headYaw = Mth.wrapDegrees(rot.yaw - bodyYaw)
                        } else {
                            // Smooth: the whole silhouette follows the look direction continuously
                            // (no deadzone snap).
                            wireframe.yRot = rot.yaw
                            wireframe.headYaw = 0f
                        }
                        wireframe.xRot = rot.pitch
                        wireframe.pose = player.pose
                        wireframe.swimAmount = player.getSwimAmount(partial)
                        wireframe.limbSwing = player.walkAnimation.position(partial)
                        wireframe.limbSwingAmount = player.walkAnimation.speed(partial)
                        with(wireframe) {
                            renderModel(colorFor(player), Color4b.TRANSPARENT)
                        }
                    }
                }

                val blurredView = runKawasePyramid(silhouetteFb) ?: return@handler
                compositeToMain(blurredView, silhouetteFb.colorTextureView!!)
            }

            private fun runKawasePyramid(src: RenderTarget): GpuTextureView? {
                val levels = pyramid.configure(src.width, src.height, iterations)
                if (levels < 1) return null

                kawasePass(pyramid.level(0), src.colorTextureView!!, isDown = true)
                for (i in 0 until levels - 1) {
                    kawasePass(pyramid.level(i + 1), pyramid.level(i).colorTextureView!!, isDown = true)
                }
                for (i in (levels - 1) downTo 1) {
                    kawasePass(pyramid.level(i - 1), pyramid.level(i).colorTextureView!!, isDown = false)
                }
                return pyramid.level(0).colorTextureView
            }

            private fun kawasePass(dst: RenderTarget, srcView: GpuTextureView, isDown: Boolean) {
                val pipeline =
                    if (isDown) ClientRenderPipelines.HawenKawaseDown else ClientRenderPipelines.HawenKawaseUp
                kawaseUbo.awaitAndRotate()
                val slice = kawaseUbo.currentBuffer().slice()
                slice.writeStd140 {
                    putVec4(1f / dst.width.toFloat(), 1f / dst.height.toFloat(), offset, 0f)
                }
                dst.createRenderPass({ "ShaderEsp Kawase pass" }).use { pass ->
                    pass.setPipeline(pipeline)
                    pass.bindTexture("texture0", srcView, sampler)
                    pass.setUniform(ClientUniformDefine.HAWEN_KAWASE.uboName, slice)
                    pass.draw(0, 3)
                }
            }

            private fun compositeToMain(blurredView: GpuTextureView, sharpView: GpuTextureView) {
                val oc = outlineColor
                val outlineOn = outline && oc.a > 0
                // Higher threshold → thinner crisp line. OutlineSize widens the line a touch.
                val edgeThreshold = (1f - outlineSize).coerceIn(0.6f, 0.98f)

                compositeUbo.writeStd140 {
                    putVec4(oc.r / 255f, oc.g / 255f, oc.b / 255f, oc.a / 255f)
                    putVec4(intensity, if (chams) chamsAlpha else 0f, glowMode.id.toFloat(), if (outlineOn) 1f else 0f)
                    putVec4(edgeThreshold, lineGlow, 0.5f, 0f)
                }

                mc.mainRenderTarget.createRenderPass({ "ShaderEsp composite" }).use { pass ->
                    pass.setPipeline(ClientRenderPipelines.ShaderEspComposite)
                    pass.bindTexture("texture0", blurredView, sampler)
                    pass.bindTexture("texture1", sharpView, sampler)
                    pass.setUniform(ClientUniformDefine.SHADER_ESP_COMPOSITE.uboName, compositeUbo)
                    pass.draw(0, 3)
                }
            }

            private enum class GlowMode(override val tag: String, val id: Int) : Tagged {
                OUTER("Outer", 0),
                INNER("Inner", 1),
                BOTH("Both", 2),
            }

            private enum class BodyRotMode(override val tag: String) : Tagged {
                SMOOTH("Smooth"),
                REALISTIC("Realistic"),
            }
        }
    }
}
