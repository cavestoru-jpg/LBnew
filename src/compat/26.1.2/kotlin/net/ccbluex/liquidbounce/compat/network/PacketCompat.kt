/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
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
package net.ccbluex.liquidbounce.compat.network

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundSpectateEntityPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

/*
 * Entity packets whose shape differs between the Minecraft versions. 26.1 sends a melee attack as its own
 * ServerboundAttackPacket and a spectator teleport as ServerboundSpectateEntityPacket(entityId); 1.21.11 sends
 * the attack as a ServerboundInteractPacket with the ATTACK action and the teleport as
 * ServerboundTeleportToEntityPacket(UUID). The 1.21.11 implementation is in src/compat/1.21.11.
 */

/** Whether this is the packet vanilla sends for a melee attack. */
val Packet<*>?.isAttackPacket: Boolean
    get() = this is ServerboundAttackPacket

/** Entity id an attack packet targets; null for any other packet. */
val Packet<*>?.attackTargetId: Int?
    get() = (this as? ServerboundAttackPacket)?.entityId

/** Whether this is the spectator teleport-to-entity packet. */
val Packet<*>?.isSpectatePacket: Boolean
    get() = this is ServerboundSpectateEntityPacket

/** Entity id a spectate packet targets; null for any other packet (and always on 1.21.11, which sends a UUID). */
val Packet<*>?.spectateTargetId: Int?
    get() = (this as? ServerboundSpectateEntityPacket)?.entityId

/** The packet vanilla sends to attack [entityId] (`MultiPlayerGameMode.attack`). */
fun attackPacket(entityId: Int): Packet<ServerGamePacketListener> = ServerboundAttackPacket(entityId)

/**
 * The packets vanilla sends to interact with [entity] at [location] (relative to the entity): one
 * ServerboundInteractPacket on 26.1 (26.1.2 MultiPlayerGameMode.interact, :432-436). Send them in order.
 */
fun entityInteractPackets(
    entity: Entity,
    hand: InteractionHand,
    location: Vec3,
    sneaking: Boolean,
): List<Packet<ServerGamePacketListener>> = listOf(ServerboundInteractPacket(entity.id, hand, location, sneaking))
