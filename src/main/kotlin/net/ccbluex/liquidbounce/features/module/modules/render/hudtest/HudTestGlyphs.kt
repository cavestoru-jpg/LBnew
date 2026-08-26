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

import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.features.module.modules.render.lerpArgb
import kotlin.math.cos
import kotlin.math.sin

/**
 * The interactive and per-entry glyphs: the media transport buttons, the settings toggle, the
 * per-category module marker of the keybind rows and the notification severity marker.
 *
 * The module marker deserves a note: the client has no per-module icon asset, so the reference's
 * unique little pictogram per module cannot be reproduced literally. The next best thing that
 * still carries information is one glyph per module category, which is what these draw.
 */

/** Media transport: skip to the previous track. */
internal fun HudTestShapes.glyphPrevious(x: Float, y: Float, size: Float, argb: Int) {
    rect(x, y + 0.06f * size, 0.16f * size, 0.88f * size, argb)
    triangle(x + size, y, x + 0.26f * size, y + 0.5f * size, x + size, y + size, argb)
}

/** Media transport: skip to the next track. */
internal fun HudTestShapes.glyphNext(x: Float, y: Float, size: Float, argb: Int) {
    rect(x + 0.84f * size, y + 0.06f * size, 0.16f * size, 0.88f * size, argb)
    triangle(x, y, x, y + size, x + 0.74f * size, y + 0.5f * size, argb)
}

/** Media transport: resume playback. */
internal fun HudTestShapes.glyphPlay(x: Float, y: Float, size: Float, argb: Int) {
    triangle(x + 0.08f * size, y, x + 0.08f * size, y + size, x + 0.92f * size, y + 0.5f * size, argb)
}

/** Media transport: pause playback. */
internal fun HudTestShapes.glyphPause(x: Float, y: Float, size: Float, argb: Int) {
    val barWidth = 0.30f * size
    roundRect(x + 0.06f * size, y, barWidth, size, barWidth * 0.25f, argb)
    roundRect(x + 0.64f * size, y, barWidth, size, barWidth * 0.25f, argb)
}

/**
 * The settings row toggle: a 21x12 pill with a white knob. [knob] is the animated position,
 * `0` fully off and `1` fully on, and it drives both the knob travel and the track color.
 */
@Suppress("LongParameterList")
internal fun HudTestShapes.glyphToggle(x: Float, y: Float, width: Float, height: Float, knob: Float) {
    val eased = knob.coerceIn(0f, 1f)
    val track = lerpArgb(HudTestTheme.TOGGLE_OFF, HudTestTheme.ACCENT, eased)
    roundRect(x, y, width, height, height * 0.5f, track)

    val inset = 1f
    val knobRadius = (height - inset * 2f) * 0.5f
    val travel = width - inset * 2f - knobRadius * 2f
    disc(x + inset + knobRadius + travel * eased, y + height * 0.5f, knobRadius, HudTestTheme.WHITE)
}

/** The marker of a keybind row, chosen by the module's category. */
internal fun HudTestShapes.glyphCategory(category: ModuleCategory, x: Float, y: Float, size: Float, argb: Int) {
    when (category) {
        ModuleCategories.COMBAT -> glyphSword(x, y, size, argb)
        ModuleCategories.MOVEMENT -> glyphChevrons(x, y, size, argb)
        ModuleCategories.PLAYER -> iconPerson(x, y, size, argb)
        ModuleCategories.RENDER -> glyphEye(x, y, size, argb)
        ModuleCategories.WORLD -> glyphCube(x, y, size, argb)
        ModuleCategories.EXPLOIT -> glyphBolt(x, y, size, argb)
        ModuleCategories.FUN -> glyphStar(x, y, size, argb)
        else -> iconEllipsis(x, y + size * 0.5f, size, argb)
    }
}

/** Combat: a blade with a crossguard. */
private fun HudTestShapes.glyphSword(x: Float, y: Float, size: Float, argb: Int) {
    stroke(x + 0.22f * size, y + 0.78f * size, x + 0.86f * size, y + 0.14f * size, 0.24f * size, argb)
    stroke(x + 0.08f * size, y + 0.60f * size, x + 0.42f * size, y + 0.94f * size, 0.18f * size, argb)
}

/** Movement: two stacked chevrons pointing up. */
private fun HudTestShapes.glyphChevrons(x: Float, y: Float, size: Float, argb: Int) {
    for (index in 0 until 2) {
        val top = y + (0.10f + index * 0.42f) * size
        stroke(x + 0.10f * size, top + 0.30f * size, x + 0.5f * size, top, 0.18f * size, argb)
        stroke(x + 0.5f * size, top, x + 0.90f * size, top + 0.30f * size, 0.18f * size, argb)
    }
}

/** Render: an eye. */
private fun HudTestShapes.glyphEye(x: Float, y: Float, size: Float, argb: Int) {
    polygon(
        floatArrayOf(
            x, y + 0.5f * size,
            x + 0.5f * size, y + 0.16f * size,
            x + size, y + 0.5f * size,
            x + 0.5f * size, y + 0.84f * size,
        ),
        argb,
    )
    disc(x + 0.5f * size, y + 0.5f * size, 0.19f * size, HudTestTheme.argb(255, 0x0F0F0F))
}

/** World: a block seen from the front-top. */
private fun HudTestShapes.glyphCube(x: Float, y: Float, size: Float, argb: Int) {
    roundRect(x + 0.08f * size, y + 0.08f * size, 0.84f * size, 0.84f * size, 0.16f * size, argb)
    rect(x + 0.08f * size, y + 0.44f * size, 0.84f * size, 0.10f * size, HudTestTheme.argb(255, 0x0F0F0F))
}

/** Exploit: a lightning bolt, built from two triangles so the fan stays well behaved. */
private fun HudTestShapes.glyphBolt(x: Float, y: Float, size: Float, argb: Int) {
    triangle(
        x + 0.66f * size, y + 0.02f * size,
        x + 0.16f * size, y + 0.58f * size,
        x + 0.58f * size, y + 0.50f * size,
        argb,
    )
    triangle(
        x + 0.42f * size, y + 0.50f * size,
        x + 0.84f * size, y + 0.42f * size,
        x + 0.34f * size, y + 0.98f * size,
        argb,
    )
}

/** Fun: a five-pointed star. */
private fun HudTestShapes.glyphStar(x: Float, y: Float, size: Float, argb: Int) {
    val cx = x + size * 0.5f
    val cy = y + size * 0.52f
    val points = FloatArray(20)
    for (index in 0 until 10) {
        val radius = if (index % 2 == 0) size * 0.5f else size * 0.22f
        val angle = Math.toRadians(-90.0 + index * 36.0)
        points[index * 2] = cx + radius * cos(angle).toFloat()
        points[index * 2 + 1] = cy + radius * sin(angle).toFloat()
    }
    polygon(points, argb)
}

/** The notification well marker, chosen by the event's severity. */
internal fun HudTestShapes.glyphSeverity(
    severity: NotificationEvent.Severity,
    x: Float,
    y: Float,
    size: Float,
    argb: Int,
) {
    when (severity) {
        NotificationEvent.Severity.SUCCESS, NotificationEvent.Severity.ENABLED -> {
            stroke(x + 0.06f * size, y + 0.52f * size, x + 0.38f * size, y + 0.84f * size, 0.18f * size, argb)
            stroke(x + 0.38f * size, y + 0.84f * size, x + 0.94f * size, y + 0.18f * size, 0.18f * size, argb)
        }
        NotificationEvent.Severity.ERROR -> iconClose(x + 0.08f * size, y + 0.08f * size, 0.84f * size, argb)
        NotificationEvent.Severity.DISABLED -> rect(x, y + 0.44f * size, size, 0.14f * size, argb)
        NotificationEvent.Severity.INFO -> {
            disc(x + 0.5f * size, y + 0.14f * size, 0.11f * size, argb)
            roundRect(x + 0.39f * size, y + 0.36f * size, 0.22f * size, 0.5f * size, 0.11f * size, argb)
        }
    }
}
