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
package net.ccbluex.liquidbounce.features.module.modules.render.hud3

import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.text.dropPort
import net.ccbluex.liquidbounce.utils.text.rootDomain
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The watermark pill — `<3:489>`, a 361x26 fill box at (20, 20) of the design frame.
 *
 * Its content is a horizontal flow of `[icon 16][gap 5][text]` segments. The brand is joined to the
 * rest by the pill's own auto-layout gap of **5** (`<3:489>`) while the info segments are separated
 * from each other by **10** (`<3:356>`) — two different numbers, both reproduced.
 *
 * The design's 361 px width is the width **its** strings happened to measure; a live HUD has to
 * re-measure, so the pill is laid out from the real text widths plus the file's own paddings and
 * gaps. Fed the design's own text widths that arithmetic returns 361 exactly, and the same holds
 * for every segment group.
 *
 * A value with a unit (`123 fps`, `231 ms`) is one segment whose two runs share a baseline. The
 * design bottom-aligns their line boxes instead (`align = MAX`, `<3:362>`); with one family at
 * 12 px and 10 px the two placements differ by a fraction of a pixel, and a shared baseline is the
 * one that stays right if either size is ever changed.
 */
internal class Hud3Watermark(parent: EventListener) :
    Hud3Panel(parent, "Watermark", Hud3Anchor.TOP_LEFT, 20f, 20f) {

    private val showBrand by boolean("Brand", true)
    private val showUser by boolean("User", true)
    private val showFps by boolean("Fps", true)
    private val showServer by boolean("Server", true)
    private val showPing by boolean("Ping", true)

    /** One `[icon][gap][value][unit]` run of the pill. */
    private class Segment(val icon: String, val value: String, val unit: String?)

    /** Everything measured for one frame, so drawing does no arithmetic of its own. */
    private class Layout(
        val brand: String,
        val brandWidth: Float,
        val segments: List<Segment>,
        val segmentWidths: FloatArray,
        val width: Float,
    )

    override fun render(event: OverlayRenderEvent, dt: Float) {
        val density = frameDensity
        val layout = measure(density)
        if (layout == null) {
            fade(false, dt)
            return
        }
        val alpha = fade(true, dt)
        if (alpha <= 0.004f) {
            return
        }

        val ctx = event.context
        val frame = frame(layout.width, Hud3Theme.ROW_26, alpha)
        ctx.pushFrame(frame)
        ctx.hud3Pill(0f, 0f, layout.width, Hud3Theme.ROW_26, alpha, density, ModuleHud3.glass(ctx))
        draw(ctx, layout, density, alpha)
        ctx.popFrame()
    }

    /** Collects the live values and measures the pill, or `null` when there is nothing to show. */
    private fun measure(density: Float): Layout? {
        val segments = ArrayList<Segment>(SEGMENT_CAPACITY)
        if (showUser) {
            segments += Segment(Hud3Icons.USER, mc.player?.gameProfile?.name ?: "", null)
        }
        if (showFps) {
            segments += Segment(Hud3Icons.FRAME, mc.fps.toString(), "fps")
        }
        if (showServer) {
            segments += Segment(Hud3Icons.PAD, serverName(), null)
        }
        if (showPing) {
            segments += Segment(Hud3Icons.CONNECT, ping().toString(), "ms")
        }
        segments.removeAll { it.value.isEmpty() }

        val brand = if (showBrand) LiquidBounce.CLIENT_NAME else ""
        if (brand.isEmpty() && segments.isEmpty()) {
            return null
        }

        val brandWidth = if (brand.isEmpty()) {
            0f
        } else {
            Hud3Theme.ICON_16 + Hud3Theme.GAP + textWidth(brand, Hud3Theme.PX_12, density)
        }
        val segmentWidths = FloatArray(segments.size) { index -> segmentWidth(segments[index], density) }

        var content = brandWidth
        if (brandWidth > 0f && segments.isNotEmpty()) {
            content += Hud3Theme.GAP
        }
        for (index in segments.indices) {
            if (index > 0) {
                content += SEGMENT_GAP
            }
            content += segmentWidths[index]
        }

        return Layout(brand, brandWidth, segments, segmentWidths, Hud3Theme.PAD * 2f + content)
    }

    private fun segmentWidth(segment: Segment, density: Float): Float {
        var width = Hud3Theme.ICON_16 + Hud3Theme.GAP + textWidth(segment.value, Hud3Theme.PX_12, density)
        if (segment.unit != null) {
            width += UNIT_GAP + textWidth(segment.unit, Hud3Theme.PX_10, density)
        }
        return width
    }

    private fun draw(ctx: GuiGraphicsExtractor, layout: Layout, density: Float, alpha: Float) {
        val iconY = (Hud3Theme.ROW_26 - Hud3Theme.ICON_16) * 0.5f
        val valueTop = textTopCentered(Hud3Theme.PX_12, density, 0f, Hud3Theme.ROW_26)
        val unitTop = textTopOnBaseline(
            Hud3Theme.PX_10, density, textBaseline(Hud3Theme.PX_12, density, valueTop),
        )
        val text = scaled(Hud3Theme.TEXT, alpha)
        val dim = scaled(Hud3Theme.TEXT_DIM, alpha)
        val accent = scaled(Hud3Theme.ACCENT, alpha)

        var cursor = Hud3Theme.PAD
        if (layout.brand.isNotEmpty()) {
            Hud3Icons.draw(ctx, Hud3Icons.LOGO, cursor, iconY, Hud3Theme.ICON_16, accent)
            ctx.hud3Text(
                layout.brand, cursor + Hud3Theme.ICON_16 + Hud3Theme.GAP, valueTop,
                Hud3Theme.PX_12, density, text,
            )
            cursor += layout.brandWidth
            if (layout.segments.isNotEmpty()) {
                cursor += Hud3Theme.GAP
            }
        }
        for ((index, segment) in layout.segments.withIndex()) {
            if (index > 0) {
                cursor += SEGMENT_GAP
            }
            Hud3Icons.draw(ctx, segment.icon, cursor, iconY, Hud3Theme.ICON_16, accent)
            val valueX = cursor + Hud3Theme.ICON_16 + Hud3Theme.GAP
            ctx.hud3Text(segment.value, valueX, valueTop, Hud3Theme.PX_12, density, text)
            if (segment.unit != null) {
                val unitX = valueX + textWidth(segment.value, Hud3Theme.PX_12, density) + UNIT_GAP
                ctx.hud3Text(segment.unit, unitX, unitTop, Hud3Theme.PX_10, density, dim)
            }
            cursor += layout.segmentWidths[index]
        }
    }

    /**
     * The address as the design shows it: `funtime.su`, i.e. the root domain without the port —
     * the same reduction `AutoConfig` applies. Singleplayer has no server, so the segment drops
     * out rather than showing a placeholder.
     */
    private fun serverName(): String = mc.currentServer?.ip?.dropPort()?.rootDomain() ?: ""

    private fun ping(): Int {
        val player = mc.player ?: return 0
        return mc.connection?.getPlayerInfo(player.uuid)?.latency ?: 0
    }

    private companion object {
        const val SEGMENT_CAPACITY = 4

        /** Gap between the info segments — `<3:356>` itemSpacing. */
        const val SEGMENT_GAP = 10f

        /** Gap between a value and its unit — `<3:362>` itemSpacing. */
        const val UNIT_GAP = 3f
    }
}
