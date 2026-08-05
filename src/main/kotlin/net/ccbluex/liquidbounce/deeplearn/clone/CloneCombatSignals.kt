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
package net.ccbluex.liquidbounce.deeplearn.clone

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.network.isLocalPlayerDamage
import net.ccbluex.liquidbounce.utils.network.isLocalPlayerVelocity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The combat signals both the recorder and the live aim path read, so they read the same thing.
 *
 * Exists because they did not. Knockback was a received packet when recording and a horizontal
 * speed threshold at inference — and that threshold is crossed by ordinary sprint-jumping, so a
 * column that was almost always zero in training was pinned at one for most of a real fight,
 * driving the model into an input region it had never seen.
 *
 * The flags are set from the netty thread and consumed on the game thread, so they are swapped
 * atomically: reading and clearing separately loses any packet that lands between the two.
 */
object CloneCombatSignals : EventListener {

    private val velocity = AtomicBoolean()
    private val damage = AtomicBoolean()

    /** Set for the tick in which the packet was seen, cleared when that tick is consumed. */
    var receivedVelocity: Boolean = false
        private set

    var tookDamage: Boolean = false
        private set

    override val running: Boolean
        get() = true

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.packet.isLocalPlayerVelocity()) {
            velocity.set(true)
        }
        if (event.packet.isLocalPlayerDamage()) {
            damage.set(true)
        }
    }

    /**
     * Runs before anything that reads the flags — the recorder and the rotation system are both
     * default or lower priority on this event.
     */
    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = 2000) {
        receivedVelocity = velocity.getAndSet(false)
        tookDamage = damage.getAndSet(false)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        velocity.set(false)
        damage.set(false)
        receivedVelocity = false
        tookDamage = false
    }
}
