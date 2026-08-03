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

package net.ccbluex.liquidbounce.integration.theme.component.components.targethud

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.HideAppearance
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.combat.intel.TargetIntel.nametagHealth
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHudTheme
import net.ccbluex.liquidbounce.integration.theme.component.components.NativeHudComponent
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.drawCustomElement
import net.ccbluex.liquidbounce.render.drawLines
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.drawTexQuad
import net.ccbluex.liquidbounce.render.engine.font.hud.HudFont
import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.getBoundsXYWH
import net.ccbluex.liquidbounce.render.hud.HudEffects
import net.ccbluex.liquidbounce.render.hud.HudStyle
import net.ccbluex.liquidbounce.render.hud.drawStyledFill
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.render.Alignment
import net.ccbluex.liquidbounce.utils.render.textureSetup
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.ceil

/** Distinct head-based TargetHUD concepts; switch live (Preview shows them without a fight). */
enum class TargetHudStyle(override val tag: String) : Tagged {
    AVATAR("Avatar"), // head + name + (HP count & distance) + HP bar + armor
    GRAPH("Graph"),   // head + name + a live HP-over-time line graph
}

/** Shapes for the HP bar — its *form*, independent of colour. */
enum class HealthBarShape(override val tag: String) : Tagged {
    PILL("Pill"),           // rounded rectangle
    FLAT("Flat"),           // sharp rectangle
    SEGMENTED("Segmented"), // notched into pieces
    OUTLINE("Outline"),     // hollow outline with an inset fill
    SKEWED("Skewed"),       // slanted parallelogram
}

/** Snapshot of the rendered target — real or fake (preview). */
private class TargetInfo(
    val name: String,
    val health: Float,
    val maxHealth: Float,
    val distance: Float,
    val armor: List<ItemStack>,
    val held: ItemStack,
    val skin: Identifier?,
) {
    val pct: Float get() = (health / maxHealth.coerceAtLeast(1f)).coerceIn(0f, 1f)
    val items: List<ItemStack> get() = (armor + held).filter { !it.isEmpty }
}

/**
 * Native TargetHUD. Each style shows the target's face/head. With no real combat target, [preview] draws a
 * fake one so the designs can be compared from ClickGUI. Styled by its [HudStyle] / [ModuleHudTheme].
 */
object TargetHudComponent : NativeHudComponent("TargetHUD", true, Alignment.center()) {

    private val fontSize by float("FontSize", 9f, 6f..20f)
    private val styleMode by enumChoice("Style", TargetHudStyle.AVATAR)
    private val barShape by enumChoice("BarShape", HealthBarShape.PILL)
    private val headRadius by float("HeadRadius", 0f, 0f..16f)
    private val preview by boolean("Preview", true)
    private val useGlobalTheme by boolean("UseGlobalTheme", false)
    private val ownStyle = tree(HudStyle("Effect"))

    private val style get() = if (useGlobalTheme) ModuleHudTheme.style else ownStyle

    private val trackColor = Color4b(0, 0, 0, 130)
    private val headPlaceholder = Color4b(55, 58, 68, 255)

    // HP-over-time samples for the Graph style (reset when the target changes).
    private const val MAX_SAMPLES = 120
    private val hpHistory = ArrayDeque<Float>()
    private var historyKey = ""

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val renderHandler = handler<OverlayRenderEvent> { event ->
        if (HideAppearance.isHidingNow) {
            return@handler
        }

        val info = currentTarget() ?: if (preview) previewInfo() else return@handler
        val s = style
        val px = fontSize

        with(event.context) {
            when (styleMode) {
                TargetHudStyle.AVATAR -> drawAvatar(info, s, px)
                TargetHudStyle.GRAPH -> drawGraph(info, s, px)
            }
        }
    }

    private fun currentTarget(): TargetInfo? {
        val target = ModuleKillAura.targetTracker.target ?: return null
        val self = mc.player ?: return null
        // Same scoreboard-aware reading the nametags use, so the two never disagree.
        val shownHealth = target.nametagHealth()
        return TargetInfo(
            name = target.name.string,
            health = shownHealth,
            maxHealth = target.maxHealth.coerceAtLeast(shownHealth),
            distance = self.distanceTo(target),
            armor = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
                .map { target.getItemBySlot(it) },
            held = target.getItemBySlot(EquipmentSlot.MAINHAND),
            skin = (target as? AbstractClientPlayer)?.skin?.body?.texturePath(),
        )
    }

    private fun previewInfo() = TargetInfo(
        name = "Steve",
        // Oscillate so the Graph/bars visibly animate while previewing.
        health = HudEffects.pulse(periodMs = 4_000, min = 0.12f, max = 0.95f) * 20f,
        maxHealth = 20f,
        distance = 3.2f,
        armor = listOf(Items.DIAMOND_HELMET, Items.IRON_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.GOLDEN_BOOTS)
            .map { it.defaultInstance },
        held = Items.DIAMOND_SWORD.defaultInstance,
        skin = mc.player?.skin?.body?.texturePath(),
    )

    // -- Styles ------------------------------------------------------------------------------------

    /** AVATAR: head + name, HP count & distance on the other side of the name, segmented bar, armor under. */
    context(ctx: GuiGraphicsExtractor)
    private fun drawAvatar(info: TargetInfo, s: HudStyle, px: Float) {
        val smallPx = px * 0.8f
        val smallH = HudFont.lineHeight(smallPx)
        val distStr = "%.1fm".format(info.distance)
        val hpStr = "${ceil(info.health).toInt()}/${info.maxHealth.toInt()}"
        val items = info.items
        val padX = 6f
        val padY = 5f
        val gap = 6f
        val barH = 5f
        val armorSize = px * 1.3f
        val nameH = HudFont.lineHeight(px)
        val nameW = HudFont.width(info.name, px)
        val hpW = HudFont.width(hpStr, smallPx)
        val distW = HudFont.width(distStr, smallPx)
        val infoBlockW = hpW + 5f + distW

        val rightW = maxOf(nameW + 10f + infoBlockW, items.size * armorSize, 86f)
        val rightColH = nameH + 3f + barH + 3f + armorSize
        val headSize = rightColH

        val box = alignment.getBounds(padX * 2f + headSize + gap + rightW, padY * 2f + rightColH)
        panel(box, s)

        val xL = box.xMin + padX
        val y = box.yMin + padY
        drawHead(info.skin, xL, y, headSize, headRadius)

        val tx = xL + headSize + gap
        val rightEdge = tx + rightW
        val infoY = y + (nameH - smallH) * 0.5f
        var ty = y
        // Name on the left; HP count + distance on the right (other side of the name).
        text(info.name, tx, ty, px, Color4b.WHITE, s)
        text(hpStr, rightEdge - hpW, infoY, smallPx, healthColor(info.pct), s)
        text(distStr, rightEdge - hpW - 5f - distW, infoY, smallPx, Color4b(180, 180, 190, 255), s)
        ty += nameH + 3f
        ctx.healthBar(tx, ty, rightW, barH, info.pct, trackColor, s, barShape)
        ty += barH + 3f
        drawItems(items, tx, ty, armorSize)
    }

    /** GRAPH: compact — head + name + HP%, a live HP-over-time line graph, and a small armor row. */
    context(ctx: GuiGraphicsExtractor)
    private fun drawGraph(info: TargetInfo, s: HudStyle, px: Float) {
        val padX = 3f
        val padY = 3f
        val gap = 3f
        val graphH = 14f
        val armorSize = px * 1.3f
        val headSize = HudFont.lineHeight(px)
        val items = info.items
        val nameW = HudFont.width(info.name, px)
        val hpStr = "${(info.pct * 100f).toInt()}%"
        val hpW = HudFont.width(hpStr, px)
        // Tight top row: head + name + HP% right after the name (no stretched gap).
        val topRowW = headSize + gap + nameW + 5f + hpW
        val contentW = maxOf(topRowW, items.size * armorSize, 70f)

        val box = alignment.getBounds(contentW + padX * 2f, padY * 2f + headSize + gap + graphH + gap + armorSize)
        panel(box, s)

        val xL = box.xMin + padX
        val y = box.yMin + padY
        drawHead(info.skin, xL, y, headSize, headRadius)
        text(info.name, xL + headSize + gap, y, px, Color4b.WHITE, s)
        text(hpStr, xL + headSize + gap + nameW + 5f, y, px, healthColor(info.pct), s)

        val gy = y + headSize + gap
        ctx.drawRoundedRect(xL, gy, xL + contentW, gy + graphH, 2f, fillColor = trackColor)

        // Sample HP over time (reset on target change) and draw it as a polyline.
        if (historyKey != info.name) {
            hpHistory.clear()
            historyKey = info.name
        }
        hpHistory.addLast(info.pct)
        while (hpHistory.size > MAX_SAMPLES) {
            hpHistory.removeFirst()
        }

        val n = hpHistory.size
        if (n >= 2) {
            val pts = FloatArray((n - 1) * 4)
            for (i in 0 until n - 1) {
                pts[i * 4] = xL + contentW * (i / (n - 1).toFloat())
                pts[i * 4 + 1] = gy + graphH * (1f - hpHistory[i])
                pts[i * 4 + 2] = xL + contentW * ((i + 1) / (n - 1).toFloat())
                pts[i * 4 + 3] = gy + graphH * (1f - hpHistory[i + 1])
            }
            ctx.drawLines(pts, healthColor(info.pct).argb, ctx.getBoundsXYWH(xL, gy, contentW, graphH))
        }

        drawItems(items, xL, gy + graphH + gap, armorSize)
    }

    // -- Helpers -----------------------------------------------------------------------------------

    /** Draws the player's face (+ hat) from their skin, optionally rounded; a placeholder for non-players. */
    context(ctx: GuiGraphicsExtractor)
    private fun drawHead(skin: Identifier?, x: Float, y: Float, size: Float, radius: Float) {
        val r = radius.coerceIn(0f, size * 0.5f)
        if (skin == null) {
            ctx.drawRoundedRect(x, y, x + size, y + size, r, fillColor = headPlaceholder)
            return
        }
        val setup = mc.textureManager.getTexture(skin).textureSetup
        if (r <= 0f) {
            // Face (skin px 8..16 of 64) then the hat overlay (40..48).
            ctx.drawTexQuad(setup, x, y, x + size, y + size, 0.125f, 0.125f, 0.25f, 0.25f)
            ctx.drawTexQuad(setup, x, y, x + size, y + size, 0.625f, 0.125f, 0.75f, 0.25f)
            return
        }
        // Rounded: the rounded-texture shader composites face+hat and masks the corners.
        val sz = Math.round(size)
        val rr = Math.round(r)
        ctx.drawCustomElement(
            pipeline = ClientRenderPipelines.GUI.roundedTex(),
            textureSetup = setup,
            bounds = ctx.getBoundsXYWH(x, y, size, size),
        ) { pose ->
            addVertexWith2DPose(pose, x, y).setUv(0f, 0f).setColor(-1).setUv1(sz, sz).setUv2(rr, 0).setLineWidth(0f)
            addVertexWith2DPose(pose, x, y + size).setUv(0f, 1f).setColor(-1).setUv1(sz, sz).setUv2(rr, 0).setLineWidth(0f)
            addVertexWith2DPose(pose, x + size, y + size).setUv(1f, 1f).setColor(-1).setUv1(sz, sz).setUv2(rr, 0).setLineWidth(0f)
            addVertexWith2DPose(pose, x + size, y).setUv(1f, 0f).setColor(-1).setUv1(sz, sz).setUv2(rr, 0).setLineWidth(0f)
        }
    }

    context(ctx: GuiGraphicsExtractor)
    private fun panel(box: BoundingBox2f, s: HudStyle) {
        ctx.drawRoundedRect(
            box.xMin, box.yMin, box.xMax, box.yMax,
            s.radius,
            fillColor = s.backgroundColor,
            outlineColor = s.borderColor,
            outlineWidth = 1f,
        )
    }

    context(ctx: GuiGraphicsExtractor)
    private fun text(str: String, x: Float, y: Float, px: Float, color: Color4b, s: HudStyle) {
        if (s.textOutline) {
            HudFont.drawStyled(str, x, y, px, color = color, outline = s.textOutlineColor, outlineWidth = 0.6f)
        } else {
            HudFont.draw(str, x, y, px, color)
        }
    }

    /** Draws item icons left-to-right starting at ([x], [y]), each scaled to [size] px (16 = native). */
    context(ctx: GuiGraphicsExtractor)
    private fun drawItems(items: List<ItemStack>, x: Float, y: Float, size: Float) {
        if (items.isEmpty()) {
            return
        }
        val scale = size / 16f
        var ix = x
        for (stack in items) {
            ctx.pose().pushMatrix()
            ctx.pose().translate(ix, y)
            ctx.pose().scale(scale)
            ctx.item(stack, 0, 0)
            ctx.pose().popMatrix()
            ix += size
        }
    }

    private fun healthColor(pct: Float) = Color4b(
        ((1f - pct) * 255f).toInt().coerceIn(0, 255),
        (pct * 255f).toInt().coerceIn(0, 255),
        70,
        255,
    )
}

private fun GuiGraphicsExtractor.healthBar(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    pct: Float,
    track: Color4b,
    s: HudStyle,
    shape: HealthBarShape,
) {
    val fw = (w * pct).coerceIn(0f, w)
    val r = h * 0.5f

    when (shape) {
        HealthBarShape.PILL -> {
            drawRoundedRect(x, y, x + w, y + h, r, fillColor = track)
            if (fw > 0.5f) drawStyledFill(s.fill, x, y, x + fw, y + h, r, s.primaryColor, s.secondaryColor, s.periodMs)
        }

        HealthBarShape.FLAT -> {
            val flatR = 2f // slightly rounded corners
            drawRoundedRect(x, y, x + w, y + h, flatR, fillColor = track)
            if (fw > 0.5f) drawStyledFill(s.fill, x, y, x + fw, y + h, flatR, s.primaryColor, s.secondaryColor, s.periodMs)
        }

        HealthBarShape.SEGMENTED -> {
            drawRoundedRect(x, y, x + w, y + h, r, fillColor = track)
            if (fw > 0.5f) drawStyledFill(s.fill, x, y, x + fw, y + h, r, s.primaryColor, s.secondaryColor, s.periodMs)
            val segments = 10
            val gapW = 2f
            val notch = Color4b(10, 10, 14, 235)
            for (i in 1 until segments) {
                val gx = x + w * (i / segments.toFloat()) - gapW * 0.5f
                drawRoundedRect(gx, y, gx + gapW, y + h, 0f, fillColor = notch)
            }
        }

        HealthBarShape.OUTLINE -> {
            drawRoundedRect(x, y, x + w, y + h, r, outlineColor = s.primaryColor, outlineWidth = 1f)
            val inset = 2f
            if (fw > inset * 2f) {
                drawStyledFill(
                    s.fill, x + inset, y + inset, x + fw - inset, y + h - inset,
                    (r - inset).coerceAtLeast(0f), s.primaryColor, s.secondaryColor, s.periodMs,
                )
            }
        }

        HealthBarShape.SKEWED -> {
            val skew = h * 0.7f
            fillQuad(x + skew, y, x, y + h, x + w, y + h, x + w + skew, y, track.argb, track.argb)
            if (fw > 0.5f) {
                fillQuad(x + skew, y, x, y + h, x + fw, y + h, x + fw + skew, y, s.primaryColor.argb, s.secondaryColor.argb)
            }
        }
    }
}

/** Draws a 4-corner quad (TL, BL, BR, TR) with left (a,b) and right (c,d) colours. */
private fun GuiGraphicsExtractor.fillQuad(
    ax: Float, ay: Float,
    bx: Float, by: Float,
    cx: Float, cy: Float,
    dx: Float, dy: Float,
    colorLeft: Int,
    colorRight: Int,
) {
    val minX = minOf(minOf(ax, bx), minOf(cx, dx))
    val maxX = maxOf(maxOf(ax, bx), maxOf(cx, dx))
    val minY = minOf(minOf(ay, by), minOf(cy, dy))
    val maxY = maxOf(maxOf(ay, by), maxOf(cy, dy))
    drawCustomElement(bounds = getBoundsXYWH(minX, minY, maxX - minX, maxY - minY)) { pose ->
        addVertexWith2DPose(pose, ax, ay).setColor(colorLeft)
        addVertexWith2DPose(pose, bx, by).setColor(colorLeft)
        addVertexWith2DPose(pose, cx, cy).setColor(colorRight)
        addVertexWith2DPose(pose, dx, dy).setColor(colorRight)
    }
}
