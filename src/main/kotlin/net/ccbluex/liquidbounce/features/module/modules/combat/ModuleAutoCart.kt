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
import net.ccbluex.liquidbounce.injection.mixins.minecraft.client.MinecraftAccessor
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult

/**
 * AutoCart module
 *
 * While the player is drawing a Flame-enchanted bow and aiming at a block, runs a
 * 3-tick sequence: swap to a rail and right-click (full vanilla use pipeline), swap
 * to a TNT minecart and right-click, then restore the original slot (1s cooldown).
 * Each right-click uses the live crosshair target, exactly like vanilla.
 *
 * Ported from Echo client.
 */
object ModuleAutoCart : ClientModule("AutoCart", ModuleCategories.COMBAT) {

    private var active = false
    private var step = 0
    private var oldSlot = -1
    private var railPlaced = false
    private var tntPlaced = false
    private val timer = Chronometer()

    @Suppress("unused")
    private val tickHandler = tickHandler {
        if (!active && player.isUsingItem && player.useItem.`is`(Items.BOW)) {
            // Trigger requires the drawn bow to have the Flame enchantment
            if (player.useItem.getEnchantment(Enchantments.FLAME) == 0) {
                return@tickHandler
            }

            // The crosshair target is only used as a trigger validity check;
            // the placements themselves use the live hit result via startUseItem
            if (getTarget() == null) {
                return@tickHandler
            }

            if (!timer.hasElapsed(1000)) {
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

        val slot = findRailSlot()
        if (slot == -1) {
            return
        }

        player.inventory.selectedSlot = slot
        (mc as MinecraftAccessor).callStartUseItem()
        railPlaced = true
    }

    private fun placeTnt() {
        if (tntPlaced) {
            return
        }

        val slot = findItemSlot(Items.TNT_MINECART)
        if (slot == -1) {
            return
        }

        player.inventory.selectedSlot = slot
        (mc as MinecraftAccessor).callStartUseItem()
        tntPlaced = true
    }

    private fun reset() {
        if (oldSlot != -1) {
            mc.player?.inventory?.setSelectedSlot(oldSlot)
        }

        active = false
        step = 0
        railPlaced = false
        tntPlaced = false
        timer.reset()
    }

    override fun onEnabled() {
        reset()
    }

    override fun onDisabled() {
        if (active) {
            reset()
        }
    }

    private fun getTarget(): BlockPos? {
        val hitResult = mc.hitResult ?: return null

        if (hitResult.type == HitResult.Type.BLOCK && hitResult is BlockHitResult) {
            return hitResult.blockPos.relative(hitResult.direction)
        }

        return null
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
