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
package net.ccbluex.liquidbounce.integration.theme.hawen.render

import net.ccbluex.liquidbounce.render.drawHawenRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Top-level facade matching hawen `RenderUtil`. Lets ports of hawen HUD components keep
 * their original call sites: `RenderUtil.Rounded.smooth(...)`, `Shadow.drawShadow(...)`,
 * etc.
 *
 * Now submits through GuiGraphicsExtractor instead of raw GL.
 */
object RenderUtil {

    object Rounded {

        /**
         * Hawen `Rounded.smooth` — single-color fill with per-corner radii.
         */
        fun smooth(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            color: Int,
            round: Round,
        ) {
            if (width <= 0f || height <= 0f) return

            context.drawHawenRoundedRect(
                x, y, x + width, y + height,
                round.RT, round.RB, round.LT, round.LB,
                Color4b(color),
            )
        }

        /**
         * Hawen `Rounded.smooth` — 2-color vertical gradient (top/bottom).
         * TODO: Implement gradient support — for now just uses color1.
         */
        @Suppress("UnusedParameter")
        fun smooth(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            color: Int,
            color2: Int,
            round: Round,
        ) {
            // Gradient not yet supported — fallback to single color
            smooth(context, x, y, width, height, color, round)
        }

        /**
         * Hawen `Rounded.smooth` — 4-color gradient.
         * TODO: Implement 4-color gradient support — for now just uses color1.
         */
        @Suppress("UnusedParameter")
        fun smooth(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            color1: Int,
            color2: Int,
            color3: Int,
            color4: Int,
            round: Round,
        ) {
            // 4-color gradient not yet supported — fallback to single color
            smooth(context, x, y, width, height, color1, round)
        }

        /**
         * Hawen `Rounded.roundedOutline` — outline only.
         * TODO: Implement outline support — for now draws a filled rect.
         */
        @Suppress("UnusedParameter")
        fun roundedOutline(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            outline: Float,
            color: Int,
            round: Round,
        ) {
            // Outline not yet supported — draw filled rect as placeholder
            smooth(context, x, y, width, height, color, round)
        }

        @Suppress("UnusedParameter")
        fun roundedOutline(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            outline: Float,
            color: Int,
            color2: Int,
            round: Round,
        ) {
            roundedOutline(context, x, y, width, height, outline, color, round)
        }

        /**
         * Hawen `Rounded.roundedOutline` — 4-color gradient outline.
         * TODO: Implement 4-color outline support — for now just uses color1.
         */
        @Suppress("LongParameterList", "UnusedParameter")
        fun roundedOutline(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            outline: Float,
            color1: Int,
            color2: Int,
            color3: Int,
            color4: Int,
            round: Round,
        ) {
            roundedOutline(context, x, y, width, height, outline, color1, round)
        }
    }

    object Shadow {

        /**
         * Hawen `Shadow.drawShadow` — drop shadow under a rect.
         * TODO: Implement shadow support — for now draws nothing.
         */
        @Suppress("LongParameterList", "UNUSED_PARAMETER")
        fun drawShadow(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            radius: Float,
            alpha: Float,
            color1: Int,
            color2: Int,
            color3: Int,
            color4: Int,
            round: Round,
        ) {
            // Shadow not yet supported — no-op
        }

        fun drawShadow(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            radius: Float,
            color: Int,
        ) {
            drawShadow(context, x, y, width, height, radius, 1f, color, color, color, color, Round.of(radius))
        }

        fun drawShadow(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            radius: Float,
            alpha: Float,
            color: Int,
        ) {
            drawShadow(context, x, y, width, height, radius, alpha, color, color, color, color, Round.of(radius))
        }

        fun drawShadow(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            radius: Float,
            color: Int,
            round: Round,
        ) {
            drawShadow(context, x, y, width, height, radius, 1f, color, color, color, color, round)
        }

        fun drawShadow(
            context: GuiGraphicsExtractor,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            radius: Float,
            alpha: Float,
            color: Int,
            round: Round,
        ) {
            drawShadow(context, x, y, width, height, radius, alpha, color, color, color, color, round)
        }
    }

    /**
     * Hawen `clientStyledRect`: dark fill + 1px outline. Matches the visual style used
     * by hawen panels.
     */
    fun clientStyledRect(
        context: GuiGraphicsExtractor,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        alpha: Float = 1f,
        roundOf: Float = 5f,
    ) {
        val round = Round.of(roundOf)
        Rounded.smooth(
            context, x, y, width, height,
            HawenColor.replAlpha(HawenColor.shade(0), alpha * 0.4f), round
        )
        Rounded.roundedOutline(
            context, x, y, width, height, 1f,
            HawenColor.replAlpha(HawenColor.shade(12), alpha), round.sub(0.5f)
        )
    }
}
