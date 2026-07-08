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
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.network.isLocalPlayerVelocity
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import net.minecraft.network.protocol.game.ServerboundChatPacket
import net.minecraft.world.entity.LivingEntity
import java.util.Queue
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.random.Random

/**
 * KnockbackDelay module
 *
 * Delays incoming knockback packets to reduce the amount of knockback taken
 * while attacking an entity.
 */
object ModuleKnockbackDelay : ClientModule("KnockbackDelay", ModuleCategories.COMBAT) {

    private val chance by float("Chance", 100f, 0f..100f, "%")
    private val airDelay by intRange("AirDelay", 100..250, 0..5000, "ms")
    private val groundDelay by intRange("GroundDelay", 50..150, 0..5000, "ms")

    private data class QueuedPacket(val packet: Packet<*>, val timeStamp: Long)

    private val delayedPackets: Queue<QueuedPacket> = ConcurrentLinkedDeque()
    private var active = false
    private var activeDelayMs = 0L
    private var lastTargetId = -1

    override fun onEnabled() {
        resetState()
    }

    override fun onDisabled() {
        flushAll()
        resetState()
    }

    private fun resetState() {
        delayedPackets.clear()
        active = false
        activeDelayMs = 0L
        lastTargetId = -1
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        lastTargetId = event.entity.id
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!active) {
            return@handler
        }

        if (isLastTargetUnavailable()) {
            flushAll()
            lastTargetId = -1
            return@handler
        }

        val oldest = delayedPackets.peek()
        if (oldest == null) {
            active = false
            activeDelayMs = 0L
            return@handler
        }

        if (System.currentTimeMillis() - oldest.timeStamp >= activeDelayMs) {
            flushAll()
        }
    }

    private fun isLastTargetUnavailable(): Boolean {
        if (lastTargetId == -1) {
            return false
        }

        val entity = world.getEntity(lastTargetId) ?: return true
        if (!entity.isAlive) return true
        if (entity.isRemoved) return true

        return entity is LivingEntity && !entity.shouldBeAttacked()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.INCOMING) {
            return@handler
        }

        val packet = event.packet

        if (packet is ServerboundChatPacket
            || packet is ClientboundSystemChatPacket
            || packet is ServerboundChatCommandPacket
        ) {
            return@handler
        }

        if (packet is ClientboundPlayerPositionPacket || packet is ClientboundDisconnectPacket) {
            flushAll()
            return@handler
        }

        if (packet is ClientboundSetHealthPacket && packet.health <= 0f) {
            flushAll()
            return@handler
        }

        var removingLastTarget = false
        if (packet is ClientboundRemoveEntitiesPacket && lastTargetId != -1
            && packet.entityIds.contains(lastTargetId)
        ) {
            lastTargetId = -1
            removingLastTarget = true
        }

        if (!active && packet.isLocalPlayerVelocity()) {
            if (rollChance()) {
                active = true
                activeDelayMs = pickDelay().toLong()
            }
        }

        if (!active) {
            return@handler
        }

        delayedPackets.add(QueuedPacket(packet, System.currentTimeMillis()))
        event.cancelEvent()

        if (removingLastTarget) {
            flushAll()
            return@handler
        }

        val oldest = delayedPackets.peek()
        if (oldest != null && System.currentTimeMillis() - oldest.timeStamp >= activeDelayMs) {
            flushAll()
        }
    }

    private fun rollChance(): Boolean {
        val value = chance.toInt()
        if (value >= 100) return true
        if (value <= 0) return false
        return Random.nextFloat() * 100f < value
    }

    private fun pickDelay(): Int {
        return (if (!player.onGround()) airDelay.random() else groundDelay.random())
    }

    @Suppress("UNCHECKED_CAST")
    private fun flushAll() {
        val connection = mc.connection
        if (connection == null) {
            delayedPackets.clear()
            active = false
            activeDelayMs = 0L
            return
        }

        while (true) {
            val queued = delayedPackets.poll() ?: break
            try {
                (queued.packet as Packet<ClientGamePacketListener>).handle(connection)
            } catch (_: Throwable) {
            }
        }

        active = false
        activeDelayMs = 0L
    }

}
