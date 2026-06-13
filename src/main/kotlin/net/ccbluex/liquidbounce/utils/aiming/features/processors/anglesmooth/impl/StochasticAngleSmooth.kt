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
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Heavy-randomization rotation with 10 independent layers of per-tick variance so two attacks
 * rarely share a turn profile:
 *
 *  1. **Speed** — yaw/pitch turn-percent sampled per tick from a range.
 *  2. **Direction-change boost** — extra factor when the rotation target moves.
 *  3. **Continuous velocity curve** — power curve v(t) = 0.08 + response·t^power, no switch,
 *     no discontinuity, monotonically increasing (faster for flicks, slower for settlement).
 *  4. **Micro noise** — sign-flipped uniform offset on the target rotation per tick.
 *  5. **Gaussian drift** — Ornstein-Uhlenbeck walk so the aim never sits perfectly still.
 *  6. **Directional inertia** — lag-1 autocorrelation on movement direction (white→pink DPS).
 *  7. **Session accel curve** — persistent per-session speed warping (anti-fingerprinting).
 *  8. **Overcorrection bursts** — damped post-arrival oscillation (1.8 micro-overshoot).
 *  9. **Grip-change** — rare 1-2 tick micro-pauses with resume boost (human re-grab).
 * 10. **Ping-jitter** — slow sine speed modulation (server-tick phase-wander aliasing).
 *
 * Combined with the hitbox-fanning aim-point picker in KillAura, the goal is "minimum misses with
 * maximum aim-profile variance".
 */
class StochasticAngleSmooth(parent: ModeValueGroup<*>) : FactorAngleSmooth("Stochastic", parent) {

    override val prefersFannedAimPoint: Boolean get() = true

    // --- Layer 1: per-tick speed jitter ---
    private val horizontalSpeed by intRange("HorizontalSpeed", 50..95, 1..100, "%")
    private val verticalSpeed by intRange("VerticalSpeed", 22..65, 1..100, "%")

    // --- Layer 2: direction-change boost jitter ---
    private val directionChangeBoost by intRange("DirectionChangeBoost", 55..100, 0..100, "%")

    // --- Layer 3: continuous velocity curve (replaces the broken sigmoid/bezier switch) ---
    // The old sigmoid was near-constant (22% variation), the bezier had inverted distance-speed
    // relationship (slow when far, fast when close), and the switch between them at the midpoint
    // created a ~2× speed discontinuity. Replaced with an exponential saturation curve:
    //   t = 1 - exp(-steepness · angle)
    //   speed = floor + (ceiling - floor) · t
    // This is exponentially sensitive at small angles (where 1.8 tracking lives, 5-30°) and
    // saturates for flicks (>50°), so the velocity profile has maximum dynamic range exactly in
    // the combat-relevant band. The linear `angle/180` normalisation was losing ~90% of the
    // signal in 1.8 tracking range (5° → t=0.028 — near zero).
    // Floor re-rolled per tick (range) for per-tick jitter around the base velocity.
    private val speedFloor by floatRange("SpeedFloor", 0.25f..0.35f, 0.10f..0.50f)
    private val speedCeiling by floatRange("SpeedCeiling", 0.80f..0.95f, 0.55f..1.0f)
    private val angleSteepness by float("AngleSteepness", 0.09f, 0.03f..0.20f)
    // Multiply the yaw ceiling to get the pitch ceiling so pitch is always slower (realistic).
    private val pitchCeilingMul by float("PitchCeilingMul", 0.70f, 0.50f..0.90f)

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

    private val inertia = tree(Inertia())
    private val accelCurve = tree(AccelCurve())
    private val overcorrection = tree(Overcorrection())
    private val gripChange = tree(GripChange())
    private val pingJitter = tree(PingJitter())

    // Session-persistent state (initialized once in init { ... })
    private val sessionGainYaw: Float
    private val sessionGainPitch: Float
    private var pingPhase = 0.0
    private var pingFreq = 0.0

    init {
        // Session-persistent mouse acceleration curve.
        val r = ThreadLocalRandom.current()
        sessionGainYaw = 1f + (r.nextFloat() - 0.5f) * 2f * accelCurve.warping
        sessionGainPitch = 1f + (r.nextFloat() - 0.5f) * 2f * accelCurve.warping
        // Ping-jitter: random phase and slow frequency once per session.
        pingPhase = r.nextDouble() * 2.0 * Math.PI
        pingFreq = 0.02 + r.nextDouble() * 0.05 // 0.02-0.07 rad/tick
    }

    // drift OU state
    private var driftYaw = 0f
    private var driftPitch = 0f

    // --- NEW FEATURE 1: Directional inertia ---
    // Hand inertia: the direction you moved last tick is correlated with the next tick's direction.
    // Without this, per-tick independent speed re-rolls produce zero lag-1 autocorrelation — white
    // spectrum on direction, instantly flagged by any anticheat with autocovariance analysis.
    private inner class Inertia : ToggleableValueGroup(this, "Inertia", true) {
        val strength by float("Strength", 0.40f, 0f..0.8f)
    }
    private var prevStepYaw = 0f
    private var prevStepPitch = 0f

    // --- NEW FEATURE 2: Session-persistent acceleration curve ---
    // Every human has a unique mouse acceleration profile (driver settings, DPI, Windows EPP). We
    // pick one randomly ONCE per session and hold it constant — it gives this "player" a stable
    // identity signature that anti-fingerprinting classifiers see as a consistent person, not a bot
    // that re-randomises everything every path.
    private inner class AccelCurve : ToggleableValueGroup(this, "AccelCurve", true) {
        // How strong the nonlinear warping is (0=linear, higher=more curvature)
        val warping by float("Warping", 0.12f, 0f..0.3f)
    }

    // --- NEW FEATURE 3: Damped overcorrection bursts ---
    // Real 1.8 aim (high CPS) overshoots micro-pixels and corrects back in 2-4 ticks with
    // exponentially decaying oscillation. Pure "arrive and stop" is bot-like.
    private inner class Overcorrection : ToggleableValueGroup(this, "Overcorrection", true) {
        // Chance per tick (while near target) to trigger a burst
        val chance by float("Chance", 0.10f, 0f..0.3f)
        // Starting amplitude of the oscillation (degrees)
        val strength by floatRange("Strength", 0.15f..0.40f, 0f..2f, "°")
        // Decay factor per tick (0.4 = halves every ~1.5 ticks)
        val decay by float("Decay", 0.55f, 0.3f..0.8f)
        // Max burst length in ticks
        val maxTicks by int("MaxTicks", 4, 2..8)
    }
    private var burstTicks = 0
    private var burstPolarity = 0f // ±1 sign flips each tick in the burst

    // --- NEW FEATURE 4: Grip-change / cursor re-grab ---
    // A real player occasionally "re-grabs" the mouse — 1-2 tick pause, then resumes slightly
    // faster from a slightly different position. Pure uninterrupted motion for 30+ seconds is
    // a strong "this is a program" tell.
    private inner class GripChange : ToggleableValueGroup(this, "GripChange", true) {
        val ratePerSecond by float("RatePerSecond", 0.04f, 0f..0.15f)
        val pauseTicks by intRange("PauseTicks", 1..2, 1..3, "ticks")
        val resumeBoost by float("ResumeBoost", 1.25f, 1.0f..1.6f, "×")
    }
    private var gripPauseLeft = 0
    private var gripBoostMul = 1f

    // --- NEW FEATURE 5: Ping-jitter (server-tick phase wander) ---
    // Real players are not synchronised to the server tick loop. A slow sinusoidal modulation of
    // per-tick speed creates the "aliasing" pattern a real desynchronised player produces when the
    // server reads their rotation at 20 Hz but their hand moves at arbitrary phase.
    private inner class PingJitter : ToggleableValueGroup(this, "PingJitter", true) {
        val amplitude by float("Amplitude", 0.08f, 0f..0.25f, "±×")
    }



    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val rng = ThreadLocalRandom.current()

        // Step the drift OU walk once per process tick.
        if (drift.enabled) {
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

        // --- Grip-change: micro-pause with soft idle drift ---
        if (gripChange.enabled) {
            if (gripPauseLeft > 0) {
                gripPauseLeft--
                // During the pause, emit a soft idle-wobble (drift keeps updating, so the
                // crosshair isn't dead still — a real hand still micro-drifts during a re-grab).
                val idleWobble = 0.03f * rng.nextGaussian().toFloat()
                return Rotation(
                    currentRotation.yaw + idleWobble,
                    currentRotation.pitch + driftPitch * 0.3f
                )
            }
            // Randomly trigger a new grip — probability per second scaled to this tick.
            if (rng.nextFloat() < gripChange.ratePerSecond / 20f) {
                gripPauseLeft = gripChange.pauseTicks.random()
                gripBoostMul = gripChange.resumeBoost
            }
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

        var (hFactor, vFactor) = calculateFactors(rotationTarget, currentRotation, noisyTarget)

        // --- Session-persistent accel curve: nonlinear warping of the raw speed factors ---
        if (accelCurve.enabled) {
            hFactor *= sessionGainYaw
            vFactor *= sessionGainPitch
        }

        // --- Directional inertia: lerp this step toward the previous tick's step direction ---
        if (inertia.enabled && rotationTarget != null) {
            val s = inertia.strength
            hFactor = hFactor * (1f - s) + prevStepYaw * s
            vFactor = vFactor * (1f - s) + prevStepPitch * s
        }

        // --- Ping-jitter: slow sinusoidal speed modulation (server-tick phase wander) ---
        if (pingJitter.enabled && pingJitter.amplitude > 0f) {
            pingPhase += pingFreq
            val pingMul = 1f + sin(pingPhase).toFloat() * pingJitter.amplitude
            hFactor *= pingMul
            vFactor *= pingMul
        }

        // --- Grip resume boost: faster for a tick after a pause ---
        if (gripBoostMul > 1f) {
            hFactor *= gripBoostMul
            vFactor *= gripBoostMul
            gripBoostMul = 1f
        }

        var result = currentRotation.towardsLinear(noisyTarget, hFactor, vFactor)

        // --- Damped overcorrection burst: post-motion micro-oscillation ---
        if (overcorrection.enabled && rotationTarget != null) {
            if (burstTicks > 0) {
                burstTicks--
                val amplitude = overcorrection.strength.random() *
                    overcorrection.decay.pow(burstTicks.toFloat() + 1f)
                burstPolarity = -burstPolarity // flip sign each tick → oscillation
                val offset = amplitude * burstPolarity
                result = Rotation(result.yaw + offset, result.pitch + offset * 0.7f)
            } else if (rng.nextFloat() < overcorrection.chance) {
                // Trigger a new burst only when close to the target (small remaining delta).
                val remaining = result.angleTo(noisyTarget)
                if (remaining < 4f) {
                    burstTicks = (1..overcorrection.maxTicks).random()
                    burstPolarity = if (rng.nextBoolean()) 1f else -1f
                }
            }
        }

        // Store this tick's step for next-tick inertia (use the factor-derived step, not post-burst).
        if (inertia.enabled) {
            val delta = currentRotation.rotationDeltaTo(result)
            prevStepYaw = delta.deltaYaw
            prevStepPitch = delta.deltaPitch
        }

        ModuleDebug.debugParameter(this, "GripPauseLeft", gripPauseLeft)
        ModuleDebug.debugParameter(this, "BurstTicks", burstTicks)
        return result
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

        // Layer 3: per-tick floor + ceiling re-roll, separate yaw/pitch ceilings.
        val floor = speedFloor.random()
        val yawCeiling = speedCeiling.random()
        val pitchCeiling = yawCeiling * pitchCeilingMul

        ModuleDebug.debugParameter(this, "Floor", floor)
        ModuleDebug.debugParameter(this, "YawCeiling", yawCeiling)
        ModuleDebug.debugParameter(this, "PitchCeiling", pitchCeiling)

        // turnSpeed still modulates (yaw faster than pitch, per-axis jitter), but with a high
        // floor so it barely attenuates: turnSpeed ∈ [0.50, 0.95] maps to [0.90, 0.99].
        val horizontalFactor = calculateFactor(
            abs(yawDiff), horizontalSpeedValue.coerceIn(0f, 1f), directionChange, floor, yawCeiling
        )
        val verticalFactor = calculateFactor(
            abs(pitchDiff), verticalSpeedValue.coerceIn(0f, 1f), directionChange, floor, pitchCeiling
        )

        // Multiplied by the per-axis difference so [towardsLinear] gets an absolute degree budget.
        return Vec2(horizontalFactor * abs(yawDiff), verticalFactor * abs(pitchDiff))
    }

    /**
     * Exponential saturation curve replacing the old sigmoid/bezier switch.
     *
     * `t = 1 - exp(-steepness·angle)` is maximally sensitive at small angles (where 1.8 tracking
     * lives, 5–30°) and saturates for flicks (>50°), while the old `angle/180` linear
     * normalisation compressed 90 % of dynamic range below 0.17.
     *
     * `turnSpeed` is kept as a light modulation layer: remapped from 0.50–0.95 → 0.90–0.99,
     * so it adds ~10 % per-tick jitter without becoming the main attenuator.
     */
    private fun calculateFactor(
        rotationDifference: Float,
        turnSpeed: Float,
        directionChange: Float,
        floor: Float,
        ceiling: Float,
    ): Float {
        val t = (1f - exp(-angleSteepness * rotationDifference)).coerceIn(0f, 1f)
        val base = floor + (ceiling - floor) * t
        // Light turnSpeed modulation: high floor, low range — ~10 % jitter.
        val speedMul = 0.85f + 0.15f * turnSpeed
        return (base * speedMul + directionChange * (1f - t)).coerceIn(0f, 1f)
    }

    private fun Float.withRandomSign(): Float = if (Random.nextBoolean()) this else -this

}
