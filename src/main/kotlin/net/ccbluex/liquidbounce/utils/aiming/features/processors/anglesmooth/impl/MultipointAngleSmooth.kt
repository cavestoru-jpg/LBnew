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
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.ccbluex.liquidbounce.utils.entity.box
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.minecraft.world.entity.Entity
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Aim driven by the measured statistics of a real player's mouse instead of by a model of how a
 * hand ought to move.
 *
 * The defaults come from 11 470 ticks of one player's recorded combat aim at sensitivity 0.5, where
 * one mouse count is 0.15°. What that trace says is that human aim is not a smooth trajectory with
 * noise applied to it — it is a discrete decision taken once per tick, with this structure:
 *
 *  - **Stillness is a state, not a coin flip.** The mouse is completely still on 15.9 % of ticks,
 *    and those ticks come in runs: 52 % of pauses last exactly one tick, median 1, 90th percentile
 *    6, longest 57; runs of movement are far longer (median 5, p90 41, longest 193). An independent
 *    per-tick probability produces geometric runs with no tail and cannot reproduce that, so the
 *    hand here dwells in a *pause* or a *movement* whose length is drawn from a heavy-tailed law.
 *  - **Consecutive steps are related, and the direction turns over at a measured rate.** The step
 *    autocorrelates at 0.585 / 0.263 / 0.121 (yaw, lags 1-3) and 0.604 / 0.228 / 0.020 (pitch),
 *    and reverses on 21.8 % of the ticks where this axis and the previous one both moved. Both of
 *    those are properties of the *sequence*, so no amount of drawing better-shaped individual steps
 *    reaches them; the hand has to carry speed between ticks and turn it over on its own schedule.
 *    [Axis] is that state, [drawIntent] is that schedule.
 *  - **The step-size histogram is bimodal.** A spike at zero, a dip through 1-4 counts (14 % of
 *    ticks in all four buckets together) and 43 % of the mass above 20 counts. The player is either
 *    still or moving decisively — the small corrective nudge that an interpolating smoother is made
 *    of is the one thing they almost never do.
 *  - **Approach speed follows the remaining angle.** Measured median |yaw step| against remaining
 *    yaw: 2.5° left → 1.20°, 7.5° → 1.50°, 12.5° → 2.40°, 22.5° → 4.65°, 37.5° → 8.10°,
 *    52.5° → 11.55°. That is ~0.22 of the remainder above ~10°, flattening onto a ~1.3° plateau,
 *    then rising to ~0.46 of the remainder inside ~3°: the player *commits* on the final approach
 *    rather than asymptoting onto the target. [medianStep] is exactly that curve.
 *  - **How hard the player tracks depends on the fight, not only on the angle.** Gain against
 *    distance to the target runs 0.26 / 0.29 / 0.30 inside three blocks and then collapses —
 *    0.21 at 3-4 blocks, 0.13 at 4-5, 0.03 at 6-7, 0.00 past seven. Against the attack cooldown
 *    (target inside four blocks) it climbs 0.20 → 0.24 → 0.27 → 0.31 as the weapon comes back.
 *    Both are in [focusOn]: the player tracks hard in melee range with a ready weapon and barely
 *    bothers otherwise.
 *  - **Pitch is the same process at a lower gain.** Its steps therefore fall below the decisive
 *    threshold more often and get skipped more often, which is why the trace has |dy| == 0 on 21.5 %
 *    of ticks against 18.8 % for |dx| while both share the 15.9 % of ticks where the hand is idle.
 *
 * Output is quantized to a whole number of [RotationUtil.gcd] and returned already normalized: a
 * real mouse cannot deliver a fraction of a count, so the sub-quantum dither that [Rotation.normalize]
 * adds to keep the other modes off an exact GCD grid would here be a signature of its own.
 *
 * Three mechanisms were added after a behavioural audit against the same recording (2026-08-26);
 * all three are OFF on the converging path, so the hand-back invariants above hold unchanged:
 *
 *  - **Visuomotor delay + interception** ([reaction] / [lead] / [leadWindow]). The recorded player
 *    lags the target by ~3 ticks (cross-correlation minimum at k = −3) and never leads it.
 *    Undelayed, this class answered target motion in the very tick it happened — only the velocity
 *    filter's ~1 tick of group delay separated it from instant tracking, a phase no hand produces.
 *    The observation is now read [reaction] ticks late and thrown forward along the target's
 *    recent angular velocity, which is what buys the hitrate back — the since-removed ShardAngleSmooth measured
 *    the delay+lead pair at 72.3 % on target against 64.4 % for the delay alone at the same
 *    k = −3 phase. The defaults here are INFERRED from that sweep, not re-simulated for this
 *    class's dynamics — measure before trusting them.
 *  - **[deadzone]**. The hand stops when the observed error is close enough instead of parking
 *    exactly on the aim point: the commit gain used to land the crosshair on the anchor to within
 *    one count on every approach, while the recorded player is within 1° of the point on 0.3 % of
 *    ticks. The parked ticks already emitted zero counts, so the marginal stillness barely moves —
 *    what changes is the residual during stillness, from a spike at exactly zero to a spread.
 *  - **Turn reaction + soft intent compressor** ([turnThreshold] / [turnReactTicks], [softCap]).
 *    A wide jump of the requested aim point (a switch, an enemy blinking behind) gets a 1-2 tick
 *    freeze before the flick starts — an instant answer is the snap signature — and the
 *    multiplicative swing × spread tail, which on a 180° remainder could ask for a >100° single
 *    tick, saturates smoothly at a human flick scale. A hard clamp would pile a spike onto the
 *    delta histogram at the cap value (the classic clamp tell); a monotone compressor leaves no
 *    edge to fingerprint, and the tracking regime the statistics were tuned in lives well under
 *    its knee.
 */
@Suppress("TooManyFunctions")
class MultipointAngleSmooth(parent: ModeValueGroup<*>) : AngleSmooth("Multipoint", parent) {

    override val prefersFannedAimPoint: Boolean get() = true

    /**
     * The emitted movement is already a complete sample of the player's behaviour, pauses and
     * overshoots included, and it is on the mouse grid. Fail/ShortStop/Jitter would add hand-made
     * deviations on top of a measured distribution and push the result back off the grid.
     */
    override val suppressesPostProcessors: Boolean get() = true

    // --- Pause / movement structure -----------------------------------------------------------
    //
    // Run lengths are drawn from a discrete power law, `P(L >= n) = n^-tail`, which is what the
    // recorded pauses actually look like: 52 / 17 / 9 % at one, two and three ticks is a textbook
    // zeta head, and the tail carries the rare long freeze. Defaults reproduce a mean pause of 2.7
    // ticks against a mean movement run of 14.7, i.e. the measured 15.9 % stillness.

    /** Higher = pauses end sooner. `P(pause >= n) = n^-tail`; 1.25 gives median 1, p90 7. */
    private val pauseTail by float("PauseTail", 1.25f, 0.5f..3f)

    /** Higher = movement runs end sooner. 0.68 gives median 3, p90 41 (measured 5 and 41). */
    private val moveTail by float("MoveTail", 0.68f, 0.3f..2f)

    // --- Velocity ------------------------------------------------------------------------------
    //
    // The emitted step is not the intent: it is the intent plus what the hand was already doing,
    // which is what makes consecutive steps look related. A single-pole filter is the obvious way
    // to do that and is the wrong one - it decays at a constant ratio, so matching lag 1 at 0.585
    // forces lag 2 to 0.342 where the trace says 0.263. The trace decays faster than that, and at
    // a *constant ratio of 0.45* from lag 1 onwards, which identifies the shape: one pole at 0.45
    // with the freshest tick weighted above it. Impulse response 1, 0.65, 0.29, 0.13, ..., whose
    // autocorrelation is 0.581 / 0.261 / 0.118 / 0.053 against the measured 0.585 / 0.263 / 0.121 /
    // 0.028.

    /** How much of the carried velocity survives each tick. The measured lag2/lag1 ratio. */
    private val momentum by float("Momentum", 0.45f, 0f..0.9f)

    /** How much of a fresh intent spills into the following ticks. Sets the lag-1 correlation. */
    private val carry by float("Carry", 0.65f, 0f..1.5f)

    // --- Submovements ----------------------------------------------------------------------------

    /**
     * Chance per tick that the hand commits to a new submovement.
     *
     * A hand does not re-decide its speed every tick and it does not hold one speed through a whole
     * turn either: it delivers a submovement, then another. 0.6 puts one about every 1.7 ticks,
     * which with [strokeSwing] alternating leaves the push a period of a little over three — where
     * the recorded autocorrelation says the intent lives, given that it is gone by the fourth tick.
     */
    private val strokeRate by float("StrokeRate", 0.6f, 0.1f..1f)

    /**
     * How far each submovement swings past what the approach asks for. The next one swings the same
     * amount short, so the pair cancels and the average step is still the measured curve.
     *
     * Above 1 the short one runs backwards, and that is the only thing here that turns the direction
     * over while there is still angle to close — 1.6 puts the reversal rate on the measured 21.8 %.
     * It is also what fills in the measured spread of step sizes without a wider [stepSpread], since
     * one submovement in two is large and the next is near nothing.
     *
     * Lower is a tighter, less human hand: at 0 the crosshair tracks about twice as closely, at the
     * cost of the reversal rate and of most of the autocorrelation's decay.
     */
    private val strokeSwing by float("StrokeSwing", 1.6f, 0f..3f, "×")

    // --- Step size ------------------------------------------------------------------------------

    /** Fraction of the remaining angle covered per tick while the turn is still wide. */
    private val approachGain by float("ApproachGain", 0.22f, 0.05f..0.6f)

    /** Fraction of the remaining angle covered per tick on the final approach (the commit). */
    private val commitGain by float("CommitGain", 0.46f, 0.1f..1f)

    /** Where the two regimes meet: the plateau the approach flattens onto before committing. */
    private val commitStep by float("CommitStep", 1.3f, 0.1f..5f, "°")

    /** Log-normal spread of the intent around the median curve. 0 = every intent exactly on it. */
    private val stepSpread by float("StepSpread", 0.45f, 0f..1.5f)

    /** Steps under this many mouse counts are the nudges the player does not make. */
    private val decisiveStep by int("DecisiveStep", 5, 1..20, "counts")

    /**
     * How often a sub-decisive step is dropped instead of emitted: the error is left to accumulate
     * until it is worth a real movement. Most of the dip at 1-4 counts is already produced by the
     * gain curve and by the short half of each submovement pair, so this only has to carry the zeros
     * an axis has *beyond* the ticks where the whole hand is idle — 18.8 % against 15.9 % for yaw.
     * It is also why the pitch axis reads as still more often (21.5 %) than the yaw axis: its steps
     * fall under the threshold more often, so more of them are dropped.
     */
    private val smallStepSkip by float("SmallStepSkip", 0.1f, 0f..1f)

    /**
     * Pitch step size relative to yaw. Most of the measured 1:3 ratio comes for free from pitch
     * errors simply being smaller than yaw errors in combat; this carries the remainder.
     */
    private val pitchGain by float("PitchGain", 0.55f, 0.2f..1.5f, "×")

    // --- Target context --------------------------------------------------------------------------

    /** Inside this distance the player tracks at full gain. Measured plateau: 0.26-0.30 to 3 blocks. */
    private val trackKnee by float("TrackKnee", 3f, 0.5f..6f, "blocks")

    /** Where the fade bottoms out. Measured gain is 0.03 at 6-7 blocks and 0.00 past seven. */
    private val trackRange by float("TrackRange", 7.5f, 1f..12f, "blocks")

    /**
     * How much more the player tracks with the weapon ready than with it on cooldown. The measured
     * gain runs 0.204 at cooldown 0-0.2 against 0.299 at 0.8-1.0, a 1.47× swing about the middle.
     */
    private val cooldownGain by float("CooldownGain", 0.47f, 0f..1.5f)

    // --- Visuomotor delay & interception --------------------------------------------------------
    //
    // The recorded player LAGS the target by ~3 ticks and never leads it. The delay puts the
    // observation where a human's is; the lead is the prediction a hand runs on top of it (a
    // person who could not extrapolate could never hit anything moving), and it pays the delay
    // back in hitrate. Defaults INFERRED from the since-removed ShardAngleSmooth's measured sweep — see class doc.

    /** Ticks of delay on the observed target position. */
    private val reaction by int("Reaction", 1, 0..MAX_REACTION, "ticks")

    /** Ticks of the target's angular velocity extrapolated past the delayed observation. */
    private val lead by float("Lead", 1.0f, 0f..4f, "ticks")

    /** Ticks the target's angular velocity is averaged over (short = fresh, long = stale). */
    private val leadWindow by int("LeadWindow", 2, 1..MAX_REACTION, "ticks")

    // --- Deadzone -------------------------------------------------------------------------------

    /**
     * Close enough to stop: below this observed error the hand rests and the error grows back on
     * its own instead of the commit gain parking the crosshair exactly on the aim point. Divided
     * by the attention factor, so a distant target or a weapon on cooldown widens it and the aim
     * visibly stops bothering. One degree is deep inside a melee hitbox (~15°+ angular at three
     * blocks), so it costs no hits.
     */
    private val deadzone by float("Deadzone", 1.0f, 0f..8f, "°")

    // --- Turn reaction --------------------------------------------------------------------------

    /** A jump of the requested aim point at least this wide gets a reaction freeze first. */
    private val turnThreshold by float("TurnThreshold", 45f, 15f..180f, "°")

    /** Length of that freeze. Rare (switches, wide jumps) — the hitrate cost is a tick or two. */
    private val turnReactTicks by intRange("TurnReactTicks", 1..2, 0..5, "ticks")

    /** Whether the hand is currently in a movement run, and how long the current run still has. */
    private var moving = false
    private var stateTicks = 0

    /** One axis' share of the hand: what it is already doing, and what it decided to do last. */
    private class Axis {
        /** Velocity being carried into the next tick, in degrees. */
        var carried = 0f

        /** The current submovement's multiple of the approach, held until the next one. */
        var swing = 1f

        /** Which way the last submovement was pushed, so the next one goes the other way. */
        var pushedPast = false
    }

    private val yawAxis = Axis()
    private val pitchAxis = Axis()
    private var lastTick = -1

    // Delay line for the observed target (visuomotor delay + velocity estimate for the lead).
    private val delayedYaw = FloatArray(MAX_REACTION + 1)
    private val delayedPitch = FloatArray(MAX_REACTION + 1)
    private var delayHead = 0
    private var delayFill = 0

    // Turn-reaction state: freeze ticks left, refractory, and the previous requested aim point.
    private var reactionLeft = 0
    private var reactionRefractory = 0
    private var engaged = false
    private var prevTargetYaw = 0f
    private var prevTargetPitch = 0f

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        // No entity means the silent rotation is being handed back to the player's real one, and
        // RotationManager only releases the override once that residual is closed. A smoother that
        // can sit still forever, or that lets a carried velocity pull away from the target, wedges
        // the client. So on this path the pause length is capped, the swing and the skip are
        // switched off and only the part of the velocity that closes the residual is let out: every
        // movement tick then spends at least one mouse count of it and the hand-back terminates.
        val entity = rotationTarget.entity
        val converging = entity == null
        val rng = ThreadLocalRandom.current()

        forgetStaleVelocity()
        pushTarget(targetRotation)
        updateTurnReaction(targetRotation, converging)

        // The hand aims at the target as it was [reaction] ticks ago, thrown forward along the
        // target's recent angular velocity. The deadzone gate below runs on the OBSERVED (delayed,
        // un-led) error, mirroring the since-removed ShardAngleSmooth: prediction moves only the amplitude, never
        // the rest structure the stillness statistics were tuned on.
        val observed = if (converging) targetRotation else delayedTarget(targetRotation)
        val aimAt = if (converging) observed else leadTarget(observed)

        val gcd = RotationUtil.gcd
        val focus = if (entity == null) 1f else focusOn(entity)

        val observedError = hypot(
            RotationUtil.angleDifference(observed.yaw, currentRotation.yaw),
            RotationUtil.angleDifference(observed.pitch, currentRotation.pitch)
        )
        val resting = !converging && (
            reactionLeft > 0 || observedError <= deadzone / focus.coerceAtLeast(MIN_FOCUS)
        )
        if (reactionLeft > 0) {
            reactionLeft--
        }

        val remainingYaw = RotationUtil.angleDifference(aimAt.yaw, currentRotation.yaw)
        val remainingPitch = RotationUtil.angleDifference(aimAt.pitch, currentRotation.pitch)

        val hasMoved = advanceState(converging, rng) && !resting

        val yawCounts = axisCounts(
            axis = yawAxis,
            remaining = remainingYaw,
            gain = focus,
            hasMoved = hasMoved,
            converging = converging,
            gcd = gcd,
            rng = rng
        )
        val pitchCounts = axisCounts(
            axis = pitchAxis,
            remaining = remainingPitch,
            gain = pitchGain * focus,
            hasMoved = hasMoved,
            converging = converging,
            gcd = gcd,
            rng = rng
        )

        return Rotation(
            currentRotation.yaw + (yawCounts * gcd).toFloat(),
            (currentRotation.pitch + (pitchCounts * gcd).toFloat()).coerceIn(-90f, 90f),
            isNormalized = true
        )
    }

    /**
     * A gap in the tick stream means the hand was not on the mouse in between, so whatever it was
     * doing is not carried across it. A target *switch* deliberately is: a person swinging between
     * two opponents does not stop their arm first, and zeroing the velocity exactly when an
     * anticheat can see the target change would be an event-aligned artefact.
     */
    private fun forgetStaleVelocity() {
        val tick = player.tickCount
        if (tick < lastTick || tick - lastTick > 1) {
            yawAxis.carried = 0f
            pitchAxis.carried = 0f
            delayFill = 0
            reactionLeft = 0
            engaged = false
        }
        lastTick = tick
    }

    /** The requested aim as it arrives at the eye: pushed every tick, read back [reaction] ticks late. */
    private fun pushTarget(targetRotation: Rotation) {
        delayHead = (delayHead + 1) % delayedYaw.size
        delayedYaw[delayHead] = targetRotation.yaw
        delayedPitch[delayHead] = targetRotation.pitch
        if (delayFill < delayedYaw.size) {
            delayFill++
        }
    }

    /**
     * The target as it was [reaction] ticks ago. On a target switch this keeps aiming at the old
     * point for a moment — that is the reaction time a person spends on the switch, not a bug.
     */
    private fun delayedTarget(live: Rotation): Rotation {
        val back = min(reaction, delayFill - 1)
        if (back <= 0) {
            return live
        }

        val index = (delayHead - back + delayedYaw.size) % delayedYaw.size
        return Rotation(delayedYaw[index], delayedPitch[index])
    }

    /**
     * Interception: the observed point extrapolated [lead] ticks along the target's mean angular
     * velocity over the last [leadWindow] ticks. This is what pays the [reaction] delay back in
     * hitrate. Capped so a velocity spike cannot fling the aim.
     */
    private fun leadTarget(aim: Rotation): Rotation {
        if (lead <= 0f) {
            return aim
        }
        val span = min(leadWindow, delayFill - 1)
        if (span <= 0) {
            return aim
        }

        val oldest = (delayHead - span + delayedYaw.size) % delayedYaw.size
        val velocityYaw = RotationUtil.angleDifference(delayedYaw[delayHead], delayedYaw[oldest]) / span
        val velocityPitch = RotationUtil.angleDifference(delayedPitch[delayHead], delayedPitch[oldest]) / span
        return Rotation(
            aim.yaw + (velocityYaw * lead).coerceIn(-LEAD_CAP, LEAD_CAP),
            aim.pitch + (velocityPitch * lead).coerceIn(-LEAD_CAP, LEAD_CAP)
        )
    }

    /**
     * A jump in the requested aim point wider than [turnThreshold] — a target switch, an enemy
     * blinking behind — is answered with a short freeze first: a person spends a reaction time
     * noticing before the flick starts, and an instant answer is the snap signature. Never
     * triggers while converging or on first acquisition (KillAura's schedule must not be
     * surprised on the opening hit), and the refractory keeps a point-blank orbit from
     * chain-freezing the hand.
     */
    private fun updateTurnReaction(target: Rotation, converging: Boolean) {
        val previousYaw = prevTargetYaw
        val previousPitch = prevTargetPitch
        prevTargetYaw = target.yaw
        prevTargetPitch = target.pitch

        if (reactionRefractory > 0) {
            reactionRefractory--
        }

        if (converging) {
            reactionLeft = 0
            engaged = false
            return
        }
        if (!engaged) {
            engaged = true
            return
        }

        val jump = hypot(
            RotationUtil.angleDifference(target.yaw, previousYaw),
            RotationUtil.angleDifference(target.pitch, previousPitch)
        )
        if (jump >= turnThreshold && reactionLeft == 0 && reactionRefractory == 0) {
            reactionLeft = turnReactTicks.random()
            reactionRefractory = REACTION_REFRACTORY
        }
    }

    /**
     * Soft compressor on the drawn intent: linear to [SOFT_KNEE], then exponential saturation with
     * ceiling [SOFT_KNEE] + [SOFT_RANGE]. The tracking regime the statistics were tuned in lives
     * well under the knee and is untouched; what it removes is the superhuman tail — swing and
     * spread are multiplicative, so on a 180° remainder they could ask for a >100° single tick.
     * A hard clamp would pile a spike onto the delta histogram at the cap value; a smooth monotone
     * curve leaves no edge to fingerprint.
     */
    private fun softCap(value: Float): Float {
        val magnitude = abs(value)
        if (magnitude <= SOFT_KNEE) {
            return value
        }

        return sign(value) * (SOFT_KNEE + SOFT_RANGE * (1f - exp(-(magnitude - SOFT_KNEE) / SOFT_RANGE)))
    }

    /**
     * How much of the measured approach the player actually spends on this target, from the two
     * conditionals the recording shows besides the remaining angle: the distance to the target and
     * how much of the attack cooldown has come back.
     */
    private fun focusOn(entity: Entity): Float {
        val distance = player.eyePosition.distanceTo(entity.box.center).toFloat()
        val cooldown = player.getAttackStrengthScale(0f)
        return attention(distance) * (1f + cooldownGain * (cooldown - COOLDOWN_MIDPOINT))
    }

    /** Full gain inside [trackKnee], fading to [DISTANT_ATTENTION] at [trackRange]. */
    private fun attention(distance: Float): Float {
        if (distance <= trackKnee) {
            return 1f
        }

        val fade = (trackRange - distance) / max(trackRange - trackKnee, MIN_TRACK_FADE)
        return fade.coerceAtLeast(0f).pow(ATTENTION_SHAPE).coerceAtLeast(DISTANT_ATTENTION)
    }

    /**
     * Advances the pause/movement state machine and reports whether the hand moves this tick. The
     * two states alternate and each draws its own dwell time, which is what gives the measured run
     * lengths — the marginal stillness fraction is then just the ratio of their means.
     */
    private fun advanceState(converging: Boolean, rng: ThreadLocalRandom): Boolean {
        if (stateTicks <= 0) {
            moving = !moving
            stateTicks = if (moving) {
                drawRunLength(moveTail, MAX_MOVE_RUN, rng)
            } else {
                drawRunLength(pauseTail, if (converging) RESET_MAX_PAUSE else MAX_PAUSE, rng)
            }
        }

        // A long pause drawn before the hand-back began is cut short for the same reason.
        if (!moving && converging) {
            stateTicks = stateTicks.coerceAtMost(RESET_MAX_PAUSE)
        }

        stateTicks--
        return moving
    }

    /** Inverse-CDF draw from `P(L >= n) = n^-tail`, truncated at [cap]. */
    private fun drawRunLength(tail: Float, cap: Int, rng: ThreadLocalRandom): Int {
        val u = rng.nextDouble().coerceAtLeast(MIN_UNIFORM)
        val length = u.pow(-1.0 / tail.coerceAtLeast(MIN_TAIL)).toInt()
        return length.coerceIn(1, cap)
    }

    /**
     * The whole number of mouse counts this axis moves this tick, and the velocity it hands to the
     * next one.
     *
     * A pause emits nothing and feeds a zero intent, so the velocity bleeds away over the pause
     * instead of being resumed at speed after a long freeze — but the emitted step is a hard zero
     * rather than the tail of the filter, because the recorded hand stops dead on 15.9 % of ticks
     * and gliding to a halt would leave no exact zeros at all.
     */
    private fun axisCounts(
        axis: Axis,
        remaining: Float,
        gain: Float,
        hasMoved: Boolean,
        converging: Boolean,
        gcd: Double,
        rng: ThreadLocalRandom
    ): Int {
        val intent = if (hasMoved) {
            drawIntent(axis = axis, remaining = remaining, gain = gain, converging = converging, rng = rng)
        } else {
            0f
        }

        val velocity = (intent + axis.carried) / velocityNorm
        axis.carried = carry * intent + momentum * axis.carried

        if (!hasMoved) {
            return 0
        }

        // Whatever the hand was carrying may still point the old way; while handing the rotation
        // back, only the part of it that closes the residual is let out. |residual| is then
        // non-increasing whatever the velocity state was when the fight ended.
        val step = if (converging) {
            velocity.coerceIn(min(0f, remaining), max(0f, remaining))
        } else {
            velocity
        }

        var counts = (step / gcd).roundToInt()

        if (!converging && counts != 0 && abs(counts) < decisiveStep && rng.nextFloat() < smallStepSkip) {
            return 0
        }

        // Structural convergence for the hand-back: as long as a full count of residual is left,
        // a movement tick spends one, so the residual is strictly decreasing.
        if (converging && counts == 0 && abs(remaining) >= gcd) {
            counts = if (remaining > 0f) 1 else -1
        }

        return counts
    }

    /**
     * What the hand is trying to do this tick, in degrees: the measured median step for this
     * remainder, times however far the submovement it is in the middle of overreaches, warped by a
     * log-normal spread.
     *
     * The spread and the swing both go here rather than onto the emitted step on purpose. Noise
     * added after the velocity filter is independent from tick to tick and shows up directly as a
     * break in the correlation; noise added before it is smoothed along with everything else, so
     * the step keeps a hand's continuity while still being a draw rather than a curve.
     */
    private fun drawIntent(
        axis: Axis,
        remaining: Float,
        gain: Float,
        converging: Boolean,
        rng: ThreadLocalRandom
    ): Float {
        if (converging) {
            axis.swing = 1f
        } else if (rng.nextFloat() < strokeRate) {
            axis.pushedPast = !axis.pushedPast
            val push = strokeSwing * 2f * rng.nextFloat()
            axis.swing = if (axis.pushedPast) 1f + push else 1f - push
        }

        val approach = medianStep(abs(remaining)) * sign(remaining)
        val spread = exp(stepSpread * rng.nextGaussian().toFloat().coerceIn(-SPREAD_CLAMP, SPREAD_CLAMP))
        val intent = approach * axis.swing * gain * spread
        return if (converging) intent else softCap(intent)
    }

    /**
     * The measured approach curve: a constant fraction of the remainder while the turn is wide, a
     * plateau where the two regimes meet, and a larger fraction of the remainder once the target is
     * close. Never zero for a non-zero remainder, which is what the hand-back relies on.
     */
    private fun medianStep(magnitude: Float): Float =
        max(approachGain * magnitude, (commitGain * magnitude).coerceAtMost(commitStep))

    /** Scale that makes a velocity settle on the intent it is fed rather than a multiple of it. */
    private val velocityNorm: Float
        get() = 1f + carry / max(1f - momentum, MIN_MOMENTUM_HEADROOM)

    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        // Walk the same gain curve down from the current angle, then pay for the ticks the hand
        // will spend paused rather than closing distance. The delay and a possible turn-reaction
        // freeze are wall ticks on top (over-estimating keeps KillAura from being late).
        var remaining = currentRotation.angleTo(targetRotation)
        val budget = reaction + if (remaining >= turnThreshold) turnReactTicks.last else 0
        var ticks = 0
        while (remaining > ARRIVED_ANGLE && ticks < MAX_TICKS) {
            remaining -= medianStep(remaining)
            ticks++
        }

        return (ceil(ticks / movingFraction).toInt() + budget).coerceIn(1, MAX_TICKS)
    }

    /** Share of ticks spent moving, from the mean dwell time of the two states. */
    private val movingFraction: Float
        get() {
            val move = meanRunLength(moveTail, MAX_MOVE_RUN)
            val pause = meanRunLength(pauseTail, MAX_PAUSE)
            return (move / (move + pause)).coerceAtLeast(MIN_MOVING_FRACTION)
        }

    /** `E[L] = sum over n of P(L >= n)` for the truncated power law used by [drawRunLength]. */
    private fun meanRunLength(tail: Float, cap: Int): Float {
        val exponent = 1f - tail.coerceAtLeast(MIN_TAIL)
        val capped = cap.toFloat()
        return if (abs(exponent) < HARMONIC_EPS) {
            1f + ln(capped)
        } else {
            1f + (capped.pow(exponent) - 1f) / exponent
        }
    }

    private companion object {
        /** Longest movement run in the recording. */
        const val MAX_MOVE_RUN = 193

        /**
         * Longest pause. The recording's longest was 57 ticks, but a freeze that long inside a
         * fight costs hits, and truncating at 10 also lands the mean pause on the measured 2.7.
         */
        const val MAX_PAUSE = 10

        /** Pause cap while handing the rotation back, so convergence stays bounded. */
        const val RESET_MAX_PAUSE = 3

        /** Gaussian clamp for the log-normal intent spread (± this many sigma). */
        const val SPREAD_CLAMP = 2.5f

        /**
         * Curvature of the distance fade. The measured gain past the knee, as a fraction of the
         * in-melee plateau, is 0.71 / 0.44 / 0.36 / 0.10 at 3.5 / 4.5 / 5.5 / 6.5 blocks; a
         * straight line to zero at `TrackRange` raised to this power tracks that.
         */
        const val ATTENTION_SHAPE = 1.5f

        /**
         * Floor under the distance fade. The recording's gain reaches exactly zero past seven
         * blocks, but that is a player who *chose* not to track someone they were not fighting,
         * not one who could not: a module that asks to aim at something ten blocks away and gets
         * a step of zero forever never reaches its target, never fires `whenReached`, and reads as
         * a broken rotation. Ten times below the melee plateau closes such an angle slowly — about
         * six seconds for 60° — rather than never, and it only applies past 6.5 blocks, where the
         * measured gain has already fallen to 0.03.
         */
        const val DISTANT_ATTENTION = 0.1f

        /** Cooldown that gets the plain measured gain; below it the player tracks less. */
        const val COOLDOWN_MIDPOINT = 0.5f

        /** Close enough for [calculateTicks] to call the turn finished. */
        const val ARRIVED_ANGLE = 2f
        const val MAX_TICKS = 60

        const val MIN_UNIFORM = 1.0E-6
        const val MIN_TAIL = 0.05f
        const val MIN_MOVING_FRACTION = 0.05f
        const val MIN_MOMENTUM_HEADROOM = 0.05f
        const val MIN_TRACK_FADE = 0.1f
        const val HARMONIC_EPS = 1.0E-3f

        /** Longest observation delay the ring buffer can serve; upper bound of Reaction/LeadWindow. */
        const val MAX_REACTION = 4

        /** Ceiling on the lead offset, so a noisy velocity estimate cannot fling the aim. */
        const val LEAD_CAP = 30f

        /** Floor for the attention divisor under the deadzone. */
        const val MIN_FOCUS = 0.05f

        /** Intent magnitude where the soft compressor starts; the tracking regime lives below it. */
        const val SOFT_KNEE = 30f

        /** Compressor range: intents saturate below SOFT_KNEE + SOFT_RANGE. */
        const val SOFT_RANGE = 25f

        /** Ticks after a turn reaction before another may trigger (a point-blank orbit anti-chain). */
        const val REACTION_REFRACTORY = 10
    }
}
