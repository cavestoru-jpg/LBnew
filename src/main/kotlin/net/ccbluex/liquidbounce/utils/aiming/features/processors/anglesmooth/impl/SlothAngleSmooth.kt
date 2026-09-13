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
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * "Sloth" — the aura rotation the user brought in, ported as written (2026-09-13; it replaced the
 * Volon/InjectClient spring port that carried this name before).
 *
 * ## What it does
 *
 * One tick, one step, and the step is a **fraction of the remaining angle** rather than a speed:
 *
 *  - **A sawtooth of attention.** [speedAcceleration] ramps up by a gain that depends on how far
 *    the yaw still has to travel (three bands, at 60° / 50° / below), on whether the crosshair is
 *    already on the target and on whether the weapon has recharged; once it passes [RAMP_TOP] the
 *    ramp reverses and bleeds back down to [RAMP_BOTTOM], then starts over. The hand accelerates
 *    into a turn and coasts out of it on a cycle of its own, not on the target's.
 *  - **One jitter shared by every term.** [jitterOffset] is a single number per tick — a slow sine
 *    (~52 ticks) biased negative and dithered — and it multiplies the ramp, the smoothing *and*
 *    the yaw speed. It goes negative often enough that some ticks step away from the target, which
 *    is the point: one number moving all three terms leaves the deltas correlated, where three
 *    independent draws would not be.
 *  - **A catch-up every seventh tick** ([SPIKE_PERIOD] → `smooth += 1.8`).
 *  - **Clamp first, scale second.** The delta is clamped to ±7.9° yaw / ±3.8° pitch (±7.7 / ±3.5
 *    with the weapon charged, ±120 / ±140 while the player is gliding) and only then scaled, so a
 *    tick moves at most about 13° of yaw, and pitch always trails yaw ([PITCH_SPEED] against
 *    [YAW_SPEED] of the same `smooth`).
 *  - The step is finally rounded onto the mouse grid ([RotationUtil.gcd]) and the pitch clamped to
 *    ±89°, so what leaves here is a whole number of mouse counts — hence [suppressesPostProcessors]
 *    and `isNormalized = true` (Fail/ShortStop/Jitter and `Rotation.normalize`'s sub-quantum dither
 *    would each push it back off the grid).
 *
 * ## What changed from the source it was pasted from
 *
 *  - `resolveMultipoint(target, BestPoint.getPoint2(target), 3)` went with the Multipoint smoother
 *    it belonged to, removed in the same change. The aim point is the one the caller has already
 *    resolved and handed in as `targetRotation` — for KillAura, its own best point, ray-traced and
 *    in range.
 *  - `RotationComponent.update(..., clientLook)` is
 *    [net.ccbluex.liquidbounce.utils.aiming.RotationManager]'s job here: this returns a rotation and
 *    the manager decides what reaches the server and what the camera shows (`MovementCorrection`),
 *    so the mode carries no `ClientLook` of its own.
 *  - `ticksToAttack` is a field of that client's aura, not something a smoother is handed. "Ready
 *    to attack" is the cooldown alone, which is the half of the original condition that is about
 *    the hand.
 *  - `isTurnaroundActive` has no counterpart and is dropped: the prediction runs whenever the
 *    target is gliding and [predict] is on.
 *  - **The hand-back is not this algorithm.** With no entity (`RotationTarget.entity == null` is
 *    how the pipeline says "give the rotation back to the player") a step that is a *fraction* of
 *    the residual never lands exactly, and `RotationManager` releases the override only once it
 *    does — so that path stays a linear, grid-truncated return with a guaranteed one-count step.
 *
 * ## Honest scope
 *
 * Nothing here is fitted to a recording. There is no visuomotor delay — it reacts to the target in
 * the tick it moves — and the two features that give it its character, the shared jitter and the
 * seven-tick spike, are fixed periods a sequence classifier can lock onto. This is a
 * heuristic-anticheat mode; against a model trained on human aim the Clone modes in this package
 * remain the answer.
 */
@Suppress("TooManyFunctions")
class SlothAngleSmooth(parent: ModeValueGroup<*>) : AngleSmooth("Sloth", parent) {

    /** Every emitted step is a whole number of counts; Fail/ShortStop/Jitter would push it off. */
    override val suppressesPostProcessors: Boolean get() = true

    /** Lead a gliding target by [predictTicks] of its own motion (`predictate` in the original). */
    private val predict by boolean("Predict", true)

    /** Ticks of the target's last position delta added to the aim point while it glides. */
    private val predictTicks by float("PredictTicks", 1f, 0f..5f, "ticks")

    /** Linear return speed with no entity — the hand-back path, not the aura path. */
    private val returnSpeed by float("ReturnSpeed", 45f, 5f..180f, "°/tick")

    // --- State -------------------------------------------------------------------------------

    private var tracked: Entity? = null

    /** The attention sawtooth: climbs to [RAMP_TOP], falls back to [RAMP_BOTTOM], repeats. */
    private var speedAcceleration = 0f

    /** Which half of that sawtooth we are on. */
    private var back = false

    private var tickCounter = 0

    /** One number per tick, shared by the ramp, the smoothing and the yaw speed. */
    private var jitterOffset = 0f

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val entity = rotationTarget.entity
        if (entity == null) {
            tracked = null
            return converge(currentRotation, targetRotation)
        }

        if (tracked !== entity) {
            tracked = entity
            speedAcceleration = 0f
            back = false
            tickCounter = 0
        }

        tickCounter++
        jitterOffset = rollJitter(tickCounter)

        val ideal = aimAt(entity, targetRotation)
        val looking = isLooking(entity, currentRotation)
        val readyToAttack = player.getAttackStrengthScale(1f) > ATTACK_READY_SCALE
        val gliding = player.isFallFlying

        val diffYaw = Mth.wrapDegrees(ideal.yaw - currentRotation.yaw)
        val diffPitch = ideal.pitch - currentRotation.pitch

        advanceRamp(abs(diffYaw), looking, readyToAttack)
        val smooth = smooth(readyToAttack, gliding)

        val yawLimit = if (gliding) GLIDE_YAW_LIMIT else if (readyToAttack) READY_YAW_LIMIT else YAW_LIMIT
        val pitchLimit = if (gliding) GLIDE_PITCH_LIMIT else if (readyToAttack) READY_PITCH_LIMIT else PITCH_LIMIT

        val stepYaw = diffYaw.coerceIn(-yawLimit, yawLimit) * smooth * (YAW_SPEED + jitterOffset * YAW_SPEED_JITTER)
        val stepPitch = diffPitch.coerceIn(-pitchLimit, pitchLimit) * smooth * PITCH_SPEED

        ModuleDebug.debugParameter(this, "Ramp", speedAcceleration)
        ModuleDebug.debugParameter(this, "Smooth", smooth)
        ModuleDebug.debugParameter(this, "Looking", looking)

        return snap(currentRotation, stepYaw, stepPitch)
    }

    // --- The tick ----------------------------------------------------------------------------

    /**
     * The original's `(sin(t·0.12)·0.56 + U(0, 0.08) − 0.22) · 0.95`: a ~52-tick sine, offset so the
     * mean sits below zero, which is what makes the occasional step-away happen rather than being a
     * symmetric wobble around the ideal path.
     */
    private fun rollJitter(tick: Int): Float {
        val dither = ThreadLocalRandom.current().nextDouble() * JITTER_DITHER - JITTER_BIAS
        return ((sin(tick * JITTER_RATE) * JITTER_SINE + dither) * JITTER_SCALE).toFloat()
    }

    /** The aim point: what the caller asked for, or the target's own lead while it is gliding. */
    private fun aimAt(entity: Entity, targetRotation: Rotation): Rotation {
        if (!predict || entity !is LivingEntity || !entity.isFallFlying) {
            return targetRotation
        }

        val velocity = Vec3(entity.x - entity.xOld, entity.y - entity.yOld, entity.z - entity.zOld)
        val point = entity.boundingBox.center.add(velocity.scale(predictTicks.toDouble()))
        return Rotation.lookingAt(point, player.eyePosition)
    }

    /**
     * `RaytraceUtil.rayTrace(rotationVector, 6, box.expand(-0, -1, -0))` — whether the crosshair is
     * already on the target. The shrink is a whole block on each side of a box under two blocks
     * tall, so what `AABB` hands back after sorting its corners is a thin slab at chest height:
     * "on the chest", not "anywhere on the hitbox". Kept as written — the check only decides
     * whether the ramp gets its [GAIN_BLIND] top-up.
     */
    private fun isLooking(entity: Entity, currentRotation: Rotation): Boolean {
        val eye = player.eyePosition
        val end = eye.add(currentRotation.directionVector.scale(LOOK_RANGE))
        return entity.boundingBox.inflate(0.0, LOOK_BOX_SHRINK, 0.0).clip(eye, end).isPresent
    }

    /** One step of the attention sawtooth. */
    private fun advanceRamp(yawDiff: Float, looking: Boolean, readyToAttack: Boolean) {
        if (back) {
            val loss = if (readyToAttack) LOSS_CHARGED else LOSS_BASE
            speedAcceleration -= loss * (RAMP_DOWN_JITTER_BASE + jitterOffset)
            if (speedAcceleration <= RAMP_BOTTOM) {
                back = false
            }
            return
        }

        var gain = GAIN_BASE + gainBand(yawDiff)
        if (!looking) {
            gain += GAIN_BLIND
        }
        if (readyToAttack) {
            gain += GAIN_CHARGED
        }

        speedAcceleration += gain * (RAMP_UP_JITTER_BASE + jitterOffset)
        if (speedAcceleration >= RAMP_TOP) {
            back = true
        }
    }

    /** How much of a hurry the ramp is in, by how far the yaw still has to travel. */
    private fun gainBand(yawDiff: Float) = when {
        yawDiff > GAIN_WIDE_ANGLE -> GAIN_WIDE
        yawDiff > GAIN_MID_ANGLE -> GAIN_MID
        else -> GAIN_NEAR
    }

    /** The ramp turned into this tick's gain, with the charged top-up and the seven-tick spike. */
    private fun smooth(readyToAttack: Boolean, gliding: Boolean): Float {
        var smooth = speedAcceleration.coerceIn(0f, if (gliding) GLIDE_SMOOTH_CAP else SMOOTH_CAP)

        if (readyToAttack) {
            smooth = min(smooth + READY_SMOOTH_BONUS, if (gliding) GLIDE_READY_CAP else READY_CAP)
        }

        smooth += jitterOffset * SMOOTH_JITTER
        if (tickCounter % SPIKE_PERIOD == 0) {
            smooth += SPIKE
        }

        return smooth
    }

    /** `GCDFixer`: the step is a whole number of mouse counts, measured from where we are now. */
    private fun snap(currentRotation: Rotation, stepYaw: Float, stepPitch: Float): Rotation {
        val gcd = RotationUtil.gcd
        val yaw = currentRotation.yaw + ((stepYaw / gcd).roundToInt() * gcd).toFloat()
        val pitch = currentRotation.pitch + ((stepPitch / gcd).roundToInt() * gcd).toFloat()
        return Rotation(yaw, pitch.coerceIn(-PITCH_CLAMP, PITCH_CLAMP), isNormalized = true)
    }

    // --- Hand-back ---------------------------------------------------------------------------

    /**
     * No entity: hand-back, or a block. Linear at [returnSpeed], truncated onto the grid so it can
     * never pass the target, with one count guaranteed whenever one is available — so the residual
     * strictly decreases and `RotationManager` can land exactly and release the override.
     */
    private fun converge(currentRotation: Rotation, targetRotation: Rotation): Rotation {
        val gcd = RotationUtil.gcd
        val diff = currentRotation.rotationDeltaTo(targetRotation)
        val yaw = currentRotation.yaw + returnStep(diff.deltaYaw, gcd)
        val pitch = currentRotation.pitch + returnStep(diff.deltaPitch, gcd)
        return Rotation(yaw, pitch.coerceIn(-90f, 90f), isNormalized = true)
    }

    private fun returnStep(residual: Float, gcd: Double): Float {
        val step = residual.coerceIn(-returnSpeed, returnSpeed)
        var counts = (step / gcd).toInt()
        if (counts == 0 && abs(residual) >= gcd) {
            counts = sign(residual).toInt()
        }
        return (counts * gcd).toFloat()
    }

    /**
     * Replay of the same step with the jitter at its mean, the crosshair assumed on the target and
     * the weapon assumed cold — the slowest of the three branches, so the estimate is never
     * optimistic. The ramp is stateful, so this starts it from rest rather than from wherever the
     * live one happens to be.
     */
    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        val diff = currentRotation.rotationDeltaTo(targetRotation)
        var yaw = diff.deltaYaw
        var pitch = diff.deltaPitch
        var ramp = 0f
        var falling = false
        var ticks = 0

        while (ticks < MAX_TICKS && (abs(yaw) > ARRIVED_ANGLE || abs(pitch) > ARRIVED_ANGLE)) {
            ticks++
            val jitter = ((sin(ticks * JITTER_RATE) * JITTER_SINE + MEAN_DITHER - JITTER_BIAS) * JITTER_SCALE)
                .toFloat()

            val (nextRamp, nextFalling) = rampStep(ramp, falling, abs(yaw), jitter)
            ramp = nextRamp
            falling = nextFalling

            var smooth = ramp.coerceIn(0f, SMOOTH_CAP) + jitter * SMOOTH_JITTER
            if (ticks % SPIKE_PERIOD == 0) {
                smooth += SPIKE
            }

            yaw -= yaw.coerceIn(-YAW_LIMIT, YAW_LIMIT) * smooth * (YAW_SPEED + jitter * YAW_SPEED_JITTER)
            pitch -= pitch.coerceIn(-PITCH_LIMIT, PITCH_LIMIT) * smooth * PITCH_SPEED
        }

        return ticks.coerceIn(1, MAX_TICKS)
    }

    /**
     * One step of the same sawtooth off a caller-held state instead of the live one, so
     * [calculateTicks] can replay it without disturbing the fight in progress.
     */
    private fun rampStep(ramp: Float, falling: Boolean, yawDiff: Float, jitter: Float): Pair<Float, Boolean> {
        if (falling) {
            val next = ramp - LOSS_BASE * (RAMP_DOWN_JITTER_BASE + jitter)
            return next to (next > RAMP_BOTTOM)
        }

        val next = ramp + (GAIN_BASE + gainBand(yawDiff)) * (RAMP_UP_JITTER_BASE + jitter)
        return next to (next >= RAMP_TOP)
    }

    private companion object {
        // jitterOffset
        const val JITTER_RATE = 0.12
        const val JITTER_SINE = 0.56
        const val JITTER_DITHER = 0.08
        const val JITTER_BIAS = 0.22
        const val JITTER_SCALE = 0.95

        /** The mean of `U(0, JITTER_DITHER)`, for the noise-free replay in [calculateTicks]. */
        const val MEAN_DITHER = JITTER_DITHER / 2.0

        // the attention sawtooth
        const val GAIN_BASE = 0.045f
        const val GAIN_WIDE_ANGLE = 60f
        const val GAIN_WIDE = 0.016f * 1.8f
        const val GAIN_MID_ANGLE = 50f
        const val GAIN_MID = 0.042f * 1.9f
        const val GAIN_NEAR = 0.016f * 1.7f
        const val GAIN_BLIND = 0.020f
        const val GAIN_CHARGED = 0.017f / 1.4f
        const val LOSS_BASE = 0.04f
        const val LOSS_CHARGED = 0.08f
        const val RAMP_UP_JITTER_BASE = 0.4f
        const val RAMP_DOWN_JITTER_BASE = 1.1f
        const val RAMP_TOP = 0.45f
        const val RAMP_BOTTOM = -0.03f

        // smooth
        const val SMOOTH_CAP = 6.7f
        const val GLIDE_SMOOTH_CAP = 7.3f
        const val READY_SMOOTH_BONUS = 0.1f
        const val READY_CAP = 6.0f
        const val GLIDE_READY_CAP = 7.0f
        const val SMOOTH_JITTER = 0.8f
        const val SPIKE_PERIOD = 7
        const val SPIKE = 1.8f

        // step
        const val YAW_LIMIT = 7.9f
        const val READY_YAW_LIMIT = 7.7f
        const val GLIDE_YAW_LIMIT = 120f
        const val PITCH_LIMIT = 3.8f
        const val READY_PITCH_LIMIT = 3.5f
        const val GLIDE_PITCH_LIMIT = 140f
        const val YAW_SPEED = 0.26f
        const val YAW_SPEED_JITTER = 0.9f
        const val PITCH_SPEED = 0.13f
        const val PITCH_CLAMP = 89f

        const val ATTACK_READY_SCALE = 0.8f
        const val LOOK_RANGE = 6.0
        const val LOOK_BOX_SHRINK = -1.0

        // calculateTicks
        const val ARRIVED_ANGLE = 2f
        const val MAX_TICKS = 60
    }
}
