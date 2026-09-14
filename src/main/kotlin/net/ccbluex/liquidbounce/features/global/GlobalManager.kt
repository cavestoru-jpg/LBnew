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
package net.ccbluex.liquidbounce.features.global

import net.ccbluex.liquidbounce.config.types.Config
import net.ccbluex.liquidbounce.features.blink.BlinkManager
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.modules.combat.totem.SwapJitter
import net.ccbluex.liquidbounce.features.module.modules.combat.totem.SwapQuiet
import net.ccbluex.liquidbounce.features.module.modules.combat.totem.TotemStaging
import net.ccbluex.liquidbounce.integration.backend.browser.GlobalBrowserSettings
import net.ccbluex.liquidbounce.lang.LanguageManager
import net.ccbluex.liquidbounce.utils.inventory.HandSwapGate

/**
 * Global Manager
 *
 * Holds settings that apply across the whole client.
 */
object GlobalManager : Config("Settings") {

    init {
        tree(LanguageManager)
        tree(CommandManager.GlobalSettings)
        tree(GlobalSettingsTarget)
        tree(BlinkManager)
        tree(HandSwapGate)
        tree(TotemStaging)
        tree(SwapQuiet)
        tree(SwapJitter)
        tree(GlobalSettingsAutoTranslate)
        tree(GlobalBrowserSettings)
        tree(GlobalSettingsClientChat)
        tree(GlobalSettingsRichPresence)
    }

}
