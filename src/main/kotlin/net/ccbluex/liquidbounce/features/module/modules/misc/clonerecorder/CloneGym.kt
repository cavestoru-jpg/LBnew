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
import net.ccbluex.liquidbounce.utils.network.entityIdC2SInteractOrAttack
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Spawns a client-side target to aim at, so a profile can be filled without waiting for real
 * fights.
 *
 * Real combat gives the most honest data but very little of it per minute — most ticks are spent
 * walking rather than aiming. The gym produces a dense stream of flicks, tracking and settles at
 * controlled angles, which is what the model needs most of; it is meant to be mixed with real
 * recordings, not to replace them.
 *
 * The dummy is a zombie, not a slime: its hitbox (0.6×1.95) is the player's within centimetres,
 * and the box is the one thing the model cannot be told about afterwards — box dimensions are not
 * a feature, so aim habits learned against a knee-high slime box (pitch to its centre, what counts
 * as on-target) would leak indistinguishably into fights against people. It also *strafes* by
 * default: a static target teaches no tracking at all, and the target-velocity features of a gym
 * profile would be a constant zero the model then meets non-zero in every real fight.
 */
object CloneGym : ToggleableValueGroup(ModuleCloneRecorder, "Gym", false) {

    private val minDistance by float("MinDistance", 2f, 1f..6f)
    private val maxDistance by float("MaxDistance", 3f, 1f..6f)
    private val yawSpread by float("YawSpread", 65f, 5f..180f)

    /** Whether the dummy strafes around the player like an opponent, or stands still. */
    private val moving by boolean("Moving", true)

    /**
     * Chance that a respawn is an ambush: the dummy appears *behind* the player (±120–180° off
     * their view) instead of inside [yawSpread].
     *
     * Exists because real recordings barely contain the one regime the clone is worst at. Measured
     * across profiles, past 135° the hand is idle on 40 % of ticks and almost never attacks — the
     * player disengaging — so a model trained on them answers "target behind me" with standing
     * still, faithfully. The committed turn-and-fight has to be *put into* the data, and a fight
     * cannot be relied on to produce it often: this makes it a drill. The spawn sound is
     * positional, so the cue → reaction → snap chain is the same one a real backstab triggers.
     * Every hit despawns the dummy, so the drill repeats itself once per kill.
     */
    private val ambushChance by float("AmbushChance", 0.35f, 0f..1f)

    var target: LivingEntity? = null
        private set

    /** Polar position of the dummy around the player, in the yaw convention (0 = +Z). */
    private var angle = 0.0
    private var radius = 3.0
    private var orbitDirection = 1
    private var speed = MIN_SPEED

    override fun onDisabled() {
        despawn()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        target = null
    }

    @Suppress("unused")
    private val spawnHandler = tickHandler {
        val current = target
        if (current == null || current.isRemoved) {
            target = spawn()
            return@tickHandler
        }

        if (moving) {
            move(current)
        }
    }

    /**
     * Removes the dummy the moment the player hits it and swallows the packet, so the server never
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
        val zombie = Zombie(world)
        zombie.setUUID(UUID.randomUUID())
        // The gym owns its kinematics completely — no groaning at the player, no falling out of
        // the ring the settings describe.
        zombie.isSilent = true
        zombie.setNoGravity(true)
        zombie.interpolation.setInterpolationLength(LERP_STEPS)

        val offset = if (Random.nextDouble() < ambushChance) {
            val side = if (Random.nextBoolean()) 1 else -1
            side * Random.nextDouble(AMBUSH_MIN_OFFSET, 180.0)
        } else {
            Random.nextDouble(-yawSpread.toDouble(), yawSpread.toDouble())
        }
        angle = Math.toRadians(player.yRot + offset)
        radius = Random.nextDouble(
            minDistance.toDouble(),
            maxDistance.toDouble().coerceAtLeast(minDistance + 0.1)
        )
        orbitDirection = if (Random.nextBoolean()) 1 else -1
        speed = Random.nextDouble(MIN_SPEED, MAX_SPEED)

        val position = positionOnRing()
        zombie.setPos(position)
        zombie.yRot = facingPlayerYaw()
        zombie.yHeadRot = zombie.yRot
        world.addEntity(zombie)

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

        return zombie
    }

    /**
     * One tick of strafing: mostly a steady orbit, with the reversals and speed changes a person
     * strafing produces. Applied through the entity's own interpolation handler — the same path a
     * remote player's movement takes — so the dummy glides between ticks instead of stepping at
     * 20 Hz, and the hand tracking it records the motion it would record against a person.
     */
    private fun move(entity: LivingEntity) {
        if (Random.nextDouble() < REVERSAL_CHANCE) {
            orbitDirection = -orbitDirection
        }
        if (Random.nextDouble() < SPEED_CHANGE_CHANCE) {
            speed = Random.nextDouble(MIN_SPEED, MAX_SPEED)
        }

        radius = (radius + Random.nextDouble(-RADIUS_JITTER, RADIUS_JITTER))
            .coerceIn(minDistance.toDouble(), maxDistance.toDouble().coerceAtLeast(minDistance + 0.1))
        angle += orbitDirection * speed / radius

        entity.moveOrInterpolateTo(positionOnRing(), facingPlayerYaw(), 0f)
    }

    /** Where the ring around the player currently puts the dummy, on the player's own floor. */
    private fun positionOnRing() = Vec3(
        player.x - sin(angle) * radius,
        player.y,
        player.z + cos(angle) * radius
    )

    private fun facingPlayerYaw(): Float = (Math.toDegrees(angle) + 180.0).toFloat()

    /** Tangential speed range in blocks per tick — a walk to just short of a sprint. */
    private const val MIN_SPEED = 0.08
    private const val MAX_SPEED = 0.22

    /** Per-tick chance the strafe flips, averaging a reversal every second or so. */
    private const val REVERSAL_CHANCE = 0.04
    private const val SPEED_CHANGE_CHANCE = 0.03
    private const val RADIUS_JITTER = 0.04

    /** Smallest view offset an ambush spawn may use, in degrees — never inside peripheral vision. */
    private const val AMBUSH_MIN_OFFSET = 120.0

    /** Ticks the entity's interpolation spreads each step over. */
    private const val LERP_STEPS = 2
}
