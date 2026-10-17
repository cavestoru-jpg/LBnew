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

import net.ccbluex.liquidbounce.utils.client.interaction
import net.ccbluex.liquidbounce.utils.client.player
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.GameType
import net.minecraft.world.phys.Vec3

/*
 * 1.21.11 implementation of src/compat/26.1.2/.../PacketCompat.kt (same declarations). Here a melee attack is a
 * ServerboundInteractPacket with the ATTACK action (1.21.11 ServerboundInteractPacket.java:23-36,
 * createAttackPacket), and so is a spectator's click on an entity (see [isSpectatePacket]).
 */

/**
 * The action is private; its public visitor (`dispatch`, ServerboundInteractPacket.java:95, Handler :119-124) is
 * the one way to read it without widening the package-private Action/ActionType types.
 */
private val ServerboundInteractPacket.isAttack: Boolean
    get() {
        var attack = false
        dispatch(object : ServerboundInteractPacket.Handler {
            override fun onInteraction(hand: InteractionHand) = Unit
            override fun onInteraction(hand: InteractionHand, location: Vec3) = Unit
            override fun onAttack() {
                attack = true
            }
        })
        return attack
    }

/** Whether this is the packet vanilla sends for a melee attack. */
val Packet<*>?.isAttackPacket: Boolean
    get() = this is ServerboundInteractPacket && this.isAttack

/** Entity id an attack packet targets; null for any other packet. */
val Packet<*>?.attackTargetId: Int?
    get() = if (this is ServerboundInteractPacket && this.isAttack) this.entityId else null

/**
 * Never true on 1.21.11. 26.1's ServerboundSpectateEntityPacket is what a spectator's click on an entity sends
 * (26.1.2 Minecraft.java:1685-1687 -> MultiPlayerGameMode.spectate); 1.21.11 sends that click as an ATTACK interact
 * (MultiPlayerGameMode.attack, which a spectator's server turns into a camera change, ServerPlayer.attack
 * :1904-1907), and [isAttackPacket] already matches it. ServerboundTeleportToEntityPacket is the spectator MENU's
 * teleport on both versions and is no spectate packet on 26.1 either.
 */
val Packet<*>?.isSpectatePacket: Boolean
    get() = false

/** Entity id a spectate packet targets; always null on 1.21.11 (see [isSpectatePacket]). */
val Packet<*>?.spectateTargetId: Int?
    get() = null

/**
 * The packet vanilla sends to attack [entityId]: `ServerboundInteractPacket.createAttackPacket(target,
 * player.isShiftKeyDown())` (1.21.11 MultiPlayerGameMode.attack). Built from the id through the widened
 * constructor, because an attack on a predicted id has no entity yet (same as upstream's 1.21.11 IdPredict).
 */
fun attackPacket(entityId: Int): Packet<ServerGamePacketListener> =
    ServerboundInteractPacket(entityId, player.isShiftKeyDown, ServerboundInteractPacket.ATTACK_ACTION)

/**
 * The packets vanilla sends to interact with [entity] at [location] (relative to the entity), in order: INTERACT_AT,
 * then INTERACT only if the client-side `interactAt` did not consume the click (1.21.11 Minecraft.java:1711-1713 ->
 * MultiPlayerGameMode.interactAt / interact, :434-438 / :428-431). Only an armor stand consumes it client-side
 * (ArmorStand.interactAt :184-191, side-effect free on the client; Entity.interactAt :3352-3354 is PASS), so for an
 * armor stand vanilla sends INTERACT_AT alone. Grim's PacketOrderC (LIVE) requires this pairing from a pre-26.1
 * client.
 */
fun entityInteractPackets(
    entity: Entity,
    hand: InteractionHand,
    location: Vec3,
    sneaking: Boolean,
): List<Packet<ServerGamePacketListener>> {
    val interactAt =
        ServerboundInteractPacket(entity.id, sneaking, ServerboundInteractPacket.InteractionAtLocationAction(hand, location))
    val consumed = interaction.playerMode != GameType.SPECTATOR &&
        entity.interactAt(player, location, hand).consumesAction()
    return if (consumed) {
        listOf(interactAt)
    } else {
        listOf(interactAt, ServerboundInteractPacket(entity.id, sneaking, ServerboundInteractPacket.InteractionAction(hand)))
    }
}
