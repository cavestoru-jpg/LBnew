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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal

/**
 * Attacks a crystal before we have been told it exists (`su.catlean.nn`).
 *
 * The gap this closes is the round trip. We send a placement; the server creates the crystal and
 * tells us; only then can we attack it. That is two traversals of the connection during which the
 * crystal stands there — long enough for the person it is aimed at to move, eat, or blow it up
 * themselves.
 *
 * Entity ids are handed out sequentially, so the id of a crystal we are about to cause is very
 * nearly predictable: it is the highest id we have seen plus a small offset. Attacking a handful of
 * candidates immediately after the placement means the attack can arrive in the same batch as the
 * spawn.
 *
 * The costs are real and are why every part of it is a setting:
 *
 * - **The guesses are usually wrong.** Attacks aimed at ids that do not exist are packets the server
 *   discards, and a burst of them is not something a player produces. [ModuleAutoCrystal.IdPredict]
 *   bounds the burst with `IdAttacks` and spaces it with `IdDelay`.
 * - **Other entities take ids too.** Anything else spawning between our placement and the crystal
 *   shifts the sequence, so `IdOffset` is a guess about how busy the world is — small in a duel,
 *   useless in a crowd. That is what `PredictOnlyInDuels` is for: a small world border means few
 *   other entities, so the prediction is worth making.
 */
object CrystalIdPredictor : EventListener, MinecraftShortcuts {

    /**
     * The highest entity id the server has mentioned. The sequence continues from here.
     *
     * Never advanced by us. An earlier version added the burst width after each burst, on the theory
     * that the guessed ids were spent — they are not: the server hands out ids, and walking the
     * baseline past what it has actually issued aims every later burst at nothing.
     */
    private var highestId = -1

    private val burstClock = Chronometer()

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.INCOMING) {
            return@handler
        }

        val packet = event.packet as? ClientboundAddEntityPacket ?: return@handler
        if (packet.id > highestId) {
            highestId = packet.id
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        highestId = -1
    }

    /**
     * Fire the burst for a crystal we have just asked for.
     *
     * Called immediately after the placement packet so the guesses travel with it. Returns without
     * doing anything when the conditions the settings describe are not met — the caller does not
     * need to know which one failed.
     */
    fun onPlacementSent(offset: Int, attacks: Int, delayMs: Int, swingOnce: Boolean) {
        if (!burstClock.hasElapsed(delayMs.toLong())) {
            return
        }

        burstClock.reset()

        // `IdAttacks` is the upper BOUND of the offset range, not a count. Treating it as a count
        // sent one packet too many for any offset above one, and fired at all when the offset was
        // past the bound — where the source sends nothing.
        if (offset > attacks) {
            return
        }

        for (candidate in offset..attacks) {
            val id = highestId + candidate

            // An id already held by something that is not a crystal is an id the server handed to
            // another entity. Attacking it is a packet aimed at a bystander, and nothing legitimate
            // produces one.
            val existing = world.getEntity(id)
            if (existing != null && existing !is EndCrystal) {
                continue
            }

            network.send(ServerboundAttackPacket(id))

            // A swing per guess is a stream of arm movements with nothing to explain them.
            // `SwingOnce` reduces the burst to the single swing a real click would produce.
            if (!swingOnce || candidate == attacks) {
                network.send(ServerboundSwingPacket(InteractionHand.MAIN_HAND))
            }
        }
    }

}
