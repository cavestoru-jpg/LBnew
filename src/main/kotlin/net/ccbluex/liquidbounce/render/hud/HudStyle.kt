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

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * A reusable group of effect/style settings: background fill mode, colors, animation speed, rounding and
 * text outline. Embed it in any HUD component via `tree(HudStyle(...))` for per-component effects, and
 * the [net.ccbluex.liquidbounce.features.module.modules.render.ModuleHudTheme] module holds one as the
 * shared default. Components pick which to use via a "UseGlobalTheme" toggle.
 */
class HudStyle(name: String = "Effect") : ValueGroup(name) {

    val fill by enumChoice("Fill", HudFillMode.SWEEP)

    val primaryColor by color("Primary", Color4b(40, 70, 150, 255))
    val secondaryColor by color("Secondary", Color4b(150, 200, 255, 255))
    val accentColor by color("Accent", Color4b(90, 150, 255, 255))
    val backgroundColor by color("Background", Color4b(20, 22, 30, 160))
    val borderColor by color("Border", Color4b(255, 255, 255, 30))

    val radius by float("Radius", 4f, 0f..16f)
    val textOutline by boolean("TextOutline", true)
    val textOutlineColor by color("OutlineColor", Color4b(0, 0, 0, 150))

    /** 0.25..4× animation speed; 1× ≈ a full cycle every 6 s. */
    private val speed by float("Speed", 1f, 0.25f..4f)

    /** Animation period in ms derived from [speed]. */
    val periodMs: Long
        get() = (6_000f / speed).toLong().coerceAtLeast(200L)
}
