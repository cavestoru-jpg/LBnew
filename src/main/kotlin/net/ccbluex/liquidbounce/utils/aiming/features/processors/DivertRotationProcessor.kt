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
package net.ccbluex.liquidbounce.utils.aiming.features.processors

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.kotlin.random
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.absoluteValue
import kotlin.math.sign

/**
 * Divert processor for the CAM_SNAP visible-camera mode.
 *
 * When the aim override expires and the crosshair returns to the player's real (cursor) rotation,
 * this drives the retract instead of a plain AngleSmooth: it steps toward the cursor at a fixed
 * per-tick angular [speed], with an additive [randomness] bias whose sign randomly flips so the
 * retract path meanders rather than tracking a straight line back.
 *
 * It is only run on the divert (reset) path — see [RotationTarget.towards]. On the aim path
 * [process] is a no-op (it returns the target untouched), so it can safely live in the processor
 * list alongside the smoother without affecting the aim phase.
 */
class DivertRotationProcessor(owner: EventListener? = null)
    : ToggleableValueGroup(owner, "Divert", false), RotationProcessor {

    /**
     * Maximum angular speed of the retract toward the cursor, in degrees per tick. Higher = snappier
     * return; lower = slower, more deliberate divert.
     */
    private val speed by float("Speed", 40f, 1f..180f, "°/tick")

    /**
     * Amount of random angular noise injected each tick during the divert, in degrees. The sign
     * randomly flips per tick so the path wobbles around the straight-line return. 0 = straight.
     */
    private val randomness by float("Randomness", 3f, 0f..30f, "°")

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        // No-op on the aim path — the divert step is only emitted from RotationTarget.towards(),
        // which calls this with targetRotation = the cursor rotation and isResetting context.
        if (!this.running) {
            return targetRotation
        }

        val delta = currentRotation.rotationDeltaTo(targetRotation)
        val rng = ThreadLocalRandom.current()

        // Step at most [speed] degrees toward the cursor on each axis, keeping the direction sign.
        fun step(diff: Float): Float = if (diff.absoluteValue <= speed) {
            diff
        } else {
            speed * diff.sign
        }

        // Additive per-tick noise with a random sign (value-noise-ish), scaled by [randomness].
        val noiseYaw = (randomness * rng.nextDouble().toFloat()) * if (rng.nextBoolean()) 1f else -1f
        val noisePitch = (randomness * rng.nextDouble().toFloat()) * if (rng.nextBoolean()) 1f else -1f

        return Rotation(
            currentRotation.yaw + step(delta.deltaYaw) + noiseYaw,
            (currentRotation.pitch + step(delta.deltaPitch) + noisePitch).coerceIn(-90f, 90f)
        )
    }
}
