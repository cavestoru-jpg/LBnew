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

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.collection.itemSortedSetOf
import net.ccbluex.liquidbounce.utils.combat.SpearUtils
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.findSpearSlotWithoutLunge
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.getCurrentItemCrosshairTarget
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.getSpearCrosshairTarget
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.isSpearSwapFullyCooled
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.ccbluex.liquidbounce.utils.item.isSpear
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import org.lwjgl.glfw.GLFW

/**
 * SpearReach module
 *
 * Swaps to a spear (without Lunge) for increased attack reach when the attack key is
 * pressed on a target the currently held item cannot reach, then swaps back one tick later.
 *
 * Faithful port of Echo's SpearReachModule.
 */
object ModuleSpearReach : ClientModule("SpearReach", ModuleCategories.COMBAT) {

    private val paperSupport by boolean("PaperSupport", true)

    /**
     * Echo's "Item Whitelist" (ItemPickerSetting): if empty, swapping is allowed while
     * holding anything; otherwise the held item (AIR when the hand is empty) must be listed.
     */
    private val itemWhitelist by items("ItemWhitelist", itemSortedSetOf())

    /** Echo uses a fixed, non-configurable switch delay of 1 tick. */
    private const val SWITCH_DELAY = 1

    private var shouldSwitchBack = false
    private var switchBackTick = -1
    private var originalSlot = -1

    /** Kept public for TriggerBot/AimAssist-style integrations (mirrors echo's isSwapActive). */
    val isSwapActive: Boolean
        get() = shouldSwitchBack

    private fun isHoldingSpearWithoutLunge(): Boolean {
        val player = mc.player ?: return false
        val mainHand = player.mainHandItem
        if (mainHand.isEmpty || !mainHand.isSpear) {
            return false
        }
        return mainHand.getEnchantment(Enchantments.LUNGE) == 0
    }

    private fun isHoldingAllowed(): Boolean {
        val player = mc.player ?: return false
        if (itemWhitelist.isEmpty()) return true

        val mainHand = player.mainHandItem
        if (mainHand.isEmpty) {
            return Items.AIR in itemWhitelist
        }

        return mainHand.item in itemWhitelist
    }

    fun getSwapReadyCrosshairTarget(): LivingEntity? =
        getSwapReadyCrosshairTarget(mc.deltaTracker.getGameTimeDeltaPartialTick(false))

    /**
     * Echo's gate: module on, in game, no screen, not paused, not already holding a
     * (non-Lunge) spear, whitelist ok, the held item CANNOT hit anything under the
     * crosshair, a spear COULD hit a living entity there, a non-Lunge spear is in the
     * hotbar and the spear swap is fully cooled down.
     */
    @Suppress("ReturnCount")
    fun getSwapReadyCrosshairTarget(partialTick: Float): LivingEntity? {
        if (!enabled) return null
        val player = mc.player ?: return null
        if (mc.level == null) return null
        if (mc.screen != null) return null
        if (mc.isPaused) return null
        if (isHoldingSpearWithoutLunge()) return null
        if (!isHoldingAllowed()) return null
        if (getCurrentItemCrosshairTarget(player, partialTick) != null) return null

        val target = getSpearCrosshairTarget(player, partialTick) ?: return null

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
     * Echo hooks Minecraft.startAttack at HEAD (EventStartAttack). LiquidBounce has no
     * event there and AttackEntityEvent only fires AFTER vanilla already resolved an
     * in-range entity attack - which never happens in the exact situation this module
     * exists for (target beyond the held item's range). The closest existing mechanism
     * is the raw attack-key press: MouseButtonEvent/KeyEvent fire from the GLFW
     * callbacks BEFORE the click is consumed by handleKeybinds -> startAttack in the
     * next client tick, so the real hotbar swap is already in place when startAttack
     * performs its AttackRange.isInRange check with the (now held) spear.
     */
    private fun onAttackKeyPressed() {
        if (getSwapReadyCrosshairTarget() == null) return

        val spearSlot = findSpearSlotWithoutLunge()
        if (spearSlot == -1) return

        val player = mc.player ?: return
        val currentSlot = player.inventory.selectedSlot
        if (currentSlot == spearSlot) return

        // Real hotbar swap (echo SwapStateManager.swapTo with inputSimulation=false).
        // Keep the original slot if a swap is somehow still pending (echo keeps rootSlot).
        if (!shouldSwitchBack) {
            originalSlot = currentSlot
        }
        player.inventory.selectedSlot = spearSlot
        shouldSwitchBack = true
        switchBackTick = player.tickCount + SWITCH_DELAY
    }

    @Suppress("unused")
    private val mouseButtonHandler = handler<MouseButtonEvent> { event ->
        if (event.action != GLFW.GLFW_PRESS) return@handler
        if (event.key != mc.options.keyAttack.key) return@handler
        onAttackKeyPressed()
    }

    @Suppress("unused")
    private val keyHandler = handler<KeyEvent> { event ->
        if (event.action != GLFW.GLFW_PRESS) return@handler
        if (event.key != mc.options.keyAttack.key) return@handler
        onAttackKeyPressed()
    }

    /**
     * Echo's EventSwingHand (LocalPlayer.swing): the client only sends
     * ServerboundSwingPacket from its own swings, so the outgoing packet is the
     * closest existing equivalent. Only tracked while Paper support is enabled.
     */
    @Suppress("unused")
    private val swingHandler = handler<PacketEvent> { event ->
        if (!paperSupport) return@handler
        if (event.origin != TransferOrigin.OUTGOING) return@handler
        if (event.packet is ServerboundSwingPacket) {
            SpearUtils.onPlayerSwing(mc.player)
        }
    }

    /**
     * Restore runs at tick HEAD (before handleKeybinds consumes clicks), which matches
     * echo's EARLY restore phase one tick after the swap.
     */
    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> { _ ->
        if (!shouldSwitchBack) return@handler

        val player = mc.player
        if (player == null) {
            // No player to restore on (echo clears its swap stack on respawn/world change).
            clearSwapState()
            return@handler
        }

        if (player.tickCount + SWITCH_DELAY < switchBackTick) {
            // tickCount went backwards (respawn) - drop without restoring.
            clearSwapState()
            return@handler
        }

        if (player.tickCount >= switchBackTick) {
            restoreSlot()
        }
    }

    override fun onDisabled() {
        if (shouldSwitchBack) {
            restoreSlot()
        } else {
            clearSwapState()
        }
    }

    private fun restoreSlot() {
        val player = mc.player
        if (player != null && originalSlot in 0..8) {
            player.inventory.selectedSlot = originalSlot
        }
        clearSwapState()
    }

    private fun clearSwapState() {
        shouldSwitchBack = false
        originalSlot = -1
        switchBackTick = -1
    }
}
