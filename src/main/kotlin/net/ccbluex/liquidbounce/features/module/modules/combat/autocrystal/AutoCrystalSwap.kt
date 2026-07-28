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
package net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal

import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items

// ── Swap ─────────────────────────────────────────────────────────────────

/**
 * Silent hotbar swap: moves the client slot and lets the vanilla tracker send the
 * ServerboundSetCarriedItemPacket — only when it differs from what the server was last
 * told, so a duplicate held-item-change can never go out (Grim BadPacketsA).
 */
internal fun ModuleAutoCrystal.silentSwap(slot: Int) {
    player.inventory.selectedSlot = slot
    interaction.ensureHasSentCarriedItem()
}

internal fun ModuleAutoCrystal.getCrystalHand(): InteractionHand? {
    if (player.offhandItem.`is`(Items.END_CRYSTAL)) return InteractionHand.OFF_HAND
    if (player.mainHandItem.`is`(Items.END_CRYSTAL)) return InteractionHand.MAIN_HAND
    return null
}

internal fun ModuleAutoCrystal.findHotbarSlot(item: Item): Int {
    for (i in 0..<9) {
        if (player.inventory.getItem(i).item == item) {
            return i
        }
    }
    return -1
}
