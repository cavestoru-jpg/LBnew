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

package net.ccbluex.liquidbounce.integration.theme.component.components.arraylist

import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.HideAppearance
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHudTheme
import net.ccbluex.liquidbounce.integration.theme.component.components.NativeHudComponent
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.font.hud.HudFont
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.hud.HudStyle
import net.ccbluex.liquidbounce.render.hud.drawStyledFill
import net.ccbluex.liquidbounce.utils.render.Alignment

/**
 * Native ArrayList styled like the watermark, just thinner: each running (non-hidden) module is a
 * compact dark translucent row + a thin accent bar (carrying the [HudStyle] effect, with a per-row hue
 * offset) + the module name. Right-aligned, sorted by width. Effects come from its own [HudStyle] or the
 * global [ModuleHudTheme] (see UseGlobalTheme).
 */
object ArrayListComponent : NativeHudComponent("ArrayList", true, Alignment(
    horizontalAlignment = Alignment.ScreenAxisX.RIGHT,
    horizontalOffset = 5,
    verticalAlignment = Alignment.ScreenAxisY.TOP,
    verticalOffset = 5,
)) {

    private val fontSize by float("FontSize", 9f, 6f..24f)
    private val hueShiftPerRow by float("HueShiftPerRow", 0.05f, 0f..0.3f)
    private val useGlobalTheme by boolean("UseGlobalTheme", false)
    private val ownStyle = tree(HudStyle("Effect"))

    /** Effective style: this component's own, or the global theme when [useGlobalTheme] is on. */
    private val style get() = if (useGlobalTheme) ModuleHudTheme.style else ownStyle

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val renderHandler = handler<OverlayRenderEvent> { event ->
        if (HideAppearance.isHidingNow) {
            return@handler
        }

        val px = fontSize
        val modules = ModuleManager
            .filter { it.running && !it.hidden }
            .sortedByDescending { HudFont.width(it.name, px) }
        if (modules.isEmpty()) {
            return@handler
        }

        val s = style
        val padX = 5f
        val padY = 2f
        val gap = 4f
        val accentWidth = 2f
        val rowGap = 1f
        val lineH = HudFont.lineHeight(px) + padY * 2f

        // [padX][text][gap][accent][padX] — mirror of the watermark, accent on the screen-edge side.
        val rowWidths = modules.map { padX + HudFont.width(it.name, px) + gap + accentWidth + padX }
        val maxW = rowWidths.maxOrNull() ?: return@handler
        val totalH = lineH * modules.size + rowGap * (modules.size - 1)
        val box = alignment.getBounds(maxW, totalH)
        val rightX = box.xMax
        val radius = s.radius.coerceAtMost(lineH * 0.5f)

        with(event.context) {
            var y = box.yMin
            modules.forEachIndexed { index, module ->
                val x0 = rightX - rowWidths[index]
                val y1 = y + lineH

                // Watermark-style panel.
                drawRoundedRect(
                    x0, y, rightX, y1, radius,
                    fillColor = s.backgroundColor,
                    outlineColor = s.borderColor,
                    outlineWidth = 1f,
                )

                // Thin accent bar (carries the effect) on the right inner edge.
                val ax1 = rightX - padX
                val ax0 = ax1 - accentWidth
                drawStyledFill(
                    s.fill, ax0, y + padY, ax1, y1 - padY, accentWidth * 0.5f,
                    s.primaryColor, s.secondaryColor,
                    periodMs = s.periodMs,
                    hueOffset = index * hueShiftPerRow,
                )

                val textX = x0 + padX
                val textY = y + padY
                if (s.textOutline) {
                    HudFont.drawStyled(
                        module.name, textX, textY, px,
                        color = Color4b.WHITE,
                        outline = s.textOutlineColor,
                        outlineWidth = 0.6f,
                    )
                } else {
                    HudFont.draw(module.name, textX, textY, px, Color4b.WHITE)
                }

                y = y1 + rowGap
            }
        }
    }
}
