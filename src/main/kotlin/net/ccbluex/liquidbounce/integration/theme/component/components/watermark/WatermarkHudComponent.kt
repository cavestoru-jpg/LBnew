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

package net.ccbluex.liquidbounce.integration.theme.component.components.watermark

import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.HideAppearance
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHudTheme
import net.ccbluex.liquidbounce.integration.theme.component.components.NativeHudComponent
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.font.hud.HudFont
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.hud.HudLogo
import net.ccbluex.liquidbounce.render.hud.HudStyle
import net.ccbluex.liquidbounce.utils.render.Alignment

/**
 * Native, browser-free watermark — a rounded translucent panel + the LiquidBounce logo + client name,
 * drawn through the crisp native [HudFont] and styled by its [HudStyle] (own, or the global
 * [ModuleHudTheme]). No MCEF/JCEF, no CometRenderer, not LB's blurry core font.
 */
object WatermarkHudComponent : NativeHudComponent("Watermark", true, Alignment(
    horizontalAlignment = Alignment.ScreenAxisX.LEFT,
    horizontalOffset = 7,
    verticalAlignment = Alignment.ScreenAxisY.TOP,
    verticalOffset = 7,
)) {

    private const val TITLE = "LiquidBounce"

    private val fontSize by float("FontSize", 9f, 6f..20f)
    private val useGlobalTheme by boolean("UseGlobalTheme", false)
    private val ownStyle = tree(HudStyle("Effect"))

    private val style get() = if (useGlobalTheme) ModuleHudTheme.style else ownStyle

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val renderHandler = handler<OverlayRenderEvent> { event ->
        if (HideAppearance.isHidingNow) {
            return@handler
        }

        val s = style
        val px = fontSize
        val textWidth = HudFont.width(TITLE, px)
        val textHeight = HudFont.lineHeight(px)

        val padX = 5f
        val padY = 3f
        val gap = 4f
        val logoSize = textHeight // square logo matched to the text height

        val width = padX + logoSize + gap + textWidth + padX
        val height = textHeight + padY * 2f
        val box = alignment.getBounds(width, height)

        with(event.context) {
            drawRoundedRect(
                box.xMin, box.yMin, box.xMax, box.yMax,
                s.radius,
                fillColor = s.backgroundColor,
                outlineColor = s.borderColor,
                outlineWidth = 1f,
            )

            // LiquidBounce logo in place of the old accent bar.
            HudLogo.draw(box.xMin + padX, box.yMin + padY, logoSize)

            val textX = box.xMin + padX + logoSize + gap
            val textY = box.yMin + padY
            if (s.textOutline) {
                HudFont.drawStyled(
                    TITLE, textX, textY, px,
                    color = Color4b.WHITE,
                    outline = s.textOutlineColor,
                    outlineWidth = 0.6f,
                )
            } else {
                HudFont.draw(TITLE, textX, textY, px, Color4b.WHITE)
            }
        }
    }
}
