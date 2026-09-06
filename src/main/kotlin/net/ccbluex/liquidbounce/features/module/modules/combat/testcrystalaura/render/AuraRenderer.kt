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
package net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.render

import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.ModuleTestCrystalAura
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.RenderSettings
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.calc.VictimState
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.FULL_BOX
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawCircleOutline
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.drawGradientSides
import net.ccbluex.liquidbounce.render.engine.font.FontRenderer
import net.ccbluex.liquidbounce.render.engine.font.system.SystemFont
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.engine.type.Vec3f
import net.ccbluex.liquidbounce.render.gui.systemdlc.SystemDraw
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Immutable snapshot of everything the renderers need, built once per PLAN tick by the module and read by the
 * render handlers between ticks. Every field may be null / zero: the module renders while it has no plan at all.
 *
 * - [target] / [targetState]: the victim of the decided action and its frozen [VictimState] (the placement's
 *   `placeState`, else the attack's `breakState`).
 * - [killZoneRadius]: `AuraTargetRenderer.killZoneRadius` for [targetState]; `0f` means "do not draw the ring".
 * - [bestDamage] / [selfDamage]: effective damage of the decided action against the victim and against us.
 * - [lethal]: `DamageResult.isLethalFor(targetState)` for that damage.
 * - [placePos] / [basePos] / [attackBox]: `TickPlan.placePos` / `basePos` / `attackBox`.
 */
class AuraVisuals(
    val target: LivingEntity?,
    val targetState: VictimState?,
    val killZoneRadius: Float,
    val bestDamage: Float,
    val selfDamage: Float,
    val lethal: Boolean,
    val placePos: BlockPos?,
    val basePos: BlockPos?,
    val attackBox: AABB?,
)

/**
 * World overlay of TestCrystalAura's current plan ("Detonation"): the block the next crystal will be placed on with
 * a fading beam over its column, the block an obsidian base will be placed at, the hitbox of the crystal that will
 * be attacked, the target's kill-zone ring ([AuraTargetRenderer]), the expanding shockwave of every attack we
 * actually sent, and the damage figures over the placement.
 *
 * Pure rendering, mirrors no vanilla logic. Block boxes follow the ModuleAirPlace idiom
 * (`ModuleAirPlace.kt:139-147`); the world-space attack box is anchored at its min corner so the vertex
 * coordinates stay float-precise far from the origin (`ModuleItemRadius.kt:676-684`). The damage text is projected
 * and drawn in an `OverlayRenderEvent` exactly like `ModuleTNTTimer` (`ModuleTNTTimer.kt:152-153, 221-229`).
 *
 * ### Animation
 * Nothing in here pops. [render] first pushes this frame's snapshot into the tweens of [AuraAnim] ([update]) and
 * then draws whatever they currently show, so every element survives the snapshot going `null`: the boxes glide
 * from the old block to the new one instead of teleporting, the beam grows and retracts, the damage figures roll
 * towards their new value, and everything fades rather than blinking. `RenderSettings.animationSpeed` is copied
 * into `AuraAnim.speed` once per frame and scales all of it.
 */
@Suppress("TooManyFunctions")
object AuraRenderer {

    /**
     * Live shockwaves as a ring buffer of at most [SHOCKWAVE_RING] entries: centre and wall-clock start. A slot is
     * cleared once its ripple finished; the oldest entry is overwritten when the buffer wraps.
     */
    private val shockwaveCenters = arrayOfNulls<Vec3>(SHOCKWAVE_RING)
    private val shockwaveStarts = LongArray(SHOCKWAVE_RING)
    private var shockwaveCursor = 0

    /** Wall clock of the most recent attack, shared with the shockwaves; drives the attack-box flash. */
    private var lastAttackAt = 0L

    /** The planned placement block and the obsidian base block, each gliding to wherever the plan moved it. */
    private val placeBox = GlidingBlock()
    private val baseBox = GlidingBlock()

    /** Beam height factor: grows past 1 and settles ([AuraEase.OUT_BACK]) when a placement is picked. */
    private val beam = AuraAnim(BEAM_MS, 0f, AuraEase.OUT_BACK)

    /** The two damage figures as rolling counters, so the numbers ease to their new value instead of jumping. */
    private val damageAnim = AuraAnim(TEXT_ROLL_MS, 0f, AuraEase.OUT_CUBIC)
    private val selfDamageAnim = AuraAnim(TEXT_ROLL_MS, 0f, AuraEase.OUT_CUBIC)

    /** Scale "pop" of the damage text: snapped to [TEXT_POP_PEAK] and springing back to 1 on every new position. */
    private val textPop = AuraAnim(TEXT_POP_MS, 1f, AuraEase.SPRING)

    /** Cold -> hot (or lethal) text colour, cross-faded like the ring's. */
    private val textColor = AuraAnimColor(TEXT_COLOR_MS, Color4b.WHITE, AuraEase.OUT_CUBIC)

    /** Resolved SF Pro renderer, cached because `FontFace.renderer` is a lazy that needs the glyph manager. */
    private var cachedRenderer: FontRenderer? = null

    /** Starts one ripple at [center]; called by the module when an attack packet really went out. */
    fun recordShockwave(center: Vec3) {
        val now = System.currentTimeMillis()
        shockwaveCenters[shockwaveCursor] = center
        shockwaveStarts[shockwaveCursor] = now
        shockwaveCursor = (shockwaveCursor + 1) % SHOCKWAVE_RING
        lastAttackAt = now
    }

    /** Drops every live shockwave and every animation; called from the module's own reset. */
    fun reset() {
        shockwaveCenters.fill(null)
        shockwaveCursor = 0
        lastAttackAt = 0L
        placeBox.reset()
        baseBox.reset()
        beam.snap(0f)
        damageAnim.snap(0f)
        selfDamageAnim.snap(0f)
        textPop.snap(1f)
        textColor.snap(Color4b.WHITE)
        AuraTargetRenderer.reset()
    }

    /** Draws the planned boxes, the beam, the target ring and the live shockwaves. */
    fun render(event: WorldRenderEvent, visuals: AuraVisuals?, settings: RenderSettings) {
        AuraAnim.speed = settings.animationSpeed
        val now = System.currentTimeMillis()
        update(visuals, settings, now)

        val shockwaves = settings.shockwave && hasLiveShockwave(now)
        if (!shockwaves && !hasPlanResidual() && !AuraTargetRenderer.hasResidual()) return

        renderEnvironmentForWorld(event.matrixStack) {
            drawPlan(visuals, settings, now)
            AuraTargetRenderer.draw(this, settings, event.partialTicks, now)
            if (shockwaves) {
                drawShockwaves(settings, now)
            }
        }
    }

    /**
     * Pushes this frame's snapshot into every tween; draws nothing. Called unconditionally from [render], so an
     * element that just lost its plan starts fading out instead of being dropped on the spot.
     */
    private fun update(visuals: AuraVisuals?, settings: RenderSettings, nowMs: Long) {
        if (placeBox.retarget(visuals?.placePos)) {
            // The chosen block moved: bump the text so the new figure announces itself.
            textPop.snap(TEXT_POP_PEAK)
            textPop.target = 1f
        }
        baseBox.retarget(visuals?.basePos)
        beam.target = if (visuals?.placePos != null && settings.beam) 1f else 0f

        if (visuals != null) {
            damageAnim.target = visuals.bestDamage
            selfDamageAnim.target = visuals.selfDamage
            textColor.target = targetColor(visuals, settings)
        }
        AuraTargetRenderer.update(visuals, settings, nowMs)
    }

    /** True while a box or the beam is still visible after the plan is gone. */
    private fun hasPlanResidual(): Boolean =
        placeBox.visible || baseBox.visible || beam.value > 0f

    /**
     * Damage figures over the planned placement: the effective damage to the target, coloured by profit, then the
     * self damage in a dimmer colour. Both numbers are the ROLLING values, the whole block is scaled by the pop and
     * faded with the placement marker, and the anchor follows the marker's glide. Skipped when the anchor is behind
     * the camera (`WorldToScreen.calculateScreenPos` returns null, `utils/render/WorldToScreen.kt:80-84`).
     *
     * Takes no plan: everything it draws lives in the tweens [render] already pushed, so the text keeps fading out
     * correctly for a frame that has no plan at all.
     */
    fun renderOverlay(event: OverlayRenderEvent, settings: RenderSettings) {
        if (!settings.damageText) return
        val alpha = placeBox.alpha.value
        if (alpha <= 0f) return
        val screen = WorldToScreen.calculateScreenPos(placeBox.center().add(0.0, TEXT_HEIGHT, 0.0)) ?: return
        drawDamageText(event.context, screen, alpha.coerceIn(0f, 1f))
    }

    private fun drawDamageText(ctx: GuiGraphicsExtractor, screen: Vec3f, alpha: Float) {
        val size = TEXT_SIZE * textPop.value.coerceAtLeast(TEXT_MIN_POP)
        val targetText = format(damageAnim.value)
        val selfText = SELF_SEPARATOR + format(selfDamageAnim.value)
        val left = screen.x - (textWidth(targetText, size) + textWidth(selfText, size)) / 2f
        val top = screen.y - textLineHeight(size) / 2f

        val pen = drawText(ctx, targetText, left, top, size, textColor.value.fade(alpha))
        drawText(ctx, selfText, pen, top, size, SELF_TEXT_COLOR.fade(alpha))
    }

    /** Placement / base / attack boxes and the placement beam, each behind its own toggle. */
    private fun WorldRenderEnvironment.drawPlan(visuals: AuraVisuals?, settings: RenderSettings, nowMs: Long) {
        if (settings.box) {
            val fill = settings.fillColor
            drawGlidingBlock(placeBox, fill, settings.outlineColor)
            drawGlidingBlock(baseBox, fill.alpha(fill.a / 2), settings.outlineColor)
            visuals?.attackBox?.let { drawWorldBox(it, attackOutline(settings, nowMs)) }
        }
        if (settings.beam) {
            drawBeam(settings.fillColor)
        }
    }

    /**
     * One gliding full block: the drawn corner is the tween between the block we came from and the block we are
     * going to, the outline follows the fade, and the face alpha blooms once on arrival ([GlidingBlock.fillBoost]).
     */
    private fun WorldRenderEnvironment.drawGlidingBlock(block: GlidingBlock, fill: Color4b, outline: Color4b) {
        val alpha = block.alpha.value
        if (alpha <= 0f) return
        // `Color4b.fade` can only DIM, and the arrival bloom has to be able to push the face past its configured
        // alpha, so the face channel is computed directly (`render/engine/type/Color4b.kt:170-176`).
        val face = (fill.a * alpha * block.fillBoost).toInt().coerceIn(0, MAX_CHANNEL)
        withPositionRelativeToCamera(block.corner()) {
            drawBox(
                FULL_BOX,
                faceColor = fill.with(a = face),
                outlineColor = outline.fade(alpha.coerceIn(0f, 1f)),
            )
        }
    }

    /** Outline of a world-space [box], translated so its min corner is the local origin. */
    private fun WorldRenderEnvironment.drawWorldBox(box: AABB, outline: Color4b) {
        val origin = Vec3(box.minX, box.minY, box.minZ)
        withPositionRelativeToCamera(origin) {
            drawBox(box.move(-origin.x, -origin.y, -origin.z), faceColor = null, outlineColor = outline)
        }
    }

    /**
     * A thin column fading out over the block the crystal will occupy ([BlockPos.above] of the clicked obsidian,
     * `EndCrystalItem.useOn`, see `ExplosionMath.crystalCenter`), so the placement is findable from a distance. Its
     * height grows out of the ground with an overshoot and retracts when the placement is released, and it rides
     * the marker's glide.
     */
    private fun WorldRenderEnvironment.drawBeam(fill: Color4b) {
        val height = BEAM_HEIGHT * beam.value
        if (height <= 0.0) return
        withPositionRelativeToCamera(placeBox.corner().add(0.0, 1.0, 0.0)) {
            drawGradientSides(
                height = height,
                baseColor = fill,
                topColor = fill.with(a = 0),
                box = BEAM_BOX,
            )
        }
    }

    /**
     * Outline colour of the crystal we are about to hit, flashed towards white for [ATTACK_FLASH_MS] from the
     * moment the attack packet went out (the same [lastAttackAt] stamp the shockwave uses).
     */
    private fun attackOutline(settings: RenderSettings, nowMs: Long): Color4b {
        val base = settings.attackColor
        if (lastAttackAt == 0L) return base
        val rest = 1f - (nowMs - lastAttackAt).toFloat() / ATTACK_FLASH_MS
        if (rest <= 0f || rest > 1f) return base

        val flash = AuraEase.OUT_CUBIC.ease(rest)
        val lit = (base.a + (MAX_CHANNEL - base.a) * flash).toInt().coerceIn(0, MAX_CHANNEL)
        return base.interpolateTo(Color4b.WHITE, (flash * ATTACK_FLASH_MIX).toDouble()).with(a = lit)
    }

    /** True while any slot still has a ripple inside its [SHOCKWAVE_MS] window. */
    private fun hasLiveShockwave(now: Long): Boolean {
        for (index in shockwaveCenters.indices) {
            if (shockwaveCenters[index] != null && now - shockwaveStarts[index] < SHOCKWAVE_MS) {
                return true
            }
        }
        return false
    }

    /**
     * One ripple per live shockwave, plus the optional orbit. Finished slots are released here, so a paused game
     * never keeps a stale ripple.
     */
    private fun WorldRenderEnvironment.drawShockwaves(settings: RenderSettings, now: Long) {
        val color = settings.shockwaveColor
        for (index in shockwaveCenters.indices) {
            val center = shockwaveCenters[index] ?: continue
            val age = (now - shockwaveStarts[index]).toFloat()
            if (age < 0f || age >= SHOCKWAVE_MS) {
                shockwaveCenters[index] = null
                continue
            }
            withPositionRelativeToCamera(center) {
                drawRipple(color, age)
                if (settings.orbit) {
                    drawOrbit(color, age)
                }
            }
        }
    }

    /**
     * Two concentric rings so the wave reads as having depth: the outer one eases out over the full
     * [SHOCKWAVE_MS] with an `(1 - t)^2` alpha (the original ripple), the inner one snaps out on
     * [AuraEase.OUT_BACK] over the much shorter [SHOCKWAVE_INNER_MS] and is gone before the outer is half-way.
     */
    private fun WorldRenderEnvironment.drawRipple(color: Color4b, age: Float) {
        val progress = age / SHOCKWAVE_MS
        val rest = 1f - progress
        drawCircleOutline(SHOCKWAVE_RADIUS * AuraEase.OUT_CUBIC.ease(progress), color.fade(rest * rest))

        val innerProgress = age / SHOCKWAVE_INNER_MS
        if (innerProgress >= 1f) return
        drawCircleOutline(
            SHOCKWAVE_RADIUS * SHOCKWAVE_INNER_SCALE * AuraEase.OUT_BACK.ease(innerProgress),
            color.fade((1f - innerProgress) * SHOCKWAVE_INNER_ALPHA),
        )
    }

    /**
     * The competitor client's orbital flourish (`rockstar-client-src/src/main/java/rockstar/client/
     * TargetEspModule.java:186-200`): [ORBIT_POINTS] points every [ORBIT_STEP_DEG] degrees at
     * `(cos, sin)(angle + t * spin) * radius * scale`, each raised by `base + amplitude * |sin(angle)|`, so the ring
     * looks like a crown that turns and shrinks as the wave decays. Drawn as ONE line mesh - two vertices per point,
     * no allocation inside the loop.
     */
    private fun WorldRenderEnvironment.drawOrbit(color: Color4b, age: Float) {
        val progress = age / SHOCKWAVE_MS
        val rest = 1f - progress
        val faded = color.fade(rest * rest * ORBIT_ALPHA)
        if (faded.isTransparent) return

        val radius = SHOCKWAVE_RADIUS * (ORBIT_SCALE - ORBIT_SHRINK * progress)
        val spin = progress * ORBIT_SPIN_DEG
        val argb = faded.argb
        drawCustomMesh(ClientRenderPipelines.Lines) { pose ->
            for (step in 0 until ORBIT_POINTS) {
                val degrees = step * ORBIT_STEP_DEG
                val theta = (degrees + spin) * DEG_TO_RAD
                val x = (cos(theta) * radius).toFloat()
                val z = (sin(theta) * radius).toFloat()
                val height = ORBIT_BASE_HEIGHT + ORBIT_HEIGHT * abs(sin(degrees * DEG_TO_RAD)).toFloat()
                addVertex(pose, x, 0f, z).setColor(argb)
                addVertex(pose, x, height, z).setColor(argb)
            }
        }
    }

    /**
     * Cold -> hot by `AuraTargetRenderer.heatRatio`, at full alpha so the glyphs stay readable. A placement that
     * kills outright uses `RenderSettings.attackColor` instead: the approved setting list has no separate lethal
     * colour, and that one is already the module's "this crystal ends it" red.
     */
    private fun targetColor(visuals: AuraVisuals, settings: RenderSettings): Color4b {
        if (visuals.lethal) return settings.attackColor.with(a = MAX_CHANNEL)
        val ratio = AuraTargetRenderer.heatRatio(visuals).toDouble()
        return settings.ringCold.interpolateTo(settings.ringHot, ratio).with(a = MAX_CHANNEL)
    }

    /**
     * The SF Pro face the damage text prefers, or `null` while it is not usable - see
     * `ModuleTestCrystalAura.damageFont`. `FontFace.renderer` is a lazy that builds a `FontRenderer` over
     * `FontManager.glyphManager` (`render/FontFace.kt:56-58`), which throws while the glyph manager does not exist
     * yet, so the resolution is guarded and cached.
     */
    private fun fontRenderer(): FontRenderer? {
        val face = ModuleTestCrystalAura.damageFont ?: return null
        cachedRenderer?.let { if (it.font === face) return it }
        val renderer = runCatching { face.renderer }.getOrNull() ?: return null
        cachedRenderer = renderer
        return renderer
    }

    /** Advanced width of [text] at pixel height [size], through whichever text path is active. */
    private fun textWidth(text: String, size: Float): Float {
        val renderer = fontRenderer() ?: return SystemDraw.textWidth(text, size, TEXT_FAMILY)
        return renderer.getStringWidth(renderer.process(text)) * (size / renderer.height)
    }

    /**
     * Height of one line at pixel height [size]. The `FontRenderer` path is scaled by `size / renderer.height`, so
     * its line box is exactly [size] tall; the SystemDLC atlas carries its own line height.
     */
    private fun textLineHeight(size: Float): Float =
        if (fontRenderer() == null) SystemDraw.lineHeight(size, TEXT_FAMILY) else size

    /**
     * Draws [text] with its top-left at ([drawX], [drawY]) and returns the pen X after the last glyph.
     *
     * `FontRenderer` bakes one atlas per face and scales at draw time (`render/AbstractFontRenderer.kt:114-131`:
     * `DrawParameters.scale` multiplies both metrics and geometry), so the pixel height is requested as
     * `size / renderer.height`. Each `process` hands back the SAME recycled instance
     * (`render/engine/font/processor/MinecraftTextProcessor.kt:31-53`), which is why every string is processed and
     * consumed in one step instead of being measured up front and kept.
     */
    private fun drawText(
        ctx: GuiGraphicsExtractor,
        text: String,
        drawX: Float,
        drawY: Float,
        size: Float,
        color: Color4b,
    ): Float {
        val renderer = fontRenderer()
            ?: return SystemDraw.text(ctx, text, drawX, drawY, size, color, TEXT_FAMILY)

        val factor = size / renderer.height
        val processed = renderer.process(text, color)
        val width = renderer.getStringWidth(processed) * factor
        with(ctx) {
            renderer.draw(processed) {
                x = drawX
                y = drawY
                scale = factor
            }
        }
        return drawX + width
    }

    private fun format(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

    /**
     * A full block whose DRAWN position is a tween: retargeting it records where it is right now and springs from
     * there to the new block, so a plan that hops one block over glides instead of teleporting. [alpha] fades the
     * whole thing in and out with the plan, and [fillBoost] blooms the face alpha once, at the end of the glide.
     */
    private class GlidingBlock {

        private val glide = AuraAnim(GLIDE_MS, 1f, AuraEase.SPRING)
        private val bloom = AuraAnim(BLOOM_MS, 0f, AuraEase.OUT_CUBIC)

        /** Opacity of the whole block: 1 while the plan names it, 0 afterwards. */
        val alpha = AuraAnim(FADE_MS, 0f, AuraEase.OUT_CUBIC)

        private var from = Vec3.ZERO
        private var to = Vec3.ZERO
        private var key: BlockPos? = null
        private var bloomed = true

        /** True while anything of this block is still on screen. */
        val visible: Boolean
            get() = alpha.value > 0f

        /** Extra face-alpha factor of the arrival bloom; `1` once it decayed. */
        val fillBoost: Float
            get() = 1f + bloom.value * BLOOM_GAIN

        /**
         * Pushes [pos] (which may be `null`) and returns true when the named block actually CHANGED this frame.
         * The arrival bloom is fired on the first frame the glide is settled, not when it starts.
         */
        fun retarget(pos: BlockPos?): Boolean {
            if (!bloomed && glide.settled) {
                bloomed = true
                bloom.snap(1f)
                bloom.target = 0f
            }
            alpha.target = if (pos == null) 0f else 1f
            if (pos == null || pos == key) {
                return false
            }

            from = if (key == null) cornerOf(pos) else corner()
            to = cornerOf(pos)
            key = pos.immutable()
            bloomed = false
            glide.snap(0f)
            glide.target = 1f
            return true
        }

        /** The lower-north-west corner currently drawn at. */
        fun corner(): Vec3 {
            val t = glide.value.toDouble()
            return Vec3(
                from.x + (to.x - from.x) * t,
                from.y + (to.y - from.y) * t,
                from.z + (to.z - from.z) * t,
            )
        }

        /** The centre of the currently drawn block, i.e. the anchor of the damage text. */
        fun center(): Vec3 = corner().add(HALF_BLOCK, 0.0, HALF_BLOCK)

        fun reset() {
            glide.snap(1f)
            bloom.snap(0f)
            alpha.snap(0f)
            from = Vec3.ZERO
            to = Vec3.ZERO
            key = null
            bloomed = true
        }

        private fun cornerOf(pos: BlockPos) = Vec3(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
    }

    /** Lifetime and end radius of one shockwave ripple, and how many may be alive at once. */
    private const val SHOCKWAVE_MS = 260f
    private const val SHOCKWAVE_RADIUS = 4.0f
    private const val SHOCKWAVE_RING = 24

    /** The inner ring: shorter, smaller and dimmer than the outer one. */
    private const val SHOCKWAVE_INNER_MS = 170f
    private const val SHOCKWAVE_INNER_SCALE = 0.55f
    private const val SHOCKWAVE_INNER_ALPHA = 0.7f

    /** The orbit crown around a ripple; [ORBIT_SPIN_DEG] is how far it turns over one ripple's whole life. */
    private const val ORBIT_POINTS = 18
    private const val ORBIT_STEP_DEG = 20.0
    private const val ORBIT_SPIN_DEG = 40f
    private const val ORBIT_SCALE = 1.15f
    private const val ORBIT_SHRINK = 0.45f
    private const val ORBIT_ALPHA = 0.55f
    private const val ORBIT_BASE_HEIGHT = 0.1f
    private const val ORBIT_HEIGHT = 0.45f
    private const val DEG_TO_RAD = PI / 180.0

    /** Flash of the attacked crystal's outline: how long, and how far towards white it pulls. */
    private const val ATTACK_FLASH_MS = 180f
    private const val ATTACK_FLASH_MIX = 0.8f

    /** Height of the placement beam and the middle-quarter footprint it is drawn on. */
    private const val BEAM_HEIGHT = 2.0
    private const val BEAM_INSET = 0.375
    private val BEAM_BOX: AABB = FULL_BOX.deflate(BEAM_INSET, 0.0, BEAM_INSET)

    /** Damage text: anchored one and a bit blocks over the centre of the placement block. */
    private const val TEXT_HEIGHT = 1.6
    private const val TEXT_SIZE = 11.0f
    private const val SELF_SEPARATOR = " / "
    private val TEXT_FAMILY = SystemFont.Family.B
    private val SELF_TEXT_COLOR = Color4b(190, 190, 190, 200)

    /** Tween lengths of the plan overlay, before `AuraAnim.speed`. */
    private const val GLIDE_MS = 200L
    private const val BLOOM_MS = 260L
    private const val FADE_MS = 180L
    private const val BEAM_MS = 240L
    private const val TEXT_ROLL_MS = 180L
    private const val TEXT_POP_MS = 200L
    private const val TEXT_COLOR_MS = 220L

    /** Peak of the text pop, the floor its spring undershoot is clamped at, and the arrival bloom's face gain. */
    private const val TEXT_POP_PEAK = 1.18f
    private const val TEXT_MIN_POP = 0.5f
    private const val BLOOM_GAIN = 1.4f

    private const val HALF_BLOCK = 0.5
    private const val MAX_CHANNEL = 255
}
