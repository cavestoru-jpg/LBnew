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
package net.ccbluex.liquidbounce.features.module.modules.misc.clonerecorder

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.math.times
import net.ccbluex.liquidbounce.utils.network.entityIdC2SInteractOrAttack
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.Slime
import java.util.UUID
import kotlin.random.Random

/**
 * Spawns a client-side target to aim at, so a profile can be filled without waiting for real
 * fights.
 *
 * Real combat gives the most honest data but very little of it per minute — most ticks are spent
 * walking rather than aiming. The gym produces a dense stream of flicks and settles at controlled
 * angles, which is what the model needs most of; it is meant to be mixed with real recordings,
 * not to replace them.
 */
object CloneGym : ToggleableValueGroup(ModuleCloneRecorder, "Gym", false) {

    private val minDistance by float("MinDistance", 2f, 1f..6f)
    private val maxDistance by float("MaxDistance", 3f, 1f..6f)
    private val yawSpread by float("YawSpread", 65f, 5f..180f)

    var target: LivingEntity? = null
        private set

    override fun onDisabled() {
        despawn()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        target = null
    }

    @Suppress("unused")
    private val spawnHandler = tickHandler {
        if (target?.isRemoved != false) {
            target = spawn()
        }
    }

    /**
     * Removes the slime the moment the player hits it and swallows the packet, so the server never
     * learns about an entity that only exists on this client.
     */
    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val current = target ?: return@handler
        if (event.packet.entityIdC2SInteractOrAttack != current.id) {
            return@handler
        }

        despawn()
        event.cancelEvent()
    }

    private fun despawn() {
        val current = target ?: return
        target = null
        world.removeEntity(current.id, Entity.RemovalReason.DISCARDED)
    }

    private fun spawn(): LivingEntity {
        val slime = Slime(EntityType.SLIME, world)
        slime.setUUID(UUID.randomUUID())

        val spread = yawSpread.toDouble()
        val distance = Random.nextDouble(
            minDistance.toDouble(),
            maxDistance.toDouble().coerceAtLeast(minDistance + 0.1)
        )
        val direction = Rotation(
            player.yRot + Random.nextDouble(-spread, spread).toFloat(),
            Random.nextDouble(-20.0, 10.0).toFloat()
        ).directionVector * distance

        val position = player.eyePosition.add(direction)
        slime.setPos(position)
        world.addEntity(slime)

        world.playLocalSound(
            position.x,
            position.y,
            position.z,
            SoundEvents.EXPERIENCE_ORB_PICKUP,
            SoundSource.NEUTRAL,
            1f,
            1f,
            false
        )

        return slime
    }
}
