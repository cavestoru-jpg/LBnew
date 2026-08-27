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
package net.ccbluex.liquidbounce.features.module.modules.render.clickgui.systemdlc.shell

import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.modules.render.systemdlc.SystemDlcTheme
import net.ccbluex.liquidbounce.render.gui.systemdlc.SystemDraw
import net.ccbluex.liquidbounce.render.gui.systemdlc.TextAlign
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The module-list content pane — the SystemDLC `client/gui/widget/ContentArea.java` role.
 *
 * ## STUB (C6): this cluster ships the SHELL only
 * The C7 cluster fills this body with the real scrollable `ContentArea` + `ModuleRow` grid. Here it is
 * an empty scrollable content area that shows the retargeted category's module count (and how many are
 * enabled), so the shell — sidebar selection driving the NavBar, TopBar title morph, the open/close
 * transform — is fully exercisable end-to-end without the row grid existing yet.
 *
 * C7 keeps this class's [Page] contract and the [show] retarget entry point; it replaces the [render]
 * body (and adds real scroll bookkeeping keyed via [SystemGuiState.scrollByKey], seeded here by [key]).
 */
class ModulesPage : Page() {

    /** Retitled per category by the host; the TopBar reads it. "All" for the null-category tab. */
    override var title: String = ALL_TITLE

    /** The modules to display, set by the host via [show]. */
    var modules: List<ClientModule> = emptyList()
        private set

    /** Stable scroll key for this view (category tag or "all"); C7 persists scroll under it. */
    var key: String = "all"
        private set

    /**
     * Host call: retarget this page to [title] / [modules] with a stable scroll [key]. A no-op when the
     * key is unchanged, so the intro is not replayed on an unrelated frame.
     */
    fun show(title: String, key: String, modules: List<ClientModule>) {
        this.title = title
        this.key = key
        this.modules = modules
    }

    override fun render(ctx: GuiGraphicsExtractor, mouseX: Float, mouseY: Float, alpha: Float) {
        SystemDraw.scissor(ctx, contentX, contentY, contentWidth, contentHeight) {
            val cx = contentX + contentWidth / 2f
            val cy = contentY + contentHeight / 2f
            val total = modules.size
            val enabled = modules.count { it.enabled }

            val headline = if (total == 0) "No modules in $title" else "$title — $total modules"
            SystemDraw.text(
                ctx, headline, cx, cy - COUNT_SIZE, COUNT_SIZE,
                SystemDraw.withAlpha(SystemDlcTheme.primary(), alpha), align = TextAlign.CENTER,
            )
            if (total > 0) {
                SystemDraw.text(
                    ctx, "$enabled enabled  •  module grid coming soon", cx, cy + LINE_GAP, HINT_SIZE,
                    SystemDraw.withAlpha(SystemDlcTheme.mutedFg(), alpha), align = TextAlign.CENTER,
                )
            }
        }
    }

    /** Consume the wheel so an empty pane does not scroll the page behind it (C7 wires real scroll). */
    override fun mouseScrolled(mouseX: Float, mouseY: Float, amount: Double): Boolean = true

    private companion object {
        const val ALL_TITLE = "All"
        const val COUNT_SIZE = 15f
        const val HINT_SIZE = 12f
        const val LINE_GAP = 6f
    }
}
