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
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * "Sloth" — port of the Volon / InjectClient aura rotation
 * (`fun.volon.client.modules.impl.combat.components.rotations.SlothRotation`, plus the parts of
 * `AntiCheatEvasion`, `RotationStorage` and `GCDUtil` it runs through).
 *
 * ## What the original does
 *
 * One **critically damped spring** per axis drives an internal crosshair toward the target:
 * `v += (target - pos) * k - v * d`, `pos += v`, with the velocity clamped, a second exponential
 * smoother (`Smoothing`) on top of the spring, and a **standing sinusoidal wobble** (four sines at
 * fixed frequencies plus white noise, scaled by distance) added as an *offset* to the output.
 * The aim point is the target's box centre, extrapolated two ticks along its last position delta,
 * plus a small random offset inside the box that is re-rolled at random. On a new target the hand
 * holds still for a "reaction" of 12–230 ms chosen by how far it has to turn. The player pressing
 * W, or closing on the target, halves the spring's stiffness and speed cap.
 *
 * The original does **not** run once per tick. Its `EventGameUpdate` is fired from the render
 * hook at a fixed **240 Hz** (`MinecraftClientMixin.render`, `4 166 666 ns` per call, up to 240
 * catch-up calls), and every one of those calls advances the spring and writes `mc.player`'s yaw
 * and pitch directly. All of its constants — stiffness `0.038`, damping `0.68`, the `7.5°` velocity
 * cap, the `0.015` aim re-roll chance, the `0.042` rad wobble rate — are therefore *per 1/240 s*.
 * This port keeps them verbatim and runs [SUBSTEPS] = 12 sub-steps inside every tick, so the
 * per-tick delta on the wire is what the original produces once vanilla ships the accumulated
 * rotation in the next move packet.
 *
 * ## Grid
 *
 * The original snaps every sub-step's delta with `out -= (out - lastSent) % gcd` — a *truncating*
 * remainder, so anything under one mouse count is dropped rather than rounded — and then
 * `RotationStorage` rounds the applied delta again onto a **fixed** `0.15°` grid (its `GCDUtil`
 * hard-codes sensitivity 0.5). This port keeps the truncating snap but against the real
 * [RotationUtil.gcd], and returns `isNormalized = true` so [Rotation.normalize]'s sub-quantum
 * dither does not run: the step is an exact whole number of counts, which is the one property the
 * original's double snap actually guarantees at sensitivity 0.5. That truncation is also what
 * makes the "reaction" phase a genuine hold: its ±0.11° jitter is under one count at any
 * sensitivity above ~0.4 and snaps to zero. [suppressesPostProcessors] for the same reason.
 *
 * ## What was left out, and why
 *
 *  - **The post-hit pitch flick** (`onAttack` → pitch eases to −89° over 25 sub-steps and back over
 *    20) is dead code in the shipped client: `Aura.attack()` calls `whiteRiseRotation.onAttack()`
 *    when the mode is Sloth and `slothRotation.onAttack()` when the mode is WhiteRise (lines
 *    924–931 of `Aura.java`), so a Sloth user never sees it. Not ported.
 *  - **The angle-dependent speed ladder for gliding** (`speedMultiplier` 0.18–1.0 inside the
 *    `playerFlying` branch) is unreachable: the outer `if (mc.player.isGliding())` already took the
 *    elytra path. Not ported. The elytra path itself is: while the player is fall-flying the
 *    original aims straight at `pos + 0.6·height` at 180°/step, i.e. an instant grid-rounded snap
 *    (`glide`); its ElytraTarget-module prediction is not available here and is omitted.
 *  - **`AntiCheatEvasion`'s smooth start/return transitions** are the other client's version of
 *    [net.ccbluex.liquidbounce.utils.aiming.RotationManager]'s hand-back and are replaced by it:
 *    with no entity this mode returns linearly at [returnSpeed] (the original's `RotationStorage`
 *    reset at 45°/tick), truncated onto the grid and with a guaranteed minimum step, so the
 *    residual strictly decreases and the override is released. Its per-tick Perlin micro-noise is
 *    ported as [microNoise] (off by default, as `smoothEvasion` is in the original).
 *
 * ## Honest scope
 *
 * This is a heuristic, hand-tuned smoother with nothing fitted to a recording. It has no
 * visuomotor delay (it reacts to the target's position in the same tick it moves), it *leads* the
 * target by two ticks of its velocity (a person lags it by about three), the wobble is a fixed
 * spectrum of sines rather than signal-dependent noise, and its output autocorrelation is that of
 * a heavily damped second-order filter — smooth and monotone, with direction reversals coming only
 * from the wobble. It is what its author shipped for Russian heuristic anticheats (it is listed
 * next to modes named after specific servers); against a sequence classifier trained on human aim
 * the modes in this package that reproduce measured statistics remain the answer.
 */
@Suppress("TooManyFunctions")
class SlothAngleSmooth(
    parent: ModeValueGroup<*>
) : AngleSmooth("Sloth", parent, listOf("Spring", "Volon")) {

    /** The aim point is the box centre plus this mode's own random offset — a fan would double it. */
    override val prefersFannedAimPoint: Boolean get() = false

    /** Every emitted step is a whole number of counts; Fail/ShortStop/Jitter would push it off the grid. */
    override val suppressesPostProcessors: Boolean get() = true

    /** Aims at the entity's box centre (predicted), not at the rotation it is handed. */
    override val derivesTargetFromEntity: Boolean get() = true

    // --- Spring (per 1/240 s sub-step, values verbatim from the original) ---------------------------

    /** Base stiffness `k` of `v += diff·k − v·d`. The original draws `0.038 + U·0.009` every sub-step. */
    private val stiffness by float("Stiffness", 0.038f, 0.005f..0.15f)

    /** Width of the uniform re-draw on [stiffness] per sub-step. */
    private val stiffnessJitter by float("StiffnessJitter", 0.009f, 0f..0.05f)

    /** Velocity damping `d` at full speed; slowed movement adds up to 0.12 on top. */
    private val damping by float("Damping", 0.68f, 0.2f..0.95f)

    /** Velocity cap per sub-step — 7.5°/step is 90°/tick, the hard ceiling on a flick. */
    private val maxYawSpeed by float("MaxYawSpeed", 7.5f, 0.5f..30f, "°/step")
    private val maxPitchSpeed by float("MaxPitchSpeed", 5.8f, 0.5f..30f, "°/step")

    /** Exponential smoother between the spring and the output (pitch uses 0.95 of it). */
    private val smoothing by float("Smoothing", 0.85f, 0.05f..1f)

    // --- Target ------------------------------------------------------------------------------------

    /** Ticks of the target's last position delta added to the aim point. */
    private val predictTicks by int("Predict", 2, 0..5, "ticks")

    /** Multiplier on the random in-box aim offset (±6 % width/depth, ±5.5 % height at 1). */
    private val aimSpread by float("AimSpread", 1f, 0f..3f, "×")

    /** Stiffness and speed-cap multiplier while W is held or the player is closing on the target. */
    private val forwardSlowdown by float("ForwardSlowdown", 0.5f, 0.1f..1f, "×")

    // --- Noise -------------------------------------------------------------------------------------

    /** Amplitude of the standing wobble at 4.5+ blocks; scales down to a quarter at point blank. */
    private val noiseAmplitude by float("Noise", 1.8f, 0f..5f, "°")

    /** Hold still for 12–230 ms (by turn angle) after acquiring a new target. */
    private val reaction by boolean("Reaction", true)

    /** `AntiCheatEvasion.addMicroNoise` — Perlin ±0.1° on the snapped output, rounded back to the grid. */
    private val microNoise by boolean("MicroNoise", false)

    // --- Hand-back ---------------------------------------------------------------------------------

    /** Linear return speed with no entity (the original's `RotationStorage` reset). */
    private val returnSpeed by float("ReturnSpeed", 45f, 5f..180f, "°/tick")

    // --- State -------------------------------------------------------------------------------------

    private var tracked: Entity? = null

    /** The spring's own crosshair, unwrapped degrees. */
    private var springYaw = 0f
    private var springPitch = 0f
    private var velocityYaw = 0f
    private var velocityPitch = 0f

    /** Second-stage smoother output. */
    private var smoothYaw = 0f
    private var smoothPitch = 0f

    /** What has been "sent" so far this tick, on the grid, continuous with the tick's start rotation. */
    private var sentYaw = 0f
    private var sentPitch = 0f

    private var offsetX = 0.0
    private var offsetY = 0.0
    private var offsetZ = 0.0

    private var noiseAngle = 0f
    private var reactionSteps = 0
    private var perlinT = 0.0

    private var lastTick = -1

    /** What we handed back last tick, to notice anything else moving the rotation underneath us. */
    private var expected: Rotation? = null

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val entity = rotationTarget.entity
        if (entity == null) {
            forget()
            return converge(currentRotation, targetRotation)
        }

        if (player.isFallFlying) {
            forget()
            return glide(currentRotation, entity)
        }

        val rng = ThreadLocalRandom.current()
        val gcd = RotationUtil.gcd
        syncHand(currentRotation, entity, rng)

        val eye = player.eyePosition
        val center = entity.boundingBox.center
        val distance = eye.distanceTo(center).toFloat()
        val velocity = Vec3(entity.x - entity.xOld, entity.y - entity.yOld, entity.z - entity.zOld)
        val predicted = center.add(velocity.scale(predictTicks.toDouble()))
        val speedMultiplier = if (mc.options.keyUp.isDown || isOvertaking(entity)) forwardSlowdown else 1f

        ModuleDebug.debugParameter(this, "Distance", distance)
        ModuleDebug.debugParameter(this, "SpeedMultiplier", speedMultiplier)
        ModuleDebug.debugParameter(this, "ReactionSteps", reactionSteps)

        repeat(SUBSTEPS) {
            substep(entity, eye, predicted, distance, speedMultiplier, gcd, rng)
        }

        return emit(currentRotation, gcd)
    }

    // ------------------------------------------------------------------ per-tick machinery

    /**
     * Re-seeds the spring from the rotation actually in force. The original does this only on a
     * target switch (from `mc.player`'s yaw/pitch, which it owns outright); here the manager owns
     * the rotation, so a tick gap or a drift away from what we last emitted re-seeds as well —
     * otherwise the spring would carry a crosshair the wire never saw and the next step would jump.
     */
    private fun syncHand(currentRotation: Rotation, entity: Entity, rng: ThreadLocalRandom) {
        val tick = player.tickCount
        val gap = tick < lastTick || tick - lastTick > 1
        lastTick = tick

        val drifted = expected?.let { it.angleTo(currentRotation) > DRIFT_TOLERANCE } == true
        val switched = tracked !== entity
        if (!switched && !gap && !drifted) {
            return
        }

        tracked = entity
        springYaw = currentRotation.yaw
        springPitch = currentRotation.pitch
        smoothYaw = springYaw
        smoothPitch = springPitch
        sentYaw = springYaw
        sentPitch = springPitch
        velocityYaw = 0f
        velocityPitch = 0f
        pickAimPoint(entity, rng)
        noiseAngle = rng.nextFloat() * TWO_PI
        reactionSteps = if (switched && reaction) {
            reactionSteps(turnAngleTo(entity, currentRotation), rng)
        } else {
            0
        }
    }

    private fun forget() {
        tracked = null
        expected = null
        reactionSteps = 0
    }

    /**
     * `computeReaction`: milliseconds by turn angle, converted to 240 Hz sub-steps. The original
     * compares wall-clock time on every sub-step, which at its fixed rate is the same count.
     */
    private fun reactionSteps(angle: Float, rng: ThreadLocalRandom): Int {
        val ms = when {
            angle > REACTION_FAR_ANGLE -> REACTION_FAR_MS + rng.nextInt(REACTION_FAR_SPREAD)
            angle > REACTION_MID_ANGLE -> REACTION_MID_MS + rng.nextInt(REACTION_MID_SPREAD)
            angle > REACTION_NEAR_ANGLE -> REACTION_NEAR_MS + rng.nextInt(REACTION_NEAR_SPREAD)
            else -> REACTION_CLOSE_MS + rng.nextInt(REACTION_CLOSE_SPREAD)
        }
        return (ms * SUBSTEPS_PER_MS).roundToInt()
    }

    /** `measureAngle`: |Δyaw| + |Δpitch| to the box centre — a sum, not a hypot, as in the original. */
    private fun turnAngleTo(entity: Entity, currentRotation: Rotation): Float {
        val need = Rotation.lookingAt(entity.boundingBox.center, player.eyePosition)
        return abs(Mth.wrapDegrees(need.yaw - currentRotation.yaw)) + abs(need.pitch - currentRotation.pitch)
    }

    /** `pickAimPoint`: a random spot inside the middle of the box, relative to its centre. */
    private fun pickAimPoint(entity: Entity, rng: ThreadLocalRandom) {
        val box = entity.boundingBox
        offsetX = (rng.nextDouble() - 0.5) * box.xsize * AIM_SPREAD_HORIZONTAL * aimSpread
        offsetY = (rng.nextDouble() - 0.5) * box.ysize * AIM_SPREAD_VERTICAL * aimSpread
        offsetZ = (rng.nextDouble() - 0.5) * box.zsize * AIM_SPREAD_HORIZONTAL * aimSpread
    }

    /** `isOvertakingTarget`: closing speed above 0.05 b/t inside four blocks (horizontal). */
    private fun isOvertaking(entity: Entity): Boolean {
        val playerPos = player.position()
        val targetPos = entity.position()
        val playerVel = Vec3(player.x - player.xOld, player.y - player.yOld, player.z - player.zOld)
        val targetVel = Vec3(entity.x - entity.xOld, entity.y - entity.yOld, entity.z - entity.zOld)
        val toTarget = targetPos.subtract(playerPos).normalize()
        val closing = playerVel.dot(toTarget) + targetVel.dot(toTarget.scale(-1.0))
        val horizontal = hypot(playerPos.x - targetPos.x, playerPos.z - targetPos.z)
        return closing > OVERTAKE_SPEED && horizontal < OVERTAKE_DISTANCE
    }

    // ------------------------------------------------------------------ 240 Hz sub-step

    @Suppress("LongParameterList")
    private fun substep(
        entity: Entity,
        eye: Vec3,
        predicted: Vec3,
        distance: Float,
        speedMultiplier: Float,
        gcd: Double,
        rng: ThreadLocalRandom
    ) {
        if (reactionSteps > 0) {
            reactionSteps--
            // The original jitters the held rotation by ±0.11°/±0.07° and then truncates onto the
            // grid, which is a hold at any sensitivity where a count is wider than that jitter.
            val jitterYaw = (rng.nextFloat() - 0.5f) * REACTION_JITTER_YAW
            val jitterPitch = (rng.nextFloat() - 0.5f) * REACTION_JITTER_PITCH
            send(sentYaw + jitterYaw, sentPitch + jitterPitch, gcd, rng)
            return
        }

        if (rng.nextFloat() < AIM_REROLL_CHANCE) {
            pickAimPoint(entity, rng)
        }

        val (noiseYaw, noisePitch) = generateNoise(distance, rng)

        val want = Rotation.lookingAt(predicted.add(offsetX, offsetY, offsetZ), eye)
        val diffYaw = Mth.wrapDegrees(want.yaw - springYaw)
        val diffPitch = want.pitch - springPitch

        var k = (stiffness + rng.nextFloat() * stiffnessJitter) * speedMultiplier
        val d = damping + DAMPING_SLOW_BONUS * (1f - speedMultiplier)
        val total = hypot(diffYaw, diffPitch)
        if (total > FAR_ANGLE) {
            k += FAR_STIFFNESS * speedMultiplier
        } else if (total < NEAR_ANGLE) {
            k *= NEAR_STIFFNESS_SCALE
        }
        k += ((distance - DISTANCE_KNEE) / DISTANCE_RANGE).coerceIn(0f, DISTANCE_STIFFNESS_CAP) * speedMultiplier

        val maxYaw = maxYawSpeed * speedMultiplier
        val maxPitch = maxPitchSpeed * speedMultiplier
        velocityYaw = (velocityYaw + diffYaw * k - velocityYaw * d).coerceIn(-maxYaw, maxYaw)
        velocityPitch = (velocityPitch + diffPitch * k * PITCH_STIFFNESS_SCALE - velocityPitch * d)
            .coerceIn(-maxPitch, maxPitch)

        springYaw += velocityYaw
        springPitch = (springPitch + velocityPitch).coerceIn(-PITCH_LIMIT, PITCH_LIMIT)

        smoothYaw = lerpAngle(smoothYaw, springYaw, smoothing)
        smoothPitch = lerpAngle(smoothPitch, springPitch, smoothing * PITCH_SMOOTHING_SCALE)

        send(smoothYaw + noiseYaw, smoothPitch + noisePitch, gcd, rng)
    }

    /**
     * The original's output stage: truncate the delta since the last sent rotation onto the grid
     * (`out -= (out - lastSent) % gcd`), optionally add the evasion micro-noise, then round onto
     * the grid the way `RotationStorage`/`GCDUtil` does before applying it.
     */
    private fun send(rawYaw: Float, rawPitch: Float, gcd: Double, rng: ThreadLocalRandom) {
        val pitchIn = rawPitch.coerceIn(-PITCH_LIMIT, PITCH_LIMIT)
        var countsYaw = ((rawYaw - sentYaw) / gcd).toInt()
        var countsPitch = ((pitchIn - sentPitch) / gcd).toInt()

        if (microNoise) {
            val (noiseYaw, noisePitch) = microNoise(rng)
            countsYaw = ((countsYaw * gcd + noiseYaw) / gcd).roundToInt()
            countsPitch = ((countsPitch * gcd + noisePitch) / gcd).roundToInt()
        }

        sentYaw += (countsYaw * gcd).toFloat()
        sentPitch = (sentPitch + (countsPitch * gcd).toFloat()).coerceIn(-90f, 90f)
    }

    /**
     * The tick's result: the sub-steps' accumulated grid delta, re-counted from the start rotation
     * so float accumulation across twelve steps cannot leave the step off the grid.
     */
    private fun emit(currentRotation: Rotation, gcd: Double): Rotation {
        val countsYaw = (RotationUtil.angleDifference(sentYaw, currentRotation.yaw) / gcd).roundToInt()
        val countsPitch = ((sentPitch - currentRotation.pitch) / gcd).roundToInt()

        val yaw = currentRotation.yaw + (countsYaw * gcd).toFloat()
        val pitch = (currentRotation.pitch + (countsPitch * gcd).toFloat()).coerceIn(-90f, 90f)
        sentYaw = yaw
        sentPitch = pitch

        ModuleDebug.debugParameter(this, "Step", "$countsYaw / $countsPitch counts")
        return Rotation(yaw, pitch, isNormalized = true).also { expected = it }
    }

    // ------------------------------------------------------------------ noise

    /** `generateNoise`: four fixed-frequency sines on a slowly advancing phase, plus a white term. */
    private fun generateNoise(distance: Float, rng: ThreadLocalRandom): Pair<Float, Float> {
        noiseAngle += NOISE_RATE + rng.nextFloat() * NOISE_RATE_JITTER
        val scale = (distance / NOISE_DISTANCE).coerceIn(NOISE_MIN_SCALE, 1f)
        val amp = noiseAmplitude * scale

        val n1 = sin(noiseAngle * NOISE_F1) * NOISE_A1
        val n2 = sin(noiseAngle * NOISE_F2 + NOISE_P2) * NOISE_A2
        val n3 = cos(noiseAngle * NOISE_F3 + NOISE_P3) * NOISE_A3
        val n4 = cos(noiseAngle * NOISE_F4 + NOISE_P4) * NOISE_A4

        val yaw = (n1 + n2) * amp + (rng.nextFloat() - 0.5f) * amp * NOISE_WHITE_YAW
        val pitch = (n3 + n4) * amp * NOISE_PITCH_SCALE + (rng.nextFloat() - 0.5f) * amp * NOISE_WHITE_PITCH
        return yaw to pitch
    }

    /** `AntiCheatEvasion.addMicroNoise` for `rotationType = "sloth"` (scale 0.35). */
    private fun microNoise(rng: ThreadLocalRandom): Pair<Float, Float> {
        perlinT += PERLIN_RATE + rng.nextDouble() * PERLIN_RATE_JITTER
        val yaw = valueNoise((perlinT * PERLIN_YAW_F1).toFloat()) * PERLIN_YAW_A1 +
            valueNoise((perlinT * PERLIN_YAW_F2).toFloat()) * PERLIN_YAW_A2
        val pitch = valueNoise((perlinT * PERLIN_PITCH_F1 + PERLIN_PITCH_O1).toFloat()) * PERLIN_PITCH_A1 +
            valueNoise((perlinT * PERLIN_PITCH_F2 + PERLIN_PITCH_O2).toFloat()) * PERLIN_PITCH_A2
        return (yaw * MICRO_NOISE_SCALE) to (pitch * MICRO_NOISE_SCALE * MICRO_NOISE_PITCH_SCALE)
    }

    /** The other client's `PerlinNoise.noise`: 1-D value noise with a smoothstep blend. */
    private fun valueNoise(x: Float): Float {
        val i0 = floor(x).toInt()
        val f = x - i0
        val u = f * f * (3f - 2f * f)
        return Mth.lerp(u, hashGradient(i0), hashGradient(i0 + 1))
    }

    private fun hashGradient(hash: Int): Float {
        val h = hash * HASH_MUL + HASH_ADD
        return ((h shr HASH_SHIFT) and HASH_MASK) / HASH_SCALE - 1f
    }

    // ------------------------------------------------------------------ non-combat paths

    /** Elytra: `pos + 0.6·height`, applied whole at 180°/step and rounded onto the grid. */
    private fun glide(currentRotation: Rotation, entity: Entity): Rotation {
        val point = entity.position().add(0.0, entity.bbHeight * GLIDE_HEIGHT, 0.0)
        val want = Rotation.lookingAt(point, player.eyePosition)
        val gcd = RotationUtil.gcd
        val diff = currentRotation.rotationDeltaTo(want)
        val yaw = currentRotation.yaw + ((diff.deltaYaw / gcd).roundToInt() * gcd).toFloat()
        val pitch = currentRotation.pitch + ((diff.deltaPitch / gcd).roundToInt() * gcd).toFloat()
        return Rotation(yaw, pitch.coerceIn(-90f, 90f), isNormalized = true)
    }

    /**
     * No entity: hand-back or a block. Linear at [returnSpeed], truncated onto the grid so it can
     * never pass the target, with one count guaranteed whenever one is available, so |residual| is
     * strictly decreasing and the manager can land exactly and release.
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

    private fun lerpAngle(from: Float, to: Float, alpha: Float): Float =
        from + Mth.wrapDegrees(to - from) * alpha.coerceIn(0f, 1f)

    /** Noise-free replay of the spring at full attention, without the distance term or a reaction. */
    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        val diff = currentRotation.rotationDeltaTo(targetRotation)
        val k = stiffness + stiffnessJitter * 0.5f
        var yaw = 0f
        var pitch = 0f
        var vy = 0f
        var vp = 0f
        var ticks = 0

        while (ticks < MAX_TICKS && hypot(diff.deltaYaw - yaw, diff.deltaPitch - pitch) > ARRIVED_ANGLE) {
            repeat(SUBSTEPS) {
                val ey = diff.deltaYaw - yaw
                val ep = diff.deltaPitch - pitch
                val total = hypot(ey, ep)
                var kk = k
                if (total > FAR_ANGLE) {
                    kk += FAR_STIFFNESS
                } else if (total < NEAR_ANGLE) {
                    kk *= NEAR_STIFFNESS_SCALE
                }
                vy = (vy + ey * kk - vy * damping).coerceIn(-maxYawSpeed, maxYawSpeed)
                vp = (vp + ep * kk * PITCH_STIFFNESS_SCALE - vp * damping).coerceIn(-maxPitchSpeed, maxPitchSpeed)
                yaw += vy
                pitch += vp
            }
            ticks++
        }

        return ticks.coerceIn(1, MAX_TICKS)
    }

    private companion object {
        /** `EventGameUpdate` rate over the tick rate: 240 Hz / 20 tps. */
        const val SUBSTEPS = 12
        const val SUBSTEPS_PER_MS = 0.24f

        const val TWO_PI = 6.2831855f
        const val PITCH_LIMIT = 89f

        /** How far the rotation may move underneath us before the spring is re-seeded. */
        const val DRIFT_TOLERANCE = 0.5f

        // computeReaction
        const val REACTION_FAR_ANGLE = 130f
        const val REACTION_FAR_MS = 140
        const val REACTION_FAR_SPREAD = 90
        const val REACTION_MID_ANGLE = 70f
        const val REACTION_MID_MS = 90
        const val REACTION_MID_SPREAD = 60
        const val REACTION_NEAR_ANGLE = 30f
        const val REACTION_NEAR_MS = 45
        const val REACTION_NEAR_SPREAD = 35
        const val REACTION_CLOSE_MS = 12
        const val REACTION_CLOSE_SPREAD = 20
        const val REACTION_JITTER_YAW = 0.22f
        const val REACTION_JITTER_PITCH = 0.14f

        // pickAimPoint
        const val AIM_SPREAD_HORIZONTAL = 0.12
        const val AIM_SPREAD_VERTICAL = 0.11
        const val AIM_REROLL_CHANCE = 0.015f

        // isOvertakingTarget
        const val OVERTAKE_SPEED = 0.05
        const val OVERTAKE_DISTANCE = 4.0

        // spring shaping
        const val DAMPING_SLOW_BONUS = 0.12f
        const val FAR_ANGLE = 32f
        const val FAR_STIFFNESS = 0.018f
        const val NEAR_ANGLE = 4.2f
        const val NEAR_STIFFNESS_SCALE = 0.48f
        const val DISTANCE_KNEE = 1.6f
        const val DISTANCE_RANGE = 7.5f
        const val DISTANCE_STIFFNESS_CAP = 0.045f
        const val PITCH_STIFFNESS_SCALE = 0.87f
        const val PITCH_SMOOTHING_SCALE = 0.95f

        // generateNoise
        const val NOISE_RATE = 0.042f
        const val NOISE_RATE_JITTER = 0.018f
        const val NOISE_DISTANCE = 4.5f
        const val NOISE_MIN_SCALE = 0.25f
        const val NOISE_F1 = 0.87f
        const val NOISE_A1 = 0.38f
        const val NOISE_F2 = 1.43f
        const val NOISE_P2 = 0.75f
        const val NOISE_A2 = 0.28f
        const val NOISE_F3 = 1.18f
        const val NOISE_P3 = 0.35f
        const val NOISE_A3 = 0.32f
        const val NOISE_F4 = 1.76f
        const val NOISE_P4 = 1.42f
        const val NOISE_A4 = 0.23f
        const val NOISE_PITCH_SCALE = 0.52f
        const val NOISE_WHITE_YAW = 0.13f
        const val NOISE_WHITE_PITCH = 0.09f

        // addMicroNoise ("sloth")
        const val MICRO_NOISE_SCALE = 0.35f
        const val MICRO_NOISE_PITCH_SCALE = 0.6f
        const val PERLIN_RATE = 0.08
        const val PERLIN_RATE_JITTER = 0.04
        const val PERLIN_YAW_F1 = 1.3
        const val PERLIN_YAW_A1 = 0.18f
        const val PERLIN_YAW_F2 = 2.7
        const val PERLIN_YAW_A2 = 0.09f
        const val PERLIN_PITCH_F1 = 1.1
        const val PERLIN_PITCH_O1 = 5.0
        const val PERLIN_PITCH_A1 = 0.12f
        const val PERLIN_PITCH_F2 = 2.3
        const val PERLIN_PITCH_O2 = 3.0
        const val PERLIN_PITCH_A2 = 0.06f
        const val HASH_MUL = 1103515245
        const val HASH_ADD = 12345
        const val HASH_SHIFT = 16
        const val HASH_MASK = 0xFF
        const val HASH_SCALE = 127.5f

        // glide
        const val GLIDE_HEIGHT = 0.6

        // calculateTicks
        const val ARRIVED_ANGLE = 2f
        const val MAX_TICKS = 60
    }
}
