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
package net.ccbluex.liquidbounce.features.module.modules.render

import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.integration.theme.hawen.render.HawenColor
import net.ccbluex.liquidbounce.integration.theme.hawen.render.RenderUtil
import net.ccbluex.liquidbounce.integration.theme.hawen.render.Round

/**
 * Sandbox module for visually verifying the hawen render port.
 *
 * Draws a row of cards exercising every primitive in [RenderUtil] - smooth fill,
 * gradient fill, rounded outline, drop shadow and `clientStyledRect`. Toggle in-game,
 * eyeball against the hawen reference.
 *
 * Default-off; safe to leave shipped while we port the real components on top.
 */
object ModuleHawenRenderTest : ClientModule("HawenRenderTest", ModuleCategories.RENDER) {

    private val originX by float("OriginX", 40f, 0f..400f)
    private val originY by float("OriginY", 40f, 0f..400f)
    private val cardWidth by float("CardWidth", 120f, 40f..400f)
    private val cardHeight by float("CardHeight", 60f, 20f..200f)
    private val gap by float("Gap", 16f, 0f..64f)
    private val radius by float("Radius", 8f, 0f..32f)

    @Suppress("unused")
    private val renderHandler = handler<OverlayRenderEvent> { event ->
        val round = Round.of(radius)
        var x = originX
        val y = originY
        val w = cardWidth
        val h = cardHeight

        // 1. Solid smooth rounded fill (cyan).
        RenderUtil.Rounded.smooth(
            event.context,
            x, y, w, h,
            HawenColor.pack(60, 180, 220, 255),
            round,
        )
        x += w + gap

        // 2. Vertical 2-color gradient (purple -> orange).
        RenderUtil.Rounded.smooth(
            event.context,
            x, y, w, h,
            HawenColor.pack(140, 80, 220, 255),
            HawenColor.pack(255, 140, 60, 255),
            round,
        )
        x += w + gap

        // 3. Outlined card on transparent fill - tests roundedOutline.
        RenderUtil.Rounded.roundedOutline(
            event.context,
            x, y, w, h,
            2f,
            HawenColor.pack(255, 255, 255, 255),
            round,
        )
        x += w + gap

        // 4. Drop shadow under a small filled card (tests Shadow.drawShadow + offset/value).
        RenderUtil.Shadow.drawShadow(
            event.context,
            x, y, w, h, 8f, 0.6f,
            HawenColor.pack(0, 0, 0, 255),
        )
        RenderUtil.Rounded.smooth(
            event.context,
            x, y, w, h,
            HawenColor.pack(40, 40, 48, 255),
            round,
        )
        x += w + gap

        // 5. clientStyledRect - the standard hawen panel look.
        RenderUtil.clientStyledRect(event.context, x, y, w, h, alpha = 1f, roundOf = radius)
    }
}
