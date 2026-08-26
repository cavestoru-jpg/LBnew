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
@file:Suppress("detekt:TooManyFunctions")

package net.ccbluex.liquidbounce.features.module.modules.render.hudtest

import kotlin.math.cos
import kotlin.math.sin

/**
 * The lavender glyph set of the reference: the status-bar markers, the panel header icons and the
 * two right-hand affordances.
 *
 * Every glyph is drawn as vector geometry into the caller's shape batch, normalized to a unit box
 * scaled by `size`, so a 10 px status marker and a 12 px header icon are literally the same shape.
 * Parts that have to punch a hole into a glyph paint with the opaque card color, which is what the
 * reference does as well — none of these icons has a transparent interior.
 */

/** Opaque card color, used to cut the dark details out of a filled glyph. */
private val PUNCH = HudTestTheme.argb(255, 0x0F0F0F)

/** The FPS marker: a small rocket leaning to the upper right. */
internal fun HudTestShapes.iconRocket(x: Float, y: Float, size: Float, argb: Int) {
    stroke(x + 0.30f * size, y + 0.74f * size, x + 0.74f * size, y + 0.28f * size, 0.30f * size, argb)
    disc(x + 0.74f * size, y + 0.28f * size, 0.15f * size, argb)
    roundRect(x + 0.04f * size, y + 0.60f * size, 0.30f * size, 0.30f * size, 0.10f * size, argb)
}

/** The ping marker: three bars of rising height, aligned to the baseline. */
internal fun HudTestShapes.iconBars(x: Float, y: Float, size: Float, argb: Int) {
    val barWidth = 0.22f * size
    val pitch = 0.39f * size
    val heights = floatArrayOf(0.42f, 0.70f, 1f)
    for (index in 0 until 3) {
        val height = heights[index] * size
        roundRect(x + index * pitch, y + size - height, barWidth, height, barWidth * 0.35f, argb)
    }
}

/** The third status slot's marker: a head over rounded shoulders. */
internal fun HudTestShapes.iconPerson(x: Float, y: Float, size: Float, argb: Int) {
    disc(x + 0.5f * size, y + 0.26f * size, 0.21f * size, argb)
    roundRect(x + 0.14f * size, y + 0.55f * size, 0.72f * size, 0.45f * size, 0.22f * size, argb)
}

/** The Potions header icon. */
internal fun HudTestShapes.iconHeart(x: Float, y: Float, size: Float, argb: Int) {
    disc(x + 0.29f * size, y + 0.34f * size, 0.29f * size, argb)
    disc(x + 0.71f * size, y + 0.34f * size, 0.29f * size, argb)
    triangle(
        x + 0.02f * size, y + 0.40f * size,
        x + 0.5f * size, y + 0.96f * size,
        x + 0.98f * size, y + 0.40f * size,
        argb,
    )
}

/** The Keybinds header icon: a filled key pad with its keys cut out. */
internal fun HudTestShapes.iconKeyboard(x: Float, y: Float, size: Float, argb: Int) {
    roundRect(x, y + 0.14f * size, size, 0.72f * size, 0.20f * size, argb)
    val key = 0.13f * size
    for (index in 0 until 3) {
        rect(x + (0.20f + index * 0.24f) * size, y + 0.34f * size, key, key, PUNCH)
    }
    rect(x + 0.28f * size, y + 0.58f * size, 0.44f * size, key, PUNCH)
}

/** The Cooldowns header icon. */
internal fun HudTestShapes.iconClock(x: Float, y: Float, size: Float, argb: Int) {
    val cx = x + size * 0.5f
    val cy = y + size * 0.5f
    disc(cx, cy, size * 0.5f, argb)
    stroke(cx, cy, cx, y + 0.20f * size, 0.13f * size, PUNCH)
    stroke(cx, cy, x + 0.76f * size, cy, 0.13f * size, PUNCH)
}

/** The Settings popover header icon. */
internal fun HudTestShapes.iconGear(x: Float, y: Float, size: Float, argb: Int) {
    val cx = x + size * 0.5f
    val cy = y + size * 0.5f
    for (tooth in 0 until 6) {
        val angle = Math.toRadians(tooth * 60.0)
        val dx = cos(angle).toFloat()
        val dy = sin(angle).toFloat()
        stroke(
            cx + dx * 0.20f * size, cy + dy * 0.20f * size,
            cx + dx * 0.50f * size, cy + dy * 0.50f * size,
            0.28f * size, argb,
        )
    }
    disc(cx, cy, 0.34f * size, argb)
    disc(cx, cy, 0.13f * size, PUNCH)
}

/** The Coords marker: a compass rose. */
internal fun HudTestShapes.iconCompass(x: Float, y: Float, size: Float, argb: Int) {
    val cx = x + size * 0.5f
    val cy = y + size * 0.5f
    disc(cx, cy, size * 0.5f, argb)
    polygon(
        floatArrayOf(
            cx, y + 0.16f * size,
            x + 0.68f * size, cy,
            cx, y + 0.84f * size,
            x + 0.32f * size, cy,
        ),
        PUNCH,
    )
    disc(cx, cy, 0.09f * size, argb)
}

/**
 * The "open the settings" affordance: three dots. Drawn rather than typeset, because Inter's
 * ellipsis glyph spaces its dots differently from the reference.
 */
internal fun HudTestShapes.iconEllipsis(x: Float, y: Float, width: Float, argb: Int) {
    val radius = width * 0.10f
    val pitch = (width - radius * 2f) * 0.5f
    for (index in 0 until 3) {
        disc(x + radius + index * pitch, y, radius, argb)
    }
}

/** The "close the popover" affordance. */
internal fun HudTestShapes.iconClose(x: Float, y: Float, size: Float, argb: Int) {
    val thickness = size * 0.13f
    stroke(x, y, x + size, y + size, thickness, argb)
    stroke(x + size, y, x, y + size, thickness, argb)
}
