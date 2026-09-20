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

import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.BrowserReadyEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.SpaceSeperatedNamesChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.HideAppearance.isDestructed
import net.ccbluex.liquidbounce.features.misc.HideAppearance.isHidingNow
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud.themes
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserSettings
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.impl.CustomOverlay
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.integration.theme.component.HudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.arraylist.ArrayListComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.minimap.MinimapHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.targethud.TargetHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.watermark.WatermarkHudComponent
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen

/**
 * Module HUD
 *
 * The client in-game dashboard, and the SINGLE entry point for every HUD look this fork ships.
 *
 * The themes used to be separate modules (`HellhitHud`, `Hud2`, `HudTest`) that could all be on
 * at once — which is exactly what happened, and two arraylists then drew over each other. They
 * are now driven from [theme] here: switching it enables the one that was picked and disables
 * the rest, so at most one HUD can ever be on screen.
 *
 * The legacy browser (JCEF) HUD is deliberately NOT an option any more. Its overlay is never
 * opened; the plumbing stays only because the theme/interop layer still references it.
 */

object ModuleHud : ClientModule("HUD", ModuleCategories.RENDER, state = true, hide = true) {

    /** The HUD looks this client can draw. One at a time, always. */
    @Suppress("unused")
    enum class Theme(override val tag: String) : Tagged {
        MURSULTAN("Mursultan"),
        HELLHIT("Hellhit"),
        GLASS("Glass"),

        /** The stock LiquidBounce look: the native Watermark / ArrayList / TargetHUD / Minimap. */
        LIQUIDBOUNCE("LiquidBounce"),
        NONE("None"),
    }

    private val theme by enumChoice("Theme", Theme.MURSULTAN).onChanged { applyTheme(it) }

    /** The Mursultan theme's own settings (watermark, coords, module list, binds, scale). */
    private val mursultan = tree(MursultanHud(this))

    val usesMursultanTheme: Boolean
        get() = running && theme == Theme.MURSULTAN && mursultan.enabled

    /**
     * Makes the world match [selected]: exactly one theme module on, the others off.
     *
     * **Never call this from an object initializer.** It touches sibling module objects (which
     * would have to be class-initialized mid-way through this one's own initialization) and, in
     * the first cut, [overlay] — a field declared further down this file, so it was still null.
     * That threw inside the static initializer and every later access to this object died with
     * `NoClassDefFoundError`, taking the whole client down at `ThemeManager.load`.
     *
     * Writes only what differs, so the per-tick enforcement below is free.
     */
    private fun applyTheme(selected: Theme) {
        val wantHellhit = selected == Theme.HELLHIT
        val wantGlass = selected == Theme.GLASS
        if (ModuleHellhitHud.enabled != wantHellhit) ModuleHellhitHud.enabled = wantHellhit
        if (ModuleHud2.enabled != wantGlass) ModuleHud2.enabled = wantGlass

        // The stock look is not only the browser overlay: Watermark, ArrayList, TargetHUD and
        // Minecraft's Minimap are NATIVE components mounted under [components] and draw on their
        // own. Leaving them on is what put the rainbow TargetHUD and a second arraylist on top of
        // every other theme (reported 2026-09-20). They follow the theme like everything else.
        val wantStock = selected == Theme.LIQUIDBOUNCE
        for (component in components.inner) {
            if (component is HudComponent && component.enabled != wantStock) {
                component.enabled = wantStock
            }
        }

        // ...and they leave the GUI with it. Showing Watermark / TabGui / ArrayList / Notifications
        // / Hotbar / Scoreboard with all their alignment trees under a theme that force-disables
        // them every tick is pure noise: the switches flip straight back. `notAnOption` is the
        // config system's own way to take a setting out of the GUI without touching what it
        // stores, so the whole tree comes back intact the moment the stock theme is picked.
        components.notAnOption(!wantStock)
    }

    /**
     * Keeps the theme modules in step with [theme] at runtime.
     *
     * The change hook alone is not enough: it does not fire when a loaded config already equals
     * the default, and nothing stops another GUI from toggling a theme module directly. This is
     * two comparisons per tick and writes only on a real mismatch.
     */
    @Suppress("unused")
    private val themeEnforcer = handler<GameTickEvent> {
        applyTheme(theme)
    }

    override val running
        get() = this.enabled && !isDestructed
    override val baseKey: String
        get() = "${ConfigSystem.KEY_PREFIX}.module.hud"

    private val isVisible: Boolean
        get() = !isHidingNow && inGame

    private var overlay = CustomOverlay(
        screenType = CustomScreenType.HUD,
        browserSettings = BrowserSettings(60, ::reopen)
    )

    init {
        tree(Blur)
    }

    object Blur : ToggleableValueGroup(ModuleHud, "Blur", enabled = true) {
        /**
         * The range in which the blending from not-blurred to blurred occurs.
         */
        val alphaBlendRange by floatRange("AlphaBlendRange", 0.0F..0.75F, 0.0F..1.0F)
    }

    @Suppress("unused")
    private val spaceSeperatedNames by boolean("SpaceSeperatedNames", true).onChange { state ->
        EventManager.callEvent(SpaceSeperatedNamesChangeEvent(state))
        state
    }

    val isBlurEffectActive
        get() = Blur.enabled && !(mc.options.hideGui && mc.screen == null)

    val themes = tree(ValueGroup("Themes"))

    val components = tree(ValueGroup("AdditionalComponents")).apply {
        tree(MinimapHudComponent)
        tree(WatermarkHudComponent)
        tree(ArrayListComponent)
        tree(TargetHudComponent)
    }

    /**
     * Updates [themes] content
     */
    fun updateThemes() {
        // filterIsInstance then forEach to prevent ConcurrentModificationException
        themes.inner.filterIsInstance<ValueGroup>().forEach {
            themes.drop(it)
        }
        for (theme in ThemeManager.themes) {
            themes.tree(theme.settings)
        }
        themes.walkInit()
        themes.walkKeyPath()
    }

    override fun onEnabled() {
        if (isHidingNow) {
            chat(markAsError(message("hidingAppearance")))
        }
        // No overlay.open(): the browser HUD is not a theme any more.
        applyTheme(theme)
        overlay.close()
    }

    override fun onDisabled() {
        overlay.close()
        // the HUD is off as a whole - no theme module may keep drawing
        applyTheme(Theme.NONE)
    }

    @Suppress("unused")
    private val browserReadyHandler = handler<BrowserReadyEvent> { event ->
        tree(overlay.browserSettings)
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent> { event ->
        // Close the tab when the HUD is not running, is hiding now, or the player is not in-game
        if (!enabled || !isVisible) {
            overlay.close()
            return@handler
        }

        // The browser HUD is disabled outright - keep its overlay down whatever the screen is.
        overlay.close()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        overlay.close()
    }

    /** Kept for the browser-settings callback; the overlay is never reopened. */
    fun reopen() {
        overlay.close()
    }

}
