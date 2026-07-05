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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.sequenceHandler
import net.ccbluex.liquidbounce.event.waitTicks
import net.ccbluex.liquidbounce.utils.entity.set
import net.ccbluex.liquidbounce.utils.network.sendPacketSilently
import net.minecraft.client.KeyMapping
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket

internal object GuiMoveBypassHelper {

    private fun lockMovement(movementKeys: Array<KeyMapping>, player: LocalPlayer) {
        movementKeys.forEach { it.setDown(false) }
        player.input.set(
            forward = false,
            backward = false,
            left = false,
            right = false,
            jump = false,
            sneak = false,
            sprint = false
        )
    }

    private fun sendAllDelayedPackets(delayedPackets: MutableList<Packet<*>>) {
        delayedPackets.forEach(::sendPacketSilently)
        delayedPackets.clear()
    }

    private fun sendAllDelayedPacketsExceptClose(delayedPackets: MutableList<Packet<*>>) {
        delayedPackets.filterNot { it is ServerboundContainerClosePacket }
            .forEach(::sendPacketSilently)
    }

    private fun sendClosePackets(delayedPackets: MutableList<Packet<*>>) {
        delayedPackets.filterIsInstance<ServerboundContainerClosePacket>()
            .forEach(::sendPacketSilently)
        delayedPackets.clear()
    }

    private fun sendEmptyInput() {
        sendPacketSilently(ServerboundPlayerInputPacket(net.minecraft.world.entity.player.Input.EMPTY))
    }

    private fun complete(
        delayedPackets: MutableList<Packet<*>>,
        movementKeys: Array<KeyMapping>,
        player: LocalPlayer,
        onDone: () -> Unit
    ) {
        lockMovement(movementKeys, player)
        delayedPackets.clear()
        onDone()
    }

    fun scheduleBypass(
        listener: EventListener,
        delayedPackets: MutableList<Packet<*>>,
        movementKeys: Array<KeyMapping>,
        player: LocalPlayer,
        onDone: () -> Unit
    ) {
        lockMovement(movementKeys, player)
        listener.sequenceHandler<GameTickEvent> {
            sendAllDelayedPackets(delayedPackets)
            waitTicks(1)
            sendClosePackets(delayedPackets)
            complete(delayedPackets, movementKeys, player, onDone)
        }
    }

    fun scheduleLegit(
        listener: EventListener,
        delayedPackets: MutableList<Packet<*>>,
        movementKeys: Array<KeyMapping>,
        player: LocalPlayer,
        onDone: () -> Unit
    ) {
        lockMovement(movementKeys, player)
        listener.sequenceHandler<GameTickEvent> {
            waitTicks(1)
            waitTicks(1)
            sendAllDelayedPacketsExceptClose(delayedPackets)
            waitTicks(1)
            waitTicks(1)
            sendClosePackets(delayedPackets)
            waitTicks(1)
            waitTicks(1)
            complete(delayedPackets, movementKeys, player, onDone)
        }
    }

    fun cancelPlayerInput() {
        sendEmptyInput()
    }
}
