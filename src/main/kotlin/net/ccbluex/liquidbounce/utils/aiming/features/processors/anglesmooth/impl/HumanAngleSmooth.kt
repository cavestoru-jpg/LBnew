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
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.data.RotationDelta
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.impl.humancurve.BezierPath
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.Easing
import java.util.Random
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural humanized rotation smoother.
 *
 * Builds a fresh Bezier path between the current and target rotation, with random control-point
 * deviation (macro randomization) and per-tick Gaussian jitter (micro randomization), so the
 * trajectory never repeats while still looking smooth.
 *
 * Coexists with [AiAngleSmooth] as a no-setup option — no trained neural model required.
 *
 * Multiple anti-fingerprint layers (all default-off so KillAura hit-rate is unaffected until
 * the user opts in via the corresponding slider):
 *  - **PathSpeedNoise** — gaussian noise on per-tick t-step, so the easing-curve velocity isn't
 *    metronomically uniform.
 *  - **IdleDrift** — when at the target, keep emitting micro-offsets instead of a dead-still
 *    crosshair (a major behaviour-classifier signature).
 *  - **ReactionDelay** — when a target switch causes a path regen with angle > [reactionThreshold],
 *    spend N ticks frozen before motion starts (humans don't react in 1 tick).
 *  - **JitterCoupling** — rotate the (yaw, pitch) jitter pair by a random angle so the noise
 *    isn't axis-aligned (wrist-twist mimicry).
 *  - **TremorAmplitude/Frequency** — low-frequency sine wobble on top of jitter; physiological
 *    hand tremor is a hallmark "real hand" signature.
 *  - **UndershootChance/Strength** — symmetric counterpart to overshoot; sometimes the final
 *    control point lands short of the target, producing a settle-and-correct motion.
 */
class HumanAngleSmooth(
    parent: ModeValueGroup<*>,
) : AngleSmooth("Human", parent, listOf("Humanized", "Procedural")) {

    override val prefersFannedAimPoint: Boolean get() = true

    private val pathPoints by intRange("PathPoints", 8..12, 3..16, "ctrl")
    private val pathCurvature by floatRange("PathCurvature", 0.30f..0.60f, 0.0f..2.0f)
    private val controlNoise by floatRange("ControlNoise", 0.05f..0.15f, 0.0f..1.0f)
    private val pathDuration by intRange("PathDuration", 4..8, 1..40, "ticks")

    /**
     * Fitts's-law shaping of the path duration. Real aim time grows ~logarithmically with the
     * angular distance to the target (MT = a + b·log2(D/W + 1)): [pathDuration] is the baseline
     * `a`, [fittsSlope] is `b`, and [fittsWidth] is the assumed target angular size `W`. This
     * replaces the distance-independent flat window (and the linear distance/speed estimate) with
     * the human log curve, which is far harder to regress than a straight line.
     *
     * HITRATE-NEUTRAL: only changes how many ticks the journey takes; the path still ends exactly
     * on target, duration is floored to the physical minimum so the cap can always reach, and
     * clicks stay raycast-gated.
     */
    private val fittsWidth by float("FittsTargetSize", 6f, 1f..45f, "°")
    private val fittsSlope by float("FittsSlope", 1.4f, 0f..4f)

    /**
     * Per-tick gaussian noise on the t-step (in units of `1/duration`). 0 = original linear-t
     * advance; higher values let the curve velocity gust within a single path, killing the
     * "fixed easing curve" signature without affecting where the path ends.
     */
    private val pathSpeedNoise by floatRange("PathSpeedNoise", 0.15f..0.35f, 0.0f..1.0f)

    private val microJitterYaw by floatRange("MicroJitterYaw", 0.05f..0.25f, 0.0f..2.0f, "°")
    private val microJitterPitch by floatRange("MicroJitterPitch", 0.05f..0.20f, 0.0f..2.0f, "°")

    /**
     * How often (in ticks) to draw a fresh Gaussian jitter sample. `1..1` = every tick (the
     * original behaviour); wider/larger ranges hold the same micro-offset for several ticks,
     * which reads less like 60 Hz "shake" and more like a hand that drifts. Each time the
     * counter elapses, a new random hold-length is drawn from this range.
     */
    private val microJitterInterval by intRange("MicroJitterInterval", 1..1, 1..20, "ticks")

    /**
     * Mixing factor for axis-coupled jitter: 0 = independent yaw/pitch gaussians (original),
     * 1 = fully coupled (the noise pair rotates together by a random angle each sample,
     * mimicking wrist-twist where both axes co-move). Intermediate values blend the two.
     */
    private val jitterCoupling by float("JitterCoupling", 0.6f, 0f..1f)

    /**
     * Colors the micro-jitter spectrum: 0 = white gaussian (flat PSD — a behaviour-classifier
     * "this is RNG" signature), 1 = pink (1/f) noise from a Voss-McCartney generator, which is
     * the spectral fingerprint of real physiological hand tremor. Intermediate values blend.
     *
     * HITRATE-NEUTRAL: only the *spectrum* of the jitter changes; amplitude stays
     * [microJitterYaw]/[microJitterPitch] (normalized to unit variance), and the attack is still
     * raycast-gated, so this never moves the crosshair off the hitbox at click time. Defaults to
     * fully pink because it's free human-realism.
     */
    private val jitterPink by float("JitterPink", 1f, 0f..1f)

    /**
     * Signal-dependent noise (Harris & Wolpert 1998): in biological motor control, noise
     * variance scales with the magnitude of the control signal — fast sweeps are noisier, a
     * settling hand is steady. 0 = constant-amplitude jitter (a bot tell), 1 = jitter fully
     * proportional to instantaneous path speed.
     *
     * HITRATE-POSITIVE: at the settle/decel tail the speed → 0, so jitter shrinks exactly when
     * the crosshair is on the hitbox and about to click — cleaner shots than constant jitter,
     * while reproducing the speed↔noise correlation an ML classifier expects from a real hand.
     */
    private val signalDependentNoise by float("SignalNoise", 0.5f, 0f..1f)

    /**
     * Low-frequency sine-wave wobble layered on top of [microJitterYaw]/[microJitterPitch].
     * Independent random phase, frequency, and amplitude per axis, periodically reseeded so
     * the oscillation never repeats. 0..0 amplitude disables it. Frequency is in radians per
     * tick — `0.05..0.15` corresponds to roughly 0.16..0.48 Hz (a ~6-12 s drift cycle).
     */
    private val tremorAmplitude by floatRange("TremorAmplitude", 0.05f..0.15f, 0.0f..1.0f, "°")
    private val tremorFrequency by floatRange("TremorFrequency", 0.05f..0.15f, 0.01f..1.0f, "rad/t")

    /**
     * When the rotation has converged on the target, instead of returning a dead-still crosshair
     * we add `(jitter + tremor) * IdleDrift` to the output. 0 = perfectly still (bot signature);
     * 1 = full jitter amplitude even at rest.
     */
    private val idleDrift by float("IdleDrift", 0f, 0f..1f, "×")

    private val maxYawSpeed by floatRange("MaxYawSpeed", 30f..50f, 0.0f..180f, "°/t")
    private val maxPitchSpeed by floatRange("MaxPitchSpeed", 15f..25f, 0.0f..180f, "°/t")

    /**
     * Two-tier per-tick speed multiplier on top of the [maxYawSpeed]/[maxPitchSpeed] cap:
     *
     *  - **Outside FOV** (`delta > fovBoostCone/2`): multiplies cap by [fovBoostFactor]; the
     *    boost falls off linearly to ×1 as the target enters the cone. Stops the head from
     *    crawling for seconds when an enemy spawns behind you.
     *  - **Near crosshair** (`delta < closeBoostAngle`): multiplies cap by [closeBoostFactor].
     *    Compensates for fast-moving targets at close range where the default cap is just
     *    barely enough — without it, overcrit chains drift off the hitbox.
     *
     * Setting either factor to `1.0` disables that tier.
     */
    private val fovBoostCone by float("FovBoostCone", 140f, 0.0f..360f, "°")
    private val fovBoostFactor by float("FovBoost", 3.0f, 1.0f..10f, "×")
    private val closeBoostAngle by float("CloseBoostAngle", 10f, 0.0f..45f, "°")
    private val closeBoostFactor by float("CloseBoost", 1.5f, 1.0f..5.0f, "×")

    private val easing by easing("Easing", Easing.QUAD_IN_OUT)

    /**
     * Right-skews the velocity profile: 0 = symmetric easing (peak speed at t=0.5 — a tell, no
     * real flick peaks dead-center), positive = peak speed earlier with a long deceleration tail
     * (the empirical human aim profile — fast ballistic launch, slow homing), negative = peak late.
     *
     * Warps the eased value with an endpoint-preserving power curve (0→0, 1→1), so the path still
     * ends EXACTLY on target — HITRATE-NEUTRAL. Positive skew actually reaches the hitbox
     * neighbourhood *earlier* (you're ahead of schedule mid-path), the tail is just the final
     * sub-hitbox homing, so if anything it clicks sooner.
     */
    private val velocitySkew by float("VelocitySkew", 0.4f, -1f..1f)
    private val regenerateThreshold by float("RegenerateThreshold", 8f, 0.0f..90f, "°")

    /**
     * Pre-motion freeze (in ticks) applied when a fresh path is generated AND the angle to the
     * new target exceeds [reactionThreshold]. Models human reaction latency on target switches.
     * Default `0..0` disables it. During the dwell the head stays where it is (no motion),
     * so it does NOT delay the eventual hit — only the start of the swing.
     */
    private val reactionDelay by intRange("ReactionDelay", 0..0, 0..5, "ticks")
    private val reactionThreshold by float("ReactionThreshold", 60f, 5f..180f, "°")

    private val overshootChance by float("OvershootChance", 0f, 0.0f..1.0f)
    private val overshootStrength by floatRange("OvershootStrength", 0.05f..0.20f, 0.0f..0.5f)

    /**
     * Symmetric counterpart to overshoot: chance that the final control point lands short of
     * the target (factor < 1), producing a settle-and-correct motion. Both undershoot and
     * overshoot rolls share a single uniform draw, so they're mutually exclusive per path.
     */
    private val undershootChance by float("UndershootChance", 0f, 0.0f..1.0f)
    private val undershootStrength by floatRange("UndershootStrength", 0.05f..0.20f, 0.0f..0.5f)

    private var currentPath: BezierPath? = null
    private var pathStartRotation: Rotation? = null
    private var pathPlannedTarget: Rotation? = null
    private var pathTickCounter = 0

    /**
     * Stateful path parameter advanced per tick. When [pathSpeedNoise] is 0 it tracks
     * `pathTickCounter / duration` exactly; with noise it diverges per tick but stays
     * monotonic in [0, 1].
     */
    private var pathT = 0f

    /** Eased value from the previous tick, for the signal-dependent-noise speed proxy. */
    private var prevEased = 0f

    private var heldJitterYaw = 0f
    private var heldJitterPitch = 0f
    private var ticksUntilNextJitter = 0

    private val pinkYaw = PinkNoise(PINK_ROWS)
    private val pinkPitch = PinkNoise(PINK_ROWS)

    private var tremorPhaseYaw = 0.0
    private var tremorPhasePitch = 0.0
    private var tremorFreqYaw = 0.0
    private var tremorFreqPitch = 0.0
    private var tremorAmpYaw = 0f
    private var tremorAmpPitch = 0f
    private var tremorTicksUntilReseed = 0

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        if (currentRotation.approximatelyEquals(targetRotation, NEAR_TARGET_EPS)) {
            invalidatePath()
            return applyIdleDrift(targetRotation)
        }

        ensurePathValid(currentRotation, targetRotation)

        val path = currentPath ?: return targetRotation
        val start = pathStartRotation ?: return targetRotation

        if (pathTickCounter < 1) {
            // Reaction-dwell — hold the current rotation while subtly jittering, so the
            // freeze isn't a frame-perfect stop (which would itself be a signature).
            pathTickCounter++
            return applyIdleDrift(currentRotation)
        }

        val ideal = sampleIdealRotation(path, start)
        pathTickCounter++

        val speedMul = speedMultiplier(currentRotation, targetRotation)
        return currentRotation.towardsLinear(
            ideal,
            maxYawSpeed.random() * speedMul,
            maxPitchSpeed.random() * speedMul,
        )
    }

    private fun applyIdleDrift(rotation: Rotation): Rotation {
        if (idleDrift <= 0f) return rotation
        advanceJitter()
        val (tY, tP) = sampleTremor()
        return Rotation(
            rotation.yaw + (heldJitterYaw + tY) * idleDrift,
            rotation.pitch + (heldJitterPitch + tP) * idleDrift,
        )
    }

    /**
     * Combines the FOV-out-of-cone boost and the close-range boost (both ≥1.0); we keep the
     * larger of the two so the two regimes don't double-stack when they overlap on weird
     * targets (e.g. cone=0).
     */
    private fun speedMultiplier(current: Rotation, target: Rotation): Float {
        val delta = current.angleTo(target)
        val halfCone = fovBoostCone * 0.5f
        val fovMul = if (delta > halfCone && fovBoostFactor > 1f) {
            // Linear ramp from ×fovBoostFactor at delta=180° down to ×1 at delta=halfCone.
            val span = (180f - halfCone).coerceAtLeast(1f)
            val t = ((delta - halfCone) / span).coerceIn(0f, 1f)
            1f + (fovBoostFactor - 1f) * t
        } else {
            1f
        }
        val closeMul = if (delta < closeBoostAngle && closeBoostFactor > 1f && closeBoostAngle > 0f) {
            // Linear ramp from ×closeBoostFactor at delta=0 down to ×1 at delta=closeBoostAngle.
            val t = 1f - (delta / closeBoostAngle).coerceIn(0f, 1f)
            1f + (closeBoostFactor - 1f) * t
        } else {
            1f
        }
        val mul = max(fovMul, closeMul)
        ModuleDebug.debugParameter(this, "AngleToTarget", delta)
        ModuleDebug.debugParameter(this, "SpeedMul", mul)
        return mul
    }

    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        val delta = currentRotation.rotationDeltaTo(targetRotation)
        val distance = currentRotation.angleTo(targetRotation)
        // Fitts (log) duration on top of the baseline window, floored by the physical minimum so
        // we never under-allocate vs. the speed cap. Over-estimates with pathDuration.last to stay
        // in-time; the actual per-path variance is drawn in regeneratePath.
        val base = max(physicalMinTicks(delta), pathDuration.last + fittsExtraTicks(distance))
        val reactionTicks = if (reactionDelay.last > 0 && distance >= reactionThreshold) {
            reactionDelay.last
        } else {
            0
        }
        return (base + reactionTicks).coerceAtLeast(1)
    }

    /** Minimum ticks the [maxYawSpeed]/[maxPitchSpeed] cap needs to physically cover [delta]. */
    private fun physicalMinTicks(delta: RotationDelta): Int {
        val ticksYaw = ceil(abs(delta.deltaYaw) / maxYawSpeed.start.coerceAtLeast(MIN_SPEED)).toInt()
        val ticksPitch = ceil(abs(delta.deltaPitch) / maxPitchSpeed.start.coerceAtLeast(MIN_SPEED)).toInt()
        return max(ticksYaw, ticksPitch)
    }

    /**
     * The `b·log2(D/W + 1)` term of Fitts's law in ticks — extra duration added on top of the
     * [pathDuration] baseline so movement time grows logarithmically with angular distance.
     */
    private fun fittsExtraTicks(distance: Float): Int =
        (fittsSlope * log2(distance / fittsWidth + 1f)).roundToInt().coerceAtLeast(0)

    private fun sampleIdealRotation(path: BezierPath, start: Rotation): Rotation {
        // Monotonic t advance with optional gaussian noise on the per-tick step. Without noise
        // it matches `pathTickCounter / duration` exactly; with noise the velocity gusts but
        // pathT stays clamped to [0, 1] and floored to a tiny positive step so we never stall.
        val step = 1f / path.durationTicks
        val noiseStd = pathSpeedNoise.random() * step
        val actualStep = if (noiseStd > 0f) {
            val n = ThreadLocalRandom.current().nextGaussian().toFloat() * noiseStd
            (step + n).coerceAtLeast(step * MIN_STEP_FACTOR)
        } else {
            step
        }
        pathT = (pathT + actualStep).coerceIn(0f, 1f)

        val eased = applyVelocitySkew(easing.transform(pathT))
        val (yawOffset, pitchOffset) = path.sample(eased)

        // Signal-dependent noise: activity ~ relative path velocity this tick (1.0 = uniform
        // speed). Falls toward 0 at the settle/tails, shrinking jitter when precision matters.
        val activity = (eased - prevEased) * path.durationTicks
        prevEased = eased
        val sdnScale = (1f + (activity - 1f) * signalDependentNoise).coerceAtLeast(SDN_FLOOR)

        ModuleDebug.debugParameter(this, "T", pathT)
        ModuleDebug.debugParameter(this, "T_eased", eased)
        ModuleDebug.debugParameter(this, "PathTick", pathTickCounter)
        ModuleDebug.debugParameter(this, "SDNScale", sdnScale)

        advanceJitter()
        val (tY, tP) = sampleTremor()

        return Rotation(
            start.yaw + yawOffset + (heldJitterYaw + tY) * sdnScale,
            start.pitch + pitchOffset + (heldJitterPitch + tP) * sdnScale,
        )
    }

    /**
     * Endpoint-preserving warp that right-skews (or left-skews) the velocity profile.
     * `skew > 0` raises the eased value (ahead of schedule → peak speed early, long homing tail).
     */
    private fun applyVelocitySkew(e: Float): Float {
        if (velocitySkew == 0f) return e
        val k = 2f.pow(velocitySkew * SKEW_STRENGTH)
        return e.pow(1f / k)
    }

    private fun advanceJitter() {
        if (ticksUntilNextJitter > 0) {
            ticksUntilNextJitter--
            return
        }
        val rng = ThreadLocalRandom.current()
        var gx = rng.nextGaussian().toFloat()
        var gy = rng.nextGaussian().toFloat()
        // Color the spectrum toward 1/f (pink) — flat-white jitter is an ML "RNG" tell.
        if (jitterPink > 0f) {
            val px = pinkYaw.next(rng).toFloat()
            val py = pinkPitch.next(rng).toFloat()
            gx += (px - gx) * jitterPink
            gy += (py - gy) * jitterPink
        }
        if (jitterCoupling > 0f) {
            val theta = rng.nextDouble() * 2.0 * PI
            val c = cos(theta).toFloat()
            val s = sin(theta).toFloat()
            val rx = gx * c - gy * s
            val ry = gx * s + gy * c
            gx += (rx - gx) * jitterCoupling
            gy += (ry - gy) * jitterCoupling
        }
        heldJitterYaw = gx * microJitterYaw.random()
        heldJitterPitch = gy * microJitterPitch.random()
        ticksUntilNextJitter = (microJitterInterval.random() - 1).coerceAtLeast(0)
        ModuleDebug.debugParameter(this, "JitterHold", ticksUntilNextJitter + 1)
        ModuleDebug.debugParameter(this, "JitterYaw", heldJitterYaw)
        ModuleDebug.debugParameter(this, "JitterPitch", heldJitterPitch)
    }

    /**
     * Low-frequency sine-wave wobble. Frequency, amplitude, and starting phase are reseeded
     * roughly every [TREMOR_RESEED_TICKS] so the oscillator's signature drifts on a longer
     * timescale than the per-tick jitter — combined they give white-noise + colored-noise.
     */
    private fun sampleTremor(): Pair<Float, Float> {
        if (tremorAmplitude.endInclusive <= 0f) return 0f to 0f
        if (tremorTicksUntilReseed <= 0) {
            val rng = ThreadLocalRandom.current()
            val jY = TREMOR_FREQ_JITTER_MIN + rng.nextDouble() * TREMOR_FREQ_JITTER_RANGE
            val jP = TREMOR_FREQ_JITTER_MIN + rng.nextDouble() * TREMOR_FREQ_JITTER_RANGE
            tremorFreqYaw = tremorFrequency.random().toDouble() * jY
            tremorFreqPitch = tremorFrequency.random().toDouble() * jP
            tremorAmpYaw = tremorAmplitude.random()
            tremorAmpPitch = tremorAmplitude.random()
            tremorPhaseYaw = rng.nextDouble() * 2.0 * PI
            tremorPhasePitch = rng.nextDouble() * 2.0 * PI
            tremorTicksUntilReseed = TREMOR_RESEED_TICKS
        }
        tremorTicksUntilReseed--
        tremorPhaseYaw += tremorFreqYaw
        tremorPhasePitch += tremorFreqPitch
        val y = sin(tremorPhaseYaw).toFloat() * tremorAmpYaw
        val p = sin(tremorPhasePitch).toFloat() * tremorAmpPitch
        ModuleDebug.debugParameter(this, "TremorYaw", y)
        ModuleDebug.debugParameter(this, "TremorPitch", p)
        return y to p
    }

    private fun ensurePathValid(currentRotation: Rotation, targetRotation: Rotation) {
        val planned = pathPlannedTarget
        val path = currentPath
        val needsRegen = path == null ||
            pathTickCounter >= path.durationTicks ||
            planned == null ||
            planned.angleTo(targetRotation) > regenerateThreshold

        if (needsRegen) {
            regeneratePath(currentRotation, targetRotation)
        }
    }

    private fun regeneratePath(currentRotation: Rotation, targetRotation: Rotation) {
        val delta = currentRotation.rotationDeltaTo(targetRotation)
        val distance = hypot(delta.deltaYaw, delta.deltaPitch).coerceAtLeast(MIN_ARC_DISTANCE)
        val k = pathPoints.random().coerceAtLeast(MIN_CONTROLS)
        // Fitts duration: random baseline + logarithmic growth with distance, floored to the
        // physical minimum so the speed cap can always reach within the window.
        val duration = max(
            pathDuration.random() + fittsExtraTicks(distance),
            physicalMinTicks(delta)
        ).coerceAtLeast(1)
        val macro = Random(System.nanoTime() xor targetRotation.hashCode().toLong())

        // Perpendicular unit vector in (yaw, pitch) space — direction of the arc bulge.
        val perpYaw = -delta.deltaPitch / distance
        val perpPitch = delta.deltaYaw / distance

        // Signed gaussian magnitude → arc curves either side, varies path-to-path.
        val arcMagnitude = macro.nextGaussian().toFloat() * distance * pathCurvature.random()

        val controls = ArrayList<Pair<Float, Float>>(k)
        controls.add(0f to 0f)
        for (i in 1 until k - 1) {
            val tNorm = i.toFloat() / (k - 1)
            val baseYaw = delta.deltaYaw * tNorm
            val basePitch = delta.deltaPitch * tNorm

            // Arc bulge — perpendicular, envelope-shaped, single direction per path.
            val envelope = 4f * tNorm * (1f - tNorm)
            val wobble = 1f + macro.nextGaussian().toFloat() * CONTROL_WOBBLE
            val perpOffset = arcMagnitude * envelope * wobble

            // Axis-aligned gaussian noise — independent jitter on top of the arc. Bernstein
            // weighting in de Casteljau attenuates each interior control's pull as the order
            // grows (~1/√k), so without compensation more points just average the curve smoother.
            // Scale the per-control noise by √(k / baseline) so adding points adds detail.
            val noiseScale = distance * controlNoise.random() *
                sqrt(k.toFloat() / NOISE_BASELINE_CONTROLS)
            val noiseYaw = macro.nextGaussian().toFloat() * noiseScale
            val noisePitch = macro.nextGaussian().toFloat() * noiseScale

            controls.add(
                (baseYaw + perpYaw * perpOffset + noiseYaw) to
                    (basePitch + perpPitch * perpOffset + noisePitch)
            )
        }
        controls.add(finalControl(delta, macro))

        currentPath = BezierPath(controls, duration)
        pathStartRotation = currentRotation
        pathPlannedTarget = targetRotation
        pathT = 0f
        prevEased = 0f
        // Reaction-dwell — humans don't react in 1 tick. Only triggers when the angle exceeds
        // the configured threshold (i.e., target switch / new opponent), not on small follows.
        val dwell = if (reactionDelay.last > 0 && currentRotation.angleTo(targetRotation) >= reactionThreshold) {
            reactionDelay.random().coerceAtLeast(0)
        } else {
            0
        }
        // Counter starts at 1 - dwell: 0 dwells → counter=1 → skip the t=0 step (no movement);
        // N dwells → counter=1-N → N freeze ticks before path advances.
        pathTickCounter = 1 - dwell

        ModuleDebug.debugParameter(this, "PathSig", controls.hashCode())
        ModuleDebug.debugParameter(this, "PathControls", controls.size)
        ModuleDebug.debugParameter(this, "PathDuration", duration)
        ModuleDebug.debugParameter(this, "ArcMagnitude", arcMagnitude)
        ModuleDebug.debugParameter(this, "ReactionDwell", dwell)
    }

    private fun finalControl(delta: RotationDelta, macro: Random): Pair<Float, Float> {
        val roll = macro.nextFloat()
        if (overshootChance > 0f && roll < overshootChance) {
            val factor = 1f + overshootStrength.random()
            return (delta.deltaYaw * factor) to (delta.deltaPitch * factor)
        }
        if (undershootChance > 0f && roll < overshootChance + undershootChance) {
            val factor = (1f - undershootStrength.random()).coerceAtLeast(MIN_UNDERSHOOT_FACTOR)
            return (delta.deltaYaw * factor) to (delta.deltaPitch * factor)
        }
        return delta.deltaYaw to delta.deltaPitch
    }

    private fun invalidatePath() {
        currentPath = null
        pathStartRotation = null
        pathPlannedTarget = null
        pathTickCounter = 0
        pathT = 0f
        prevEased = 0f
        // Deliberately keep jitter & tremor state warm so IdleDrift starts producing motion
        // on the very first tick at-target instead of needing a warmup.
    }

    /**
     * Voss-McCartney pink-noise generator: sums `rows` white sources each refreshed at a
     * geometrically halving rate (row i every 2^i ticks), giving a ~1/f power spectrum. Output is
     * normalized to ~unit variance so it drops into the jitter pipeline with the same amplitude as
     * the white gaussian it replaces.
     */
    private class PinkNoise(private val rows: Int) {
        private val values = DoubleArray(rows)
        private var counter = 0
        private val norm = 1.0 / sqrt(rows.toDouble())

        fun next(rng: ThreadLocalRandom): Double {
            counter++
            var sum = 0.0
            for (i in 0 until rows) {
                // Row i is refreshed only when the low i bits of the counter are zero,
                // i.e. every 2^i ticks — low rows = high freq, high rows = slow drift.
                if ((counter and ((1 shl i) - 1)) == 0) {
                    values[i] = rng.nextGaussian()
                }
                sum += values[i]
            }
            return sum * norm
        }
    }

    private companion object {
        const val MIN_SPEED = 0.1f
        const val NEAR_TARGET_EPS = 0.5f
        const val MIN_ARC_DISTANCE = 0.001f
        const val MIN_CONTROLS = 3
        const val NOISE_BASELINE_CONTROLS = 5f
        const val PINK_ROWS = 4
        const val SKEW_STRENGTH = 1.5f
        const val SDN_FLOOR = 0.1f
        const val CONTROL_WOBBLE = 0.20f
        const val MIN_STEP_FACTOR = 0.1f
        const val MIN_UNDERSHOOT_FACTOR = 0.5f
        const val TREMOR_RESEED_TICKS = 60
        const val TREMOR_FREQ_JITTER_MIN = 0.7
        const val TREMOR_FREQ_JITTER_RANGE = 0.6
    }
}
