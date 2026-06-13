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

import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.hud.HudStyle

/**
 * Global HUD theme — the shared default look (fill mode, colors, speed, rounding, outline) for native HUD
 * components. Components that have "UseGlobalTheme" enabled read [style] from here; turning it off lets a
 * component override the theme with its own effect settings.
 *
 * It's a standalone module purely as a configuration home (hidden from the ArrayList); its [style] values
 * apply regardless of the module's enabled state.
 */
object ModuleHudTheme : ClientModule("HudTheme", ModuleCategories.RENDER, state = true, hide = true) {
    val style = tree(HudStyle("Theme"))
}
