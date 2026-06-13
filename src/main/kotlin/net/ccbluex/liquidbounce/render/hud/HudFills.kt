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

package net.ccbluex.liquidbounce.render.hud

import net.ccbluex.liquidbounce.render.drawGradientRoundedRect
import net.ccbluex.liquidbounce.render.drawSweepRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs

/**
 * One-call animated "переливание" fills for any HUD background / rounded rectangle — the same flowing
 * effects as the text, applied to panels. They layer [HudEffects] on top of
 * [net.ccbluex.liquidbounce.render.drawGradientRoundedRect] (which reuses the SDF rounded-rect shader,
 * so corners stay crisp and antialiased).
 *
 * Call every frame from a component's [net.ccbluex.liquidbounce.event.events.OverlayRenderEvent] handler.
 */

/** Rainbow chroma fill flowing diagonally across the rect. [baseOffset] shifts the whole hue (per-row). */
fun GuiGraphicsExtractor.drawChromaRoundedRect(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    radius: Float,
    alpha: Float = 1f,
    periodMs: Long = 10_000,
    spread: Float = 0.25f,
    baseOffset: Float = 0f,
) {
    drawGradientRoundedRect(
        x0, y0, x1, y1, radius,
        HudEffects.chroma(baseOffset, periodMs, alpha = alpha).argb,
        HudEffects.chroma(baseOffset + spread * 0.5f, periodMs, alpha = alpha).argb,
        HudEffects.chroma(baseOffset + spread, periodMs, alpha = alpha).argb,
        HudEffects.chroma(baseOffset + spread * 0.5f, periodMs, alpha = alpha).argb,
    )
}

/** Two-color gradient fill that flows vertically over time (top/bottom out of phase). */
fun GuiGraphicsExtractor.drawGradientFlowRoundedRect(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    radius: Float,
    colorA: Color4b,
    colorB: Color4b,
    periodMs: Long = 4_000,
) {
    val top = HudEffects.gradient(colorA, colorB, offset = 0f, periodMs = periodMs).argb
    val bottom = HudEffects.gradient(colorA, colorB, offset = 0.5f, periodMs = periodMs).argb
    drawGradientRoundedRect(x0, y0, x1, y1, radius, top, bottom, bottom, top)
}

/** Rainbow that visibly *travels along* the rect (full hue spread, scrolling with time). */
fun GuiGraphicsExtractor.drawChromaSweepRoundedRect(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    radius: Float,
    alpha: Float = 1f,
    periodMs: Long = 6_000,
    spread: Float = 1f,
    columns: Int = 24,
    baseOffset: Float = 0f,
) {
    drawSweepRoundedRect(x0, y0, x1, y1, radius, columns) { fraction ->
        HudEffects.chroma(offset = baseOffset + fraction * spread, periodMs = periodMs, alpha = alpha).argb
    }
}

/**
 * A bright [shine] band travelling across a [base]-filled rect (the "проходящий вдоль" highlight).
 * [bandWidth] is the band's fraction of the width.
 */
fun GuiGraphicsExtractor.drawShineRoundedRect(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    radius: Float,
    base: Color4b,
    shine: Color4b,
    periodMs: Long = 2_500,
    bandWidth: Float = 0.28f,
    columns: Int = 24,
) {
    val pos = HudEffects.phase(periodMs)
    drawSweepRoundedRect(x0, y0, x1, y1, radius, columns) { fraction ->
        val raw = abs(fraction - pos)
        val dist = minOf(raw, 1f - raw) // wrap-around so the band re-enters seamlessly
        val band = (1f - dist / bandWidth).coerceIn(0f, 1f)
        val t = band * band * (3f - 2f * band) // smoothstep
        base.interpolateTo(shine, t.toDouble()).argb
    }
}
