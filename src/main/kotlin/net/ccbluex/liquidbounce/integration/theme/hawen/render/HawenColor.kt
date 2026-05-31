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

/**
 * Subset of hawen `ColorUtil` covering only what the render layer touches. The HUD
 * components themselves can keep using LB's `Color4b` - this exists so the render
 * helpers stay binary-identical to hawen's int-ARGB color arithmetic.
 */
@Suppress("TooManyFunctions")
object HawenColor {

    /** ARGB int packed as 0xAARRGGBB. */
    fun pack(r: Int, g: Int, b: Int, a: Int): Int =
        (a.coerceIn(0, 255) shl 24) or
            (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or
            b.coerceIn(0, 255)

    fun pack(r: Int, g: Int, b: Int): Int = pack(r, g, b, 255)

    /** Hawen `ColorUtil.getColor(brightness)`: opaque grey with R=G=B=brightness. */
    fun shade(brightness: Int): Int = pack(brightness, brightness, brightness)

    /** Hawen `ColorUtil.getColor(brightness, int alpha)`. */
    fun shade(brightness: Int, alpha: Int): Int = pack(brightness, brightness, brightness, alpha)

    /** Hawen `ColorUtil.getColor(brightness, float alpha)`. */
    fun shade(brightness: Int, alpha: Float): Int =
        pack(brightness, brightness, brightness, (alpha * 255f).toInt().coerceIn(0, 255))

    /** Replace alpha (0-255). */
    fun replAlpha(color: Int, alpha: Int): Int =
        pack(red(color), green(color), blue(color), alpha)

    /** Replace alpha (0..1). */
    fun replAlpha(color: Int, alpha: Float): Int =
        pack(red(color), green(color), blue(color), (alpha * 255f).toInt().coerceIn(0, 255))

    /** Hawen `multAlpha`: multiply existing alpha by `percent01`. */
    fun multAlpha(color: Int, percent01: Float): Int =
        pack(red(color), green(color), blue(color), (alpha(color) * percent01).toInt().coerceIn(0, 255))

    fun alpha(color: Int): Int = (color ushr 24) and 0xFF
    fun red(color: Int): Int = (color ushr 16) and 0xFF
    fun green(color: Int): Int = (color ushr 8) and 0xFF
    fun blue(color: Int): Int = color and 0xFF

    /** RGBA 0..1 floats laid out as `[r, g, b, a]` for shader uniform upload. */
    fun rgba(color: Int): FloatArray = floatArrayOf(
        red(color) / 255f,
        green(color) / 255f,
        blue(color) / 255f,
        alpha(color) / 255f,
    )
}
