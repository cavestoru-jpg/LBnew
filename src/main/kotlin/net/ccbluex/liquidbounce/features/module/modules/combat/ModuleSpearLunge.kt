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

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.combat.SpearUtils
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.findSpearSlotWithLunge
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.isHoldingSpear
import net.ccbluex.liquidbounce.utils.combat.SpearUtils.isSpearSwapFullyCooled
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.ccbluex.liquidbounce.utils.item.isSpear
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import org.lwjgl.glfw.GLFW

/**
 * SpearLunge module
 *
 * Uses the Lunge enchantment on a spear to boost movement quickly.
 * Ported from Echo client.
 */
object ModuleSpearLunge : ClientModule("SpearLunge", ModuleCategories.COMBAT) {

    private val mode by enumChoice("Mode", Mode.ATTACK, Mode.entries.toSet())
    private val silent by boolean("Silent", false)
    private val cooldown by enumChoice("Cooldown", Cooldown.VANILLA, Cooldown.entries.toSet())
    private val cooldownThreshold by int("CooldownThreshold", 85, 0..100, "%")
    private val multiplier by int("Multiplier", 1, 1..10)
    private val allowedItem by item("AllowedItem", Items.AIR)
    private val activateKey by key("ActivateKey", InputConstants.UNKNOWN)

    private var shouldSwitchBack = false
    private var originalSlot = -1
    private var keyWasDown = false

    private enum class Mode(override val tag: String) : Tagged {
        ATTACK("Attack"),
        KEYPRESS("Keypress")
    }

    private enum class Cooldown(override val tag: String) : Tagged {
        VANILLA("Vanilla"),
        PAPER("Paper")
    }

    private fun isHoldingSpearWithLunge(): Boolean {
        val player = player ?: return false
        val mainHand = player.mainHandItem
        return !mainHand.isEmpty && mainHand.isSpear && mainHand.getEnchantment(Enchantments.LUNGE) > 0
    }

    private fun isHoldingAllowed(): Boolean {
        val player = player ?: return false
        if (allowedItem == Items.AIR) return true
        val mainHand = player.mainHandItem
        return if (mainHand.isEmpty) allowedItem == Items.AIR else mainHand.item == allowedItem
    }

    @Suppress("ReturnCount")
    private fun performSwap(): Boolean {
        val player = player ?: return false
        if (player.isHoldingSpear() || isHoldingSpearWithLunge()) return false
        if (!isHoldingAllowed()) return false

        val spearSlot = findSpearSlotWithLunge()
        if (spearSlot == -1) return false

        if (cooldown == Cooldown.VANILLA) {
            if (player.getAttackStrengthScale(0.0f) < cooldownThreshold / 100.0f) return false
        } else if (cooldown == Cooldown.PAPER) {
            val spearStack = player.inventory.getItem(spearSlot)
            if (!isSpearSwapFullyCooled(player, spearStack, 0.0f)) return false
        }

        val currentSlot = player.inventory.selectedSlot
        if (currentSlot == spearSlot) return false

        originalSlot = currentSlot

        if (silent) {
            SilentHotbar.selectSlotSilently(this, spearSlot, 2)
        } else {
            player.inventory.selectedSlot = spearSlot
        }

        shouldSwitchBack = true
        return true
    }

    private fun sendStabPackets() {
        val player = player ?: return
        repeat(multiplier) {
            player.connection.send(
                ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STAB, BlockPos.ZERO, Direction.DOWN)
            )
        }
    }

    /**
     * Echo's EventStartAttack.Pre in Attack mode: swap to the Lunge spear just before the
     * attack resolves. In LiquidBounce we only have AttackEntityEvent, so we do the swap in
     * a high-priority handler and then let the normal (or silent) attack flow happen.
     */
    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = 1001) { event ->
        if (mode != Mode.ATTACK) return@handler
        if (player?.isHoldingSpear() == true || isHoldingSpearWithLunge()) return@handler
        if (!isHoldingAllowed()) return@handler

        performSwap()
    }

    /**
     * Echo's EventStartAttack for silent mode: when the attack is about to be sent and we are
     * holding the Lunge spear (or have just silently swapped), cancel the vanilla attack and
     * send the STAB packets instead. In non-silent mode the vanilla attack goes through and
     * provides the lunge.
     */
    @Suppress("unused")
    private val attackStartHandler = handler<AttackEntityEvent>(priority = -1001) { event ->
        if (mode != Mode.ATTACK) return@handler

        val holdingLunge = isHoldingSpearWithLunge()
        val silentSwapped = silent && shouldSwitchBack

        if (!holdingLunge && !silentSwapped) return@handler

        event.cancelEvent()
        sendStabPackets()

        if (silentSwapped) {
            SilentHotbar.resetSlot(this)
            shouldSwitchBack = false
            originalSlot = -1
        }
    }

    @Suppress("unused")
    private val keyHandler = handler<KeyEvent> { event ->
        if (mode != Mode.KEYPRESS) return@handler
        if (event.action != GLFW.GLFW_PRESS) return@handler
        if (event.key != activateKey) return@handler

        if (player?.isHoldingSpear() == true || isHoldingSpearWithLunge()) {
            keyWasDown = true
            return@handler
        }

        if (performSwap()) {
            sendStabPackets()
        }
        keyWasDown = true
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
    private val switchBackHandler = handler<GameTickEvent> { _ ->
        if (!shouldSwitchBack) return@handler

        if (silent) {
            SilentHotbar.resetSlot(this)
            shouldSwitchBack = false
            originalSlot = -1
        } else if (originalSlot != -1) {
            player.inventory.selectedSlot = originalSlot
            originalSlot = -1
            shouldSwitchBack = false
        }
    }

    override fun onDisabled() {
        if (originalSlot != -1 && !silent) {
            player.inventory.selectedSlot = originalSlot
        }
        SilentHotbar.resetSlot(this)
        originalSlot = -1
        shouldSwitchBack = false
        keyWasDown = false
    }

    fun getPaperCooldownSpearStack(): ItemStack {
        val player = player ?: return ItemStack.EMPTY
        if (!enabled || cooldown != Cooldown.PAPER) return ItemStack.EMPTY

        val spearSlot = findSpearSlotWithLunge()
        return if (spearSlot == -1) ItemStack.EMPTY else player.inventory.getItem(spearSlot)
    }
}
