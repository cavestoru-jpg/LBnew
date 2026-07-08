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

import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.entity.interactBlock
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult

/**
 * AutoCart module
 *
 * Detects when the player is drawing a bow with Flame and, on tick, places a rail
 * followed by a TNT minecart on the crosshair target, then restores the selected slot.
 *
 * Ported from Echo client.
 */
object ModuleAutoCart : ClientModule("AutoCart", ModuleCategories.COMBAT) {

    private var active = false
    private var step = 0
    private var oldSlot = -1
    private var railPlaced = false
    private var tntPlaced = false
    private var targetHitResult: BlockHitResult? = null
    private var lastActivationTime = 0L

    @Suppress("unused")
    private val tickHandler = tickHandler {
        if (!active && player.isUsingItem && player.useItem.`is`(Items.BOW)) {
            // Require Flame enchantment on the drawn bow
            if (player.useItem.getEnchantment(Enchantments.FLAME) == 0) {
                return@tickHandler
            }

            targetHitResult = getTarget() ?: return@tickHandler

            if (System.currentTimeMillis() - lastActivationTime < 1000L) {
                return@tickHandler
            }

            active = true
            step = 0
            oldSlot = player.inventory.selectedSlot
            railPlaced = false
            tntPlaced = false
        }

        if (!active) {
            return@tickHandler
        }

        if (step > 2) {
            reset()
            return@tickHandler
        }

        when (step) {
            0 -> placeRail()
            1 -> placeTnt()
            2 -> reset()
        }

        step++
    }

    private fun placeRail() {
        if (railPlaced) {
            return
        }

        val hit = targetHitResult ?: return
        val slot = findRailSlot()
        if (slot == -1) {
            return
        }

        player.inventory.selectedSlot = slot
        interactBlock(hit, InteractionHand.MAIN_HAND)
        railPlaced = true
    }

    private fun placeTnt() {
        if (tntPlaced) {
            return
        }

        val hit = targetHitResult ?: return
        val slot = findItemSlot(Items.TNT_MINECART)
        if (slot == -1) {
            return
        }

        player.inventory.selectedSlot = slot
        interactBlock(hit, InteractionHand.MAIN_HAND)
        tntPlaced = true
    }

    private fun reset() {
        if (oldSlot != -1) {
            player.inventory.selectedSlot = oldSlot
        }

        active = false
        step = 0
        targetHitResult = null
        railPlaced = false
        tntPlaced = false
        lastActivationTime = System.currentTimeMillis()
    }

    override fun onEnabled() {
        reset()
    }

    override fun onDisabled() {
        if (active) {
            reset()
        }
    }

    private fun getTarget(): BlockHitResult? {
        val hitResult = mc.hitResult ?: return null

        return if (hitResult.type == HitResult.Type.BLOCK) {
            hitResult as BlockHitResult
        } else {
            null
        }
    }

    private fun findItemSlot(item: Item): Int {
        for (i in 0..8) {
            val stack: ItemStack = player.inventory.getItem(i)
            if (!stack.isEmpty && stack.item == item) {
                return i
            }
        }

        return -1
    }

    private fun findRailSlot(): Int {
        for (i in 0..8) {
            val stack: ItemStack = player.inventory.getItem(i)
            if (!stack.isEmpty && isRail(stack.item)) {
                return i
            }
        }

        return -1
    }

    private fun isRail(item: Item): Boolean {
        return item == Items.RAIL ||
            item == Items.POWERED_RAIL ||
            item == Items.DETECTOR_RAIL ||
            item == Items.ACTIVATOR_RAIL
    }
}
