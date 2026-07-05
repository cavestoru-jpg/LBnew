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

package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget.ElytraRotationProcessor.ignoreKillAura
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.aiming.features.processors.RotationProcessor
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.world.entity.LivingEntity

internal object ElytraRotationProcessor : ValueGroup("Rotations"), RotationProcessor, EventListener {
    internal val ignoreKillAura by boolean("IgnoreKillAuraRotation", true)
    internal val look by boolean("Look", false)

    override val running: Boolean
        get() = super.running && ModuleElytraTarget.target != null

    override fun parent() = ModuleElytraTarget

    private const val ROTATION_UPDATE_INTERVAL = 20L // Update at most every 20ms (50 times per second)

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        // Instant rotation - no smoothing for maximum accuracy
        return targetRotation
    }

    private var lastRotationUpdate: Long = 0

    @Suppress("unused")
    private val rotationsUpdate = handler<RotationUpdateEvent> {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastRotationUpdate < ROTATION_UPDATE_INTERVAL) {
            return@handler
        }
        lastRotationUpdate = currentTime

        val target = ModuleElytraTarget.target ?: return@handler

        val correction = if (look) {
            MovementCorrection.CHANGE_LOOK
        } else {
            MovementCorrection.STRICT
        }

        calculateRotation(target).let {
            RotationManager.setRotationTarget(
                /*
                 * Don't use the [RotationsValueGroup] because I need to superfast rotations.
                 * Without any setting and angle smoothing
                 */
                plan = RotationTarget(
                    rotation = it,
                    entity = target,
                    processors = listOf(ElytraRotationProcessor),
                    ticksUntilReset = 5, // Increased to keep rotations longer
                    resetThreshold = 1f, // Decreased to reset faster when needed
                    considerInventory = true,
                    movementCorrection = correction
                ),
                priority = Priority.IMPORTANT_FOR_USAGE_3,
                provider = ModuleElytraTarget
            )
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun calculateRotation(target: LivingEntity): Rotation {
        // Aim directly at target's eyes without any jitter or prediction
        return Rotation.lookingAt(target.eyePosition, player.eyePosition)
    }
}
