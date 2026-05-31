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
package net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.impl

import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.FactorAngleSmooth
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.component1
import net.ccbluex.liquidbounce.utils.math.component2
import net.minecraft.world.phys.Vec2
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

/**
 * Heavy-randomization rotation tuned to behave like Interpolation but with five independent
 * layers of per-tick variance, so two attacks rarely share a turn profile:
 *
 *  1. **Speed** — yaw/pitch turn-percent sampled per tick from a range.
 *  2. **Direction-change boost** — when the previous rotation target differs from the current,
 *      add an extra random factor scaled by the angle change.
 *  3. **Sigmoid midpoint jitter** — the bezier/sigmoid handover point is rerolled per tick.
 *  4. **Micro noise** — small sign-flipped uniform offset added to the target rotation per tick.
 *  5. **Gaussian drift** — slow Ornstein-Uhlenbeck random walk (mean reverts to 0) layered on
 *      the target so the aim never sits perfectly still.
 *
 * Combined with the hitbox-fanning aim-point picker in KillAura, the goal is "minimum misses with
 * maximum aim-profile variance".
 */
class StochasticAngleSmooth(parent: ModeValueGroup<*>) : FactorAngleSmooth("Stochastic", parent) {

    // --- Layer 1: per-tick speed jitter ---
    private val horizontalSpeed by intRange("HorizontalSpeed", 50..95, 1..100, "%")
    private val verticalSpeed by intRange("VerticalSpeed", 22..65, 1..100, "%")

    // --- Layer 2: direction-change boost jitter ---
    private val directionChangeBoost by intRange("DirectionChangeBoost", 55..100, 0..100, "%")

    // --- Layer 3: sigmoid midpoint jitter ---
    private val midpointJitter by floatRange("MidpointJitter", 0.18f..0.55f, 0.05f..0.95f)

    // --- Layer 4: micro-noise (applied to target) ---
    private inner class MicroNoise : ToggleableValueGroup(this, "MicroNoise", true) {
        val yaw by floatRange("Yaw", 0.08f..0.6f, 0f..5f, "°")
        val pitch by floatRange("Pitch", 0.04f..0.4f, 0f..5f, "°")
    }

    // --- Layer 5: Gaussian drift (OU walk) ---
    private inner class Drift : ToggleableValueGroup(this, "Drift", true) {
        val maxYaw by float("MaxYaw", 2.5f, 0f..10f, "°")
        val maxPitch by float("MaxPitch", 1.4f, 0f..10f, "°")
        val stepStrength by float("StepStrength", 0.18f, 0.01f..2f, "°")
        val meanReversion by float("MeanReversion", 0.06f, 0f..1f)
    }

    private val microNoise = tree(MicroNoise())
    private val drift = tree(Drift())

    // drift OU state
    private var driftYaw = 0f
    private var driftPitch = 0f

    private class Sigmoid {
        fun transform(t: Float): Float = 1f / (1f + exp(-0.5f * (t - 0.3f)))
    }

    private class Bezier {
        fun transform(start: Float, end: Float, t: Float): Float =
            (1f - t) * (1f - t) * start + 2f * (1f - t) * t * 1f + t * t * end
    }

    private val sigmoid = Sigmoid()
    private val bezier = Bezier()

    /**
     * Override [process] so we can inject layer-4 / layer-5 noise into the *target* rotation
     * before the factor pipeline runs. That way the noise compounds with the speed jitter from
     * [calculateFactors] without us having to fork [towardsLinear].
     */
    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        // Step the drift OU walk once per process tick.
        if (drift.enabled) {
            val rng = ThreadLocalRandom.current()
            driftYaw = ((1f - drift.meanReversion) * driftYaw +
                rng.nextGaussian().toFloat() * drift.stepStrength)
                .coerceIn(-drift.maxYaw, drift.maxYaw)
            driftPitch = ((1f - drift.meanReversion) * driftPitch +
                rng.nextGaussian().toFloat() * drift.stepStrength)
                .coerceIn(-drift.maxPitch, drift.maxPitch)
        } else {
            driftYaw = 0f
            driftPitch = 0f
        }

        val noiseYaw = (if (microNoise.enabled) microNoise.yaw.random().withRandomSign() else 0f) + driftYaw
        val noisePitch = (if (microNoise.enabled) microNoise.pitch.random().withRandomSign() else 0f) + driftPitch

        ModuleDebug.debugParameter(this, "NoiseYaw", noiseYaw)
        ModuleDebug.debugParameter(this, "NoisePitch", noisePitch)
        ModuleDebug.debugParameter(this, "DriftYaw", driftYaw)
        ModuleDebug.debugParameter(this, "DriftPitch", driftPitch)

        val noisyTarget = Rotation(
            targetRotation.yaw + noiseYaw,
            targetRotation.pitch + noisePitch
        )

        val (horizontalFactor, verticalFactor) = calculateFactors(rotationTarget, currentRotation, noisyTarget)
        return currentRotation.towardsLinear(noisyTarget, horizontalFactor, verticalFactor)
    }

    override fun calculateFactors(
        rotationTarget: RotationTarget?,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Vec2 {
        val (yawDiff, pitchDiff) = currentRotation.rotationDeltaTo(targetRotation)
        ModuleDebug.debugParameter(this, "Yaw Diff", yawDiff)
        ModuleDebug.debugParameter(this, "Pitch Diff", pitchDiff)

        val directionChange = RotationManager.previousRotationTarget.takeIf { rotationTarget != null }?.run {
            normalizeDirectionChange(rotation.angleTo(targetRotation)) *
                (directionChangeBoost.random().toFloat() / 100.0f)
        } ?: 0f
        ModuleDebug.debugParameter(this, "Direction Change", directionChange)

        // Layer 1: sample turn speed per tick (live target only).
        val horizontalSpeedValue = if (rotationTarget != null) {
            horizontalSpeed.random()
        } else {
            horizontalSpeed.first
        }.toFloat() / 100.0f

        val verticalSpeedValue = if (rotationTarget != null) {
            verticalSpeed.random()
        } else {
            verticalSpeed.first
        }.toFloat() / 100.0f

        ModuleDebug.debugParameter(this, "Horizontal Speed", horizontalSpeedValue)
        ModuleDebug.debugParameter(this, "Vertical Speed", verticalSpeedValue)

        // Layer 3: reroll the bezier/sigmoid handover midpoint per tick.
        val midpoint = midpointJitter.random()
        ModuleDebug.debugParameter(this, "Midpoint", midpoint)

        val horizontalFactor = calculateFactor(
            "Yaw", abs(yawDiff), horizontalSpeedValue.coerceIn(0f, 1f), directionChange, midpoint
        )
        val verticalFactor = calculateFactor(
            "Pitch", abs(pitchDiff), verticalSpeedValue.coerceIn(0f, 1f), directionChange, midpoint
        )

        // Multiplied by the per-axis difference so [towardsLinear] gets an absolute degree budget.
        return Vec2(horizontalFactor * abs(yawDiff), verticalFactor * abs(pitchDiff))
    }

    @Suppress("LongParameterList")
    private fun calculateFactor(
        name: String,
        rotationDifference: Float,
        turnSpeed: Float,
        directionChange: Float,
        midpoint: Float,
    ): Float {
        val t = normalizeDirectionChange(rotationDifference)
        ModuleDebug.debugParameter(this, "$name T", t)

        val bezierSpeed = bezier.transform(0.05f, 1f, 1f - t)
        val sigmoidSpeed = sigmoid.transform(t)

        ModuleDebug.debugParameter(this, "$name Bezier", bezierSpeed)
        ModuleDebug.debugParameter(this, "$name Sigmoid", sigmoidSpeed)

        return if (t > midpoint) {
            ModuleDebug.debugParameter(this, "$name R", "Bezier")
            bezierSpeed * turnSpeed
        } else {
            ModuleDebug.debugParameter(this, "$name R", "Sigmoid")
            sigmoidSpeed * (turnSpeed + directionChange).coerceIn(0f, 1f)
        }
    }

    private fun Float.withRandomSign(): Float = if (Random.nextBoolean()) this else -this

}
