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
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.FactorAngleSmooth
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.component1
import net.ccbluex.liquidbounce.utils.math.component2
import net.minecraft.world.phys.Vec2
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * Chaotic — human-motor-model rotation. Instead of stacking random multipliers on a factor curve,
 * it simulates *how a person actually aims*, with every stage of the loop randomized:
 *
 * **Perception**
 *  - *Reaction latency*: a target jump bigger than [saccadeThreshold] is not answered instantly —
 *    the aim keeps flying toward the old perceived target for a sampled 1-3 tick reaction window.
 *  - *Smooth pursuit*: small target motion is tracked continuously, but through a lagged lerp
 *    with a per-tick sampled gain — the crosshair always trails a live target slightly.
 *
 * **Motion** — humans move in discrete ballistic sub-movements, not continuous factor decay:
 *  - Each sub-movement follows the *minimum-jerk* velocity profile (10t³−15t⁴+6t⁵): slow start,
 *    fast middle, soft landing. Duration is sampled per movement and grows with distance.
 *  - The movement aims at the perceived target *plus a planned error* (Weber's law: error scales
 *    with distance, plus a session-persistent overshoot bias along the movement direction). When
 *    a sub-movement lands, a shorter, more precise *correction* movement is planned — the error
 *    shrinks by [errorShrink] per round, producing the classic overshoot→correct oscillation.
 *  - Pitch runs on its own, slightly longer clock than yaw ([pitchLag]) so the path curves
 *    instead of tracing a straight diagonal.
 *
 * **Hand**
 *  - *Tremor*: per-tick Gaussian jitter whose amplitude rises with movement speed.
 *  - *Hesitation*: rare 1-2 tick slowdowns (not full stops) mid-motion.
 *  - *Idle drift*: an Ornstein-Uhlenbeck walk around the target once settled, with a lagged pull
 *    back — the crosshair never sits perfectly still and never locks pixel-perfect.
 *  - *Session personality*: per-axis speed gain and overshoot tendency are rolled once per game
 *    session, so the profile is heavily randomized tick-to-tick yet looks like one consistent
 *    person across a fight instead of a bot re-rolling everything.
 *
 * Combined with the hitbox-fanning aim-point picker in KillAura, the goal is minimum misses with
 * maximum aim-profile variance.
 */
class ChaoticAngleSmooth(parent: ModeValueGroup<*>) : FactorAngleSmooth("Chaotic", parent) {

    override val prefersFannedAimPoint: Boolean get() = true

    // --- Perception ---
    private val reactionTicks by intRange("ReactionTicks", 1..3, 0..10, "ticks")
    private val saccadeThreshold by float("SaccadeThreshold", 12f, 3f..60f, "°")
    private val pursuitGain by floatRange("PursuitGain", 0.55f..0.85f, 0.1f..1f)

    // --- Sub-movements ---
    private val saccadeTicks by intRange("SaccadeTicks", 3..6, 2..12, "ticks")
    private val correctionTicks by intRange("CorrectionTicks", 2..4, 1..8, "ticks")
    private val pitchLag by intRange("PitchLag", 0..2, 0..4, "ticks")

    // --- Aim error (fraction of movement distance, Weber-scaled) ---
    private val aimError by floatRange("AimError", 0.04f..0.10f, 0f..0.3f)
    private val errorShrink by float("ErrorShrink", 0.30f, 0.05f..0.8f)
    private val overshootTendency by float("OvershootTendency", 0.05f, 0f..0.2f)

    // --- Session personality: how far the per-session speed gain may deviate from 1.0 ---
    private val personalityWarp by float("PersonalityWarp", 0.10f, 0f..0.3f)

    private inner class Tremor : ToggleableValueGroup(this, "Tremor", true) {
        val amplitude by float("Amplitude", 0.05f, 0f..0.5f, "°")
        val perDegree by float("PerDegree", 0.02f, 0f..0.2f)
    }

    private inner class Hesitation : ToggleableValueGroup(this, "Hesitation", true) {
        val ratePerSecond by float("RatePerSecond", 0.6f, 0f..4f)
        val strength by floatRange("Strength", 0.15f..0.45f, 0f..1f, "×")
        val ticks by intRange("Ticks", 1..2, 1..4, "ticks")
    }

    private inner class IdleDrift : ToggleableValueGroup(this, "IdleDrift", true) {
        val maxYaw by float("MaxYaw", 1.6f, 0f..8f, "°")
        val maxPitch by float("MaxPitch", 0.9f, 0f..8f, "°")
        val stepStrength by float("StepStrength", 0.16f, 0.01f..2f, "°")
        val meanReversion by float("MeanReversion", 0.08f, 0f..1f)
        val pull by floatRange("Pull", 0.18f..0.35f, 0.05f..1f)
    }

    private val tremor = tree(Tremor())
    private val hesitation = tree(Hesitation())
    private val idleDrift = tree(IdleDrift())

    // Session personality — rolled once per game session.
    private val gainYaw: Float
    private val gainPitch: Float
    private val overshootBias: Float

    init {
        val r = ThreadLocalRandom.current()
        gainYaw = 1f + (r.nextFloat() - 0.5f) * 2f * personalityWarp
        gainPitch = 1f + (r.nextFloat() - 0.5f) * 2f * personalityWarp
        // Humans overshoot fast flicks more often than they undershoot — bias is one-sided.
        overshootBias = r.nextFloat() * overshootTendency
    }

    // Perception state
    private var perceived: Rotation? = null
    private var lastActual: Rotation? = null
    private var reactLeft = 0

    // Sub-movement state
    private var planTick = 0
    private var planYawTicks = 0
    private var planPitchTicks = 0
    private var errYaw = 0f
    private var errPitch = 0f
    private var correctionDepth = 0

    // Hand state
    private var hesitLeft = 0
    private var hesitMul = 1f
    private var driftYaw = 0f
    private var driftPitch = 0f

    private var lastCallAt = 0L

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val rng = ThreadLocalRandom.current()

        // A gap in processing means the aim was released — start a fresh perception/plan cycle.
        val now = System.nanoTime()
        if (now - lastCallAt > STALE_NANOS) {
            resetState()
        }
        lastCallAt = now

        updatePerception(rng, currentRotation, targetRotation)
        val aim = perceived ?: targetRotation

        // Plan lifecycle: land the current sub-movement, then either correct or settle.
        if (planTick >= max(planYawTicks, planPitchTicks)) {
            val remaining = currentRotation.angleTo(aim)
            if (remaining > SETTLE_DEG) {
                startPlan(rng, currentRotation, aim, correction = correctionDepth > 0)
            } else {
                return idleTick(rng, currentRotation, aim)
            }
        }

        val virtual = Rotation(aim.yaw + errYaw, aim.pitch + errPitch)
        val delta = currentRotation.rotationDeltaTo(virtual)
        var stepYaw = axisStep(delta.deltaYaw, planTick, planYawTicks) * gainYaw
        var stepPitch = axisStep(delta.deltaPitch, planTick, planPitchTicks) * gainPitch
        planTick++

        // Hesitation: brief mid-motion slowdown, never a dead stop.
        if (hesitation.enabled) {
            if (hesitLeft > 0) {
                hesitLeft--
            } else if (rng.nextFloat() < hesitation.ratePerSecond / 20f) {
                hesitLeft = hesitation.ticks.random()
                hesitMul = hesitation.strength.random()
            }
            if (hesitLeft > 0) {
                stepYaw *= hesitMul
                stepPitch *= hesitMul
            }
        }

        // Tremor: physiological jitter, louder while the hand moves fast.
        var tremorYaw = 0f
        var tremorPitch = 0f
        if (tremor.enabled) {
            tremorYaw = rng.nextGaussian().toFloat() * (tremor.amplitude + tremor.perDegree * abs(stepYaw))
            tremorPitch = rng.nextGaussian().toFloat() * (tremor.amplitude + tremor.perDegree * abs(stepPitch)) * 0.8f
        }

        ModuleDebug.debugParameter(this, "PlanTick", planTick)
        ModuleDebug.debugParameter(this, "CorrectionDepth", correctionDepth)
        ModuleDebug.debugParameter(this, "ReactLeft", reactLeft)
        ModuleDebug.debugParameter(this, "ErrYaw", errYaw)
        ModuleDebug.debugParameter(this, "ErrPitch", errPitch)

        return Rotation(
            currentRotation.yaw + stepYaw + tremorYaw,
            (currentRotation.pitch + stepPitch + tremorPitch).coerceIn(-90f, 90f)
        )
    }

    /**
     * Delayed-and-lagged target perception. Big jumps go through a sampled reaction window during
     * which the old perceived target stays in effect; small motion is tracked with a lagged lerp.
     */
    private fun updatePerception(rng: ThreadLocalRandom, currentRotation: Rotation, actual: Rotation) {
        val previous = perceived
        if (previous == null) {
            perceived = actual
            lastActual = actual
            startPlan(rng, currentRotation, actual, correction = false)
            return
        }

        if (reactLeft > 0) {
            reactLeft--
            if (reactLeft == 0) {
                perceived = actual
                startPlan(rng, currentRotation, actual, correction = false)
            }
        } else {
            val jump = lastActual?.angleTo(actual) ?: 0f
            if (jump > saccadeThreshold) {
                reactLeft = reactionTicks.random()
                if (reactLeft == 0) {
                    perceived = actual
                    startPlan(rng, currentRotation, actual, correction = false)
                }
                // else: keep flying toward the stale perceived target until the reaction expires
            } else {
                val gain = pursuitGain.random()
                val d = previous.rotationDeltaTo(actual)
                perceived = Rotation(
                    previous.yaw + d.deltaYaw * gain,
                    (previous.pitch + d.deltaPitch * gain).coerceIn(-90f, 90f)
                )
            }
        }
        lastActual = actual
    }

    /**
     * Plans a ballistic sub-movement toward [aim]: samples its duration (longer for bigger flicks,
     * pitch on a lagged clock) and its intentional landing error. Fresh saccades get the full
     * Weber-scaled error plus the session overshoot bias; each correction round shrinks it by
     * [errorShrink], so the aim spirals onto the target instead of snapping.
     */
    private fun startPlan(rng: ThreadLocalRandom, currentRotation: Rotation, aim: Rotation, correction: Boolean) {
        val delta = currentRotation.rotationDeltaTo(aim)
        val dist = delta.length()

        val baseTicks = if (correction) correctionTicks.random() else saccadeTicks.random()
        planYawTicks = baseTicks + (dist / 45f).toInt().coerceAtMost(4)
        planPitchTicks = planYawTicks + pitchLag.random()
        planTick = 0

        val depth = if (correction) correctionDepth else 0
        val shrink = errorShrink.pow(depth)
        val sigma = (aimError.random() * dist).coerceAtMost(6f)
        errYaw = (rng.nextGaussian().toFloat() * sigma + delta.deltaYaw * overshootBias) * shrink
        errPitch = (rng.nextGaussian().toFloat() * sigma * 0.7f + delta.deltaPitch * overshootBias) * shrink
        correctionDepth = (depth + 1).coerceAtMost(4)
    }

    /**
     * Settled on target: Ornstein-Uhlenbeck drift around the aim point with a lagged, per-tick
     * sampled pull — micro-tracking wobble instead of a pixel-perfect lock.
     */
    private fun idleTick(rng: ThreadLocalRandom, currentRotation: Rotation, aim: Rotation): Rotation {
        correctionDepth = 0

        if (idleDrift.enabled) {
            driftYaw = ((1f - idleDrift.meanReversion) * driftYaw +
                rng.nextGaussian().toFloat() * idleDrift.stepStrength)
                .coerceIn(-idleDrift.maxYaw, idleDrift.maxYaw)
            driftPitch = ((1f - idleDrift.meanReversion) * driftPitch +
                rng.nextGaussian().toFloat() * idleDrift.stepStrength)
                .coerceIn(-idleDrift.maxPitch, idleDrift.maxPitch)
        } else {
            driftYaw = 0f
            driftPitch = 0f
        }

        val virtual = Rotation(aim.yaw + driftYaw, aim.pitch + driftPitch)
        val delta = currentRotation.rotationDeltaTo(virtual)
        val pull = if (idleDrift.enabled) idleDrift.pull.random() else 0.3f
        val tremorYaw = if (tremor.enabled) rng.nextGaussian().toFloat() * tremor.amplitude else 0f
        val tremorPitch = if (tremor.enabled) rng.nextGaussian().toFloat() * tremor.amplitude * 0.8f else 0f

        ModuleDebug.debugParameter(this, "DriftYaw", driftYaw)
        ModuleDebug.debugParameter(this, "DriftPitch", driftPitch)

        return Rotation(
            currentRotation.yaw + delta.deltaYaw * pull + tremorYaw,
            (currentRotation.pitch + delta.deltaPitch * pull + tremorPitch).coerceIn(-90f, 90f)
        )
    }

    /**
     * One tick of a minimum-jerk sub-movement, re-aimed at the live remaining delta so it tracks
     * moving targets: the fraction of the remaining distance covered this tick is the min-jerk
     * profile weight of this tick over the profile weight still outstanding.
     */
    private fun axisStep(remaining: Float, tick: Int, total: Int): Float {
        if (total <= 0 || tick >= total) return 0f
        val t0 = tick.toFloat() / total
        val t1 = (tick + 1).toFloat() / total
        val outstanding = 1f - minJerk(t0)
        if (outstanding < 1e-4f) return remaining
        return remaining * (minJerk(t1) - minJerk(t0)) / outstanding
    }

    /** Minimum-jerk position profile: s(t) = 10t³ − 15t⁴ + 6t⁵, the velocity bell of human reaches. */
    private fun minJerk(t: Float): Float = t * t * t * (10f - 15f * t + 6f * t * t)

    private fun resetState() {
        perceived = null
        lastActual = null
        reactLeft = 0
        planTick = 0
        planYawTicks = 0
        planPitchTicks = 0
        errYaw = 0f
        errPitch = 0f
        correctionDepth = 0
        hesitLeft = 0
        driftYaw = 0f
        driftPitch = 0f
    }

    /**
     * Conservative average of the plan-based motion (reaction window + min-jerk sub-movements),
     * only used for tick estimation via [calculateTicks] — [process] is fully overridden.
     */
    override fun calculateFactors(
        rotationTarget: RotationTarget?,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Vec2 {
        val (yawDiff, pitchDiff) = currentRotation.rotationDeltaTo(targetRotation)
        return Vec2(
            abs(yawDiff) * 0.28f + 0.35f,
            abs(pitchDiff) * 0.24f + 0.30f
        )
    }

    private companion object {
        /** Remaining angle below which a landed sub-movement counts as settled. */
        private const val SETTLE_DEG = 0.8f

        /** Processing gap after which the perception/plan state is considered stale. */
        private const val STALE_NANOS = 250_000_000L // 250 ms ≈ 5 ticks
    }

}
