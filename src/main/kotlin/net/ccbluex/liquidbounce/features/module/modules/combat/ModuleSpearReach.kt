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
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.combat.SpearUtils
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.findSpearSlotWithoutLunge
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.getSpearCrosshairTarget
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.isHoldingSpear
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.isSpearSwapFullyCooled
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * SpearReach module
 *
 * Swaps to a spear (without Lunge) for increased attack reach.
 * Ported from Echo client.
 */
object ModuleSpearReach : ClientModule("SpearReach", ModuleCategories.COMBAT) {

    private val paperSupport by boolean("PaperSupport", true)
    private val silent by boolean("Silent", true)
    private val switchDelay by int("SwitchDelay", 1, 0..20, "ticks")
    private val allowedItem by item("AllowedItem", Items.AIR)

    private var shouldSwitchBack = false
    private var switchBackTick = -1
    private var originalSlot = -1

    val isSwapActive: Boolean
        get() = shouldSwitchBack

    private fun isHoldingAllowed(): Boolean {
        val player = player ?: return false
        if (allowedItem == Items.AIR) return true
        val mainHand = player.mainHandItem
        return if (mainHand.isEmpty) allowedItem == Items.AIR else mainHand.item == allowedItem
    }

    private fun getSwapReadyCrosshairTarget(partialTick: Float = 0f): net.minecraft.world.entity.LivingEntity? {
        val player = player ?: return null

        if (player.isHoldingSpear()) return null
        if (!isHoldingAllowed()) return null

        val target = getSpearCrosshairTarget(partialTick = partialTick) ?: return null

        val spearSlot = findSpearSlotWithoutLunge()
        if (spearSlot == -1) return null

        if (paperSupport) {
            val spearStack = player.inventory.getItem(spearSlot)
            if (!isSpearSwapFullyCooled(player, spearStack, partialTick)) return null
        } else if (player.getAttackStrengthScale(partialTick) < 1.0f) {
            return null
        }

        return target
    }

    /**
     * Echo's EventStartAttack: perform the swap exactly when the player attacks, then let the
     * vanilla attack go out with the spear slot selected.
     */
    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = 1001) { event ->
        if (shouldSwitchBack) return@handler

        val target = getSwapReadyCrosshairTarget() ?: return@handler
        val spearSlot = findSpearSlotWithoutLunge()
        if (spearSlot == -1) return@handler

        val currentSlot = player.inventory.selectedSlot
        if (currentSlot == spearSlot) return@handler

        if (silent) {
            SilentHotbar.selectSlotSilently(this, spearSlot, switchDelay + 1)
        } else {
            player.inventory.selectedSlot = spearSlot
        }

        originalSlot = currentSlot
        shouldSwitchBack = true
        switchBackTick = player.tickCount + switchDelay
    }

    @Suppress("unused")
    private val swingHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.OUTGOING) return@handler
        val packet = event.packet
        if (packet is ServerboundSwingPacket) {
            SpearUtils.onPlayerSwing(player)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> { _ ->
        if (!shouldSwitchBack) return@handler
        if (player.tickCount < switchBackTick) return@handler

        if (silent) {
            SilentHotbar.resetSlot(this)
        } else if (originalSlot != -1) {
            player.inventory.selectedSlot = originalSlot
        }

        shouldSwitchBack = false
        originalSlot = -1
        switchBackTick = -1
    }

    override fun onDisabled() {
        if (shouldSwitchBack) {
            if (silent) {
                SilentHotbar.resetSlot(this)
            } else if (originalSlot != -1) {
                player.inventory.selectedSlot = originalSlot
            }
            shouldSwitchBack = false
            originalSlot = -1
            switchBackTick = -1
        }
    }

    fun getPaperCooldownSpearStack(): ItemStack {
        val player = player ?: return ItemStack.EMPTY
        if (!enabled || !paperSupport) return ItemStack.EMPTY

        val spearSlot = findSpearSlotWithoutLunge()
        return if (spearSlot == -1) ItemStack.EMPTY else player.inventory.getItem(spearSlot)
    }
}
