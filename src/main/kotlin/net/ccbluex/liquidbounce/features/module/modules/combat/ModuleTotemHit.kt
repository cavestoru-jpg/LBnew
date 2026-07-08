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
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findClosestSlot
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.ccbluex.liquidbounce.utils.item.isSword
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.minecraft.client.KeyMapping
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments

/**
 * TotemHit module
 *
 * Swaps to a knockback sword in the hotbar before attacking while holding a totem.
 * Echo behavior: when not silent swapping, optionally simulate a hotbar key press and
 * held item change, then swap back after the configured delay.
 */
object ModuleTotemHit : ClientModule("TotemHit", ModuleCategories.COMBAT) {

    private val silentSwap by boolean("SilentSwap", false)
    private val inputSimulation by boolean("InputSimulation", true)
    private val swapBackDelay by int("Delay", 1, 1..20, "t")

    private var attacked = false

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (mc.isPaused || player == null) {
            return@handler
        }

        val target = event.entity as? LivingEntity ?: return@handler
        if (!isEntityAllowed(target)) {
            return@handler
        }

        if (player.mainHandItem.item != Items.TOTEM_OF_UNDYING) {
            return@handler
        }

        val swordSlot = findKnockbackSwordSlot() ?: return@handler
        val swordIndex = swordSlot.hotbarIndex ?: return@handler

        if (silentSwap) {
            // Silent swap: spoof the slot to the server, reset immediately after the hit
            SilentHotbar.selectSlotSilently(this, swordIndex, 0)
        } else {
            val previousSlot = player.inventory.selectedSlot
            player.inventory.selectedSlot = swordIndex

            if (inputSimulation) {
                simulateHotbarKey(swordIndex)
            }

            // If the swap back delay is 1 tick, revert immediately (same as Echo's minimum delay)
            if (swapBackDelay <= 1) {
                if (inputSimulation) {
                    simulateHotbarKey(previousSlot)
                }
                player.inventory.selectedSlot = previousSlot
            }
        }

        attacked = true
    }

    private fun findKnockbackSwordSlot(): HotbarItemSlot? {
        return Slots.Hotbar.findClosestSlot { stack ->
            stack.isSword && stack.getEnchantment(Enchantments.KNOCKBACK) > 0
        }
    }

    private fun isEntityAllowed(entity: LivingEntity): Boolean {
        return entity.isAlive && !entity.isInvulnerable
    }

    /**
     * Simulates a hotbar key press by sending a held item change packet and ticking the
     * key binding, matching Echo's SwapStateManager input simulation behavior.
     */
    private fun simulateHotbarKey(slot: Int) {
        player.connection.sendHeldItemChange(slot)
        KeyMapping.setAll()
        KeyMapping.click(mc.options.keyHotbarSlots[slot].key)
    }

    override fun onEnabled() {
        attacked = false
    }

    override fun onDisabled() {
        attacked = false
        SilentHotbar.resetSlot(this)
    }
}
