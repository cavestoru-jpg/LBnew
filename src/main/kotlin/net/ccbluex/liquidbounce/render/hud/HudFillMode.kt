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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Background fill styles selectable in [HudTheme] and applied by [drawStyledFill]. */
enum class HudFillMode(override val tag: String) : Tagged {
    STATIC("Static"),
    RAINBOW("Rainbow"),
    SWEEP("RainbowSweep"),
    GRADIENT("Gradient"),
    SHINE("Shine"),
}

/**
 * Draws a rounded rectangle filled according to [mode], routing to the matching [HudFills] helper.
 * [hueOffset] shifts the hue of the rainbow modes (used per-row for a flowing list); ignored otherwise.
 */
@Suppress("LongParameterList")
fun GuiGraphicsExtractor.drawStyledFill(
    mode: HudFillMode,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    radius: Float,
    primary: Color4b,
    secondary: Color4b,
    periodMs: Long = 6_000,
    hueOffset: Float = 0f,
) {
    when (mode) {
        HudFillMode.STATIC -> drawRoundedRect(x0, y0, x1, y1, radius, fillColor = primary)
        HudFillMode.RAINBOW -> drawChromaRoundedRect(x0, y0, x1, y1, radius, periodMs = periodMs, baseOffset = hueOffset)
        HudFillMode.SWEEP -> drawChromaSweepRoundedRect(x0, y0, x1, y1, radius, periodMs = periodMs, baseOffset = hueOffset)
        HudFillMode.GRADIENT -> drawGradientFlowRoundedRect(x0, y0, x1, y1, radius, primary, secondary, periodMs = periodMs)
        HudFillMode.SHINE -> drawShineRoundedRect(x0, y0, x1, y1, radius, primary, secondary, periodMs = periodMs)
    }
}
