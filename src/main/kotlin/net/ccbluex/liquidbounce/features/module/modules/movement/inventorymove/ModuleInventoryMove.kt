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
package net.ccbluex.liquidbounce.features.module.modules.movement.inventorymove

import net.ccbluex.fastutil.fastIterable
import net.ccbluex.fastutil.referenceBooleanArrayMapOf
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.movement.inventorymove.features.InventoryMoveBlinkFeature
import net.ccbluex.liquidbounce.features.module.modules.movement.inventorymove.features.InventoryMoveSneakControlFeature
import net.ccbluex.liquidbounce.features.module.modules.movement.inventorymove.features.InventoryMoveSprintControlFeature
import net.ccbluex.liquidbounce.features.module.modules.movement.inventorymove.features.InventoryMoveTimerFeature
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.input.InputTracker.isPressedOnAny
import net.ccbluex.liquidbounce.utils.inventory.InventoryManager
import net.ccbluex.liquidbounce.utils.inventory.isInInventoryScreen
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FINAL_DECISION
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FIRST_PRIORITY
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.network.isC2SContainerPacket
import net.ccbluex.liquidbounce.utils.network.sendCloseInventory
import net.ccbluex.liquidbounce.utils.network.sendPacketSilently
import net.minecraft.client.KeyMapping
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.player.Input
import net.minecraft.world.item.CreativeModeTabs
import org.lwjgl.glfw.GLFW

/**
 * InventoryMove module
 *
 * Allows you to walk while an inventory is opened.
 */

object ModuleInventoryMove : ClientModule("InventoryMove", ModuleCategories.MOVEMENT) {

    private val behavior by enumChoice("Behavior", Behaviour.NORMAL).also(::tagBy)

    @Suppress("unused")
    enum class Behaviour(override val tag: String) : Tagged {
        NORMAL("Normal"),
        SAFE("Safe"), // disable clicks while moving
        UNDETECTABLE("Undetectable"), // stop in inventory
        STOP_ON_ACTION("StopOnAction"), // stop input on inventory action
        BYPASS("Bypass"), // delay and resend container packets while moving
        LEGIT("Legit"), // spread container packet delay over several ticks
    }

    private val passthroughSneak by boolean("PassthroughSneak", false)

    // states of movement keys, using mc.options.<key>.isPressed doesn't work for some reason
    private val movementKeys =
        referenceBooleanArrayMapOf(
            mc.options.keyUp, false,
            mc.options.keyLeft, false,
            mc.options.keyDown, false,
            mc.options.keyRight, false,
            mc.options.keyJump, false,
            mc.options.keyShift, false,
        )

    /**
     * Restricts user from clicking while moving in inventory.
     */
    val doNotAllowClicking
        get() = behavior === Behaviour.SAFE && movementKeys.fastIterable().any {
            it.booleanValue && shouldHandleInputs(it.key)
        }

    init {
        tree(InventoryMoveSprintControlFeature)
        tree(InventoryMoveSneakControlFeature)
        tree(InventoryMoveTimerFeature)
        tree(InventoryMoveBlinkFeature)
    }

    fun shouldHandleInputs(keyBinding: KeyMapping): Boolean {
        val screen = mc.screen ?: return true

        if (!running || screen is ChatScreen || screen.isInCreativeSearchField() || ModuleClickGui.isInSearchBar) {
            return false
        }

        if (keyBinding == mc.options.keyShift && !passthroughSneak) {
            return false
        }

        // When using the Bypass or Legit modes, movement is handled by the packet-level logic instead of
        // [MixinKeyboardInput] so we should not fake the key as pressed there.
        if (behavior === Behaviour.BYPASS || behavior === Behaviour.LEGIT) {
            return false
        }

        // If we are in a handled screen, we should handle the inputs only if the undetectable option is not enabled
        return behavior === Behaviour.NORMAL || screen !is AbstractContainerScreen<*>
            || behavior === Behaviour.SAFE && screen is InventoryScreen
            || behavior === Behaviour.STOP_ON_ACTION
    }

    private val delayedContainerPackets = mutableListOf<Packet<*>>()
    private var movedInGui = false
    private var processingPackets = false

    override fun onDisabled() {
        cleanup()
        super.onDisabled()
    }

    /**
     * Tick handler that simulates the player pressing movement keys while a GUI is open
     * for the Bypass/Legit modes. It also locks the client input while the delayed packets
     * are being processed to prevent desyncs.
     */
    @Suppress("unused")
    private val guiTickHandler = tickHandler {
        if (processingPackets) {
            return@tickHandler
        }

        val screen = mc.screen
        if (screen !is InventoryScreen && screen !is AbstractContainerScreen<*> &&
            screen !is CreativeModeInventoryScreen) {
            if (!processingPackets && delayedContainerPackets.isEmpty()) {
                movedInGui = false
            }
            return@tickHandler
        }

        if (behavior != Behaviour.BYPASS && behavior != Behaviour.LEGIT) {
            return@tickHandler
        }

        val moving = movementKeysDown()
        movedInGui = movedInGui || (moving && delayedContainerPackets.isNotEmpty())

        if (!moving) {
            return@tickHandler
        }

        for (binding in movementKeys(false)) {
            binding.setDown(true)
        }
    }

    @Suppress("unused")
    private val movementInputHandler = handler<MovementInputEvent>(FINAL_DECISION) {
        if (delayedContainerPackets.isEmpty() ||
            behavior !== Behaviour.STOP_ON_ACTION) {
            return@handler
        }

        val packetsSnapshot = delayedContainerPackets.toTypedArray()
        delayedContainerPackets.clear()
        it.sneak = false
        it.jump = false
        it.directionalInput = DirectionalInput.NONE
        // `schedule` will force the Runnable to be run in next loop
        mc.schedule { packetsSnapshot.forEach(::sendPacketSilently) }
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent>(FIRST_PRIORITY) { event ->
        val packet = event.packet

        when (behavior) {
            Behaviour.BYPASS, Behaviour.LEGIT -> handleBypassPacket(event)
            Behaviour.STOP_ON_ACTION -> {
                if (packet.isC2SContainerPacket() && player.input.keyPresses != Input.EMPTY) {
                    event.cancelEvent()
                    // Here only be called from render thread because [packet] is c2s
                    delayedContainerPackets += packet
                }
            }
            else -> { }
        }
    }

    private fun handleBypassPacket(event: PacketEvent) {
        if (event.origin != TransferOrigin.OUTGOING) {
            return
        }

        val packet = event.packet
        val moving = movedInGui || movementKeysDown()
        movedInGui = movedInGui || (moving && delayedContainerPackets.isNotEmpty())

        val screen = mc.screen
        val inInventory = screen is InventoryScreen || screen is AbstractContainerScreen<*>

        if (packet is ServerboundContainerClosePacket && inInventory && moving && !processingPackets) {
            if (delayedContainerPackets.isEmpty()) {
                event.cancelEvent()
            } else {
                delayedContainerPackets += packet
                event.cancelEvent()
                processDelayedPackets()
            }
            return
        }

        if (packet.isC2SContainerPacket() && inInventory && moving && shouldAllowMovement()) {
            delayedContainerPackets += packet
            event.cancelEvent()
            return
        }

        if (processingPackets && packet is ServerboundPlayerInputPacket) {
            event.cancelEvent()
            GuiMoveBypassHelper.cancelPlayerInput()
            return
        }

        if (processingPackets && delayedContainerPackets.isNotEmpty() && isActionPacket(packet)) {
            event.cancelEvent()
        }
    }

    private fun isActionPacket(packet: Packet<*>): Boolean =
        packet is ServerboundSwingPacket ||
            packet is ServerboundInteractPacket ||
            packet is ServerboundUseItemPacket ||
            packet is ServerboundUseItemOnPacket

    private fun processDelayedPackets() {
        processingPackets = true

        if (behavior === Behaviour.BYPASS) {
            GuiMoveBypassHelper.scheduleBypass(
                this,
                delayedContainerPackets,
                movementKeys(false),
                player
            ) {
                processingPackets = false
                movedInGui = false
            }
        } else {
            GuiMoveBypassHelper.scheduleLegit(
                this,
                delayedContainerPackets,
                movementKeys(false),
                player
            ) {
                processingPackets = false
                movedInGui = false
            }
        }
    }

    private fun cleanup() {
        delayedContainerPackets.clear()
        processingPackets = false
        movedInGui = false
    }

    private fun movementKeysDown(): Boolean {
        if (mc.getWindow() == null || mc.options == null) {
            return false
        }

        val inventory = mc.screen is InventoryScreen || mc.screen is AbstractContainerScreen<*>

        for (binding in movementKeys(true)) {
            if (inventory && (
                    binding == mc.options.keyShift ||
                        (binding == mc.options.keySprint && mc.options.keySprint != mc.options.keyUp)
                    )
            ) {
                continue
            }

            if (binding.isPressedOnAny) {
                return true
            }
        }

        return false
    }

    private fun movementKeys(includeModifiers: Boolean): Array<KeyMapping> =
        if (includeModifiers) {
            arrayOf(
                mc.options.keyUp, mc.options.keyDown, mc.options.keyRight, mc.options.keyLeft,
                mc.options.keyJump, mc.options.keyShift, mc.options.keySprint
            )
        } else {
            arrayOf(
                mc.options.keyUp, mc.options.keyDown, mc.options.keyRight, mc.options.keyLeft,
                mc.options.keyJump
            )
        }

    private fun shouldAllowMovement(): Boolean =
        player?.inventoryMenu?.slots?.size?.let { it >= 27 } ?: false

    @Suppress("unused")
    private val keyHandler = handler<KeyboardKeyEvent> { event ->
        val key = movementKeys.keys.find { it.matches(KeyEvent(event.keyCode, event.scanCode, event.mods)) }
            ?: return@handler
        val pressed = shouldHandleInputs(key) && event.action != GLFW.GLFW_RELEASE
        movementKeys.put(key, pressed)

        if (behavior === Behaviour.SAFE && isInInventoryScreen && InventoryManager.isInventoryOpenServerSide
            && pressed) {
            player.connection.sendCloseInventory()
        }
    }

    /**
     * Checks if the player is in the creative search field
     */
    private fun Screen.isInCreativeSearchField() =
        this is CreativeModeInventoryScreen &&
            CreativeModeInventoryScreen.selectedTab == CreativeModeTabs.searchTab()

}
