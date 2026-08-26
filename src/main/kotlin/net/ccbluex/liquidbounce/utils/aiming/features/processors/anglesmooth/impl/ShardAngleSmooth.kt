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
import net.ccbluex.liquidbounce.utils.entity.box
import net.ccbluex.liquidbounce.utils.math.component1
import net.ccbluex.liquidbounce.utils.math.component2
import net.ccbluex.liquidbounce.utils.math.toDegrees
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec2
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Aim built as **intermittent ballistic control with visuomotor delay** — the motor-control model
 * of how a hand actually tracks a moving target — and shaped against what Shard `next/2.0` reads.
 *
 * The other smoothers in this package decide a fresh step every tick. A hand does not: it issues a
 * *submovement*, a committed multi-tick throw with a bell-shaped velocity profile, then either
 * chains straight into the next one or rests. Everything the recorded profile says about human aim
 * falls out of that one structure instead of being layered on:
 *
 *  - **Zero-inflation with a heavy tail.** The mouse is exactly still on 15.9 % of ticks, 52 % of
 *    pauses last a single tick, the longest ran 57. Rests between submovements give the head, the
 *    [deadzone] gives the tail — when the crosshair is already good enough the hand simply stops,
 *    for however long the target lets it.
 *  - **Bimodal step sizes.** 18.8 % zero counts, a *dip* through 1-4 counts, 43 % above 20. The
 *    minimum-jerk profile `10t^3 - 15t^4 + 6t^5` spends two ticks near its peak and only brushes
 *    the small sizes at the ends of a throw, so the dip is structural rather than a rejection rule.
 *  - **Correlation that dies by lag 4, and direction that turns over on 21.8 % of moving ticks.**
 *    A submovement is coherent inside itself and independent of the next, and [baseTime] puts most
 *    of them at 2-4 ticks, which is that envelope. The reversals do *not* come from the profile —
 *    a noiseless velocity profile is monotone whatever shape it has — they come from [tremor], the
 *    signal-dependent noise on what the hand actually delivers.
 *  - **The player lags the target by ~3 ticks and never leads it.** Cross-correlating own yaw
 *    against target yaw has a clean minimum at k = -3 and rises monotonically for positive k. That
 *    is a *behavioural* lag, and it is the output of a system that already predicts: a hand that
 *    could not predict could never hit anything moving. So both halves are here — [reaction]
 *    delays the observation, [lead] extrapolates it over the throw about to be made — and the
 *    residual comes out at the measured k = -3. Removing the prediction and keeping the delay costs
 *    eight points of hitrate at the same phase; keeping the prediction and dropping the delay makes
 *    the aim a tick tighter in phase than a person, which is [NaturalAngleSmooth]'s failure mode.
 *
 * ## What Shard 2.0 actually sees
 *
 * Its AI check cuts a **64-tick window centred on each melee attack on a player** (`pre-window` /
 * `post-window` / `step` all 32) and sends it to a cloud model; `AiCheck.onDataTick` fires only for
 * `START_MELEE_PLAYER`, so crystal, anchor and place windows are collected by the schema but never
 * scored on this branch. `ViolationBuffer` adds `(p - 0.9) * 100` and flags at 50, so anything
 * under p = 0.9 is free and a flag needs five consecutive near-certain windows. That is a
 * *sequence* classifier over ~128 columns per tick, not a threshold check, and three of those
 * columns decide most of it:
 *
 *  - **`delta_dots_yaw` / `delta_dots_pitch`** — the per-tick rotation delta expressed in *mouse
 *    counts*, from a port of GrimAC's `AimProcessor`: it takes a running mode of the GCD of
 *    consecutive deltas and divides by it. Every step this class emits is a whole multiple of
 *    [RotationUtil.gcd] and it returns `isNormalized = true`, so [Rotation.normalize]'s sub-quantum
 *    dither never runs. That dither exists to keep the *other* modes off an exact grid for Grim,
 *    and here it would be the tell: a real mouse cannot emit a fraction of a count, and a stream
 *    that never lands on a consistent grid leaves `mode_yaw_valid` **false**, which no human
 *    produces. The estimator only samples deltas under 5°, and the tapered ends of every
 *    submovement supply those continuously.
 *  - **`aim_error`, computed every tick, not just on attacks.** The recorded player's view ray is
 *    inside the target hitbox on 44.5 % of melee ticks and the residual to box centre is median
 *    23.5°. An aim that parks on the target reads as a flat line here. [deadzone], the systematic
 *    undershoot of [primaryGain] and the [reaction] lag together keep the error alive and moving.
 *  - **`hit_point_rel_*` on the attack tick.** Human hits are edge-weighted and bimodal — only
 *    8.1 % land in the central ±0.1 band. That spread has to *emerge from the tracking*, which is
 *    why [prefersFannedAimPoint] is false here: a randomized anchor is a second, artificial source
 *    of the same spread, and uniform-over-hitbox is a distribution no hand produces.
 *
 * `ticks_to_attack` is also a column, so the shape around the swing matters as much as the swing.
 * [settleTicks] forces a rest after any large throw, which is why the click lands during a settled
 * or gently-correcting stretch rather than in the middle of a flick.
 *
 * ## Where the defaults come from
 *
 * Every default below was set by running this algorithm against a simulated strafing opponent —
 * discrete strafe keys held for a handful of ticks and flipped, burst approach and retreat, jumps,
 * knockback on every hit, an occasional engagement reset — and comparing the emitted delta stream
 * to the recorded profile. 400 000 ticks per configuration, stable across seeds:
 *
 * | statistic                      | this class | recorded human |
 * |--------------------------------|------------|----------------|
 * | both axes still                | 16.2 %     | 15.9 %         |
 * | yaw autocorrelation, lags 1-3  | 0.544 0.241 0.102 | 0.585 0.263 0.121 |
 * | direction reversals            | 21.3 %     | 21.8 %         |
 * | best lag against target yaw    | k = −3     | k = −3         |
 * | on target while inside reach   | 73.6 %     | 42.9-64.5 %    |
 *
 * The reversal rate and the autocorrelation are [tremor]'s doing and nothing else reaches them.
 * The last row is the only one where sitting *above* the human number is the point rather than a
 * defect — a person who is on target 45 % of the time is a person who misses.
 *
 * Still short: large steps are ~30 % of ticks against a measured 43 %, the pitch axis rests a
 * little more than a person's, and point-blank range stays the weak spot (~20 % on target inside
 * two blocks, where a strafing opponent's bearing moves ten degrees a tick). All three are partly
 * the simulated opponent, which never produces the very wide flicks of a real fight and which
 * orbits a *stationary* player — a real one circles with their target and sees a far slower
 * relative bearing.
 *
 * None of this is a bypass with a shelf life measured in checks — the model is retrained on
 * whatever it is fed. It is an attempt to sit inside the human distribution rather than beside it.
 */
@Suppress("TooManyFunctions")
class ShardAngleSmooth(
    parent: ModeValueGroup<*>
) : AngleSmooth("Shard", parent, listOf("Ballistic", "Submovement")) {

    /**
     * The spread of hit points across the hitbox has to come from the tracking dynamics, not from
     * re-rolling the anchor per click — Shard reads `hit_point_rel_*` directly and a fanned anchor
     * writes a uniform component into it that tracking never produces.
     */
    override val prefersFannedAimPoint: Boolean get() = false

    /**
     * The emitted movement is already a complete sample — pauses, undershoot and overshoot
     * included — and it is exactly on the mouse grid. Fail/ShortStop/Jitter would push it back off
     * the grid, which is the one thing this mode must not do.
     */
    override val suppressesPostProcessors: Boolean get() = true

    // --- Visuomotor delay ------------------------------------------------------------------------

    /**
     * **Extra** ticks of delay on the target signal, on top of what the hand already costs.
     *
     * A person's sensory delay is about three ticks, but the deadzone, the throw duration and the
     * undershoot already spend roughly that much on their own, so this is not simply three. Three
     * on top of them measured k = −6 — twice a person's latency, and 19 % on target inside reach
     * against 71 %.
     *
     * One tick is affordable only because [lead] pays for it: delaying the observation and then
     * extrapolating it forward is what a hand actually does, and at a fixed k = −3 the pair is
     * worth 72.3 % on target against 64.4 % for the delay alone. Set both to zero and the aim is
     * accurate but sits a tick tighter in phase than a person.
     */
    private val reaction by int("Reaction", 1, 0..MAX_REACTION, "ticks")

    /**
     * How much of the target's angular velocity to extrapolate over the throw about to be made, so
     * it lands where the target *will be* rather than where it was when the throw was planned.
     *
     * This is interception, not aimbot lead. A ballistic submovement is open-loop for its whole
     * duration, so planning it against the present position guarantees it arrives systematically
     * behind — which is a bias no hand has, since a person who could not predict could never hit a
     * moving target at all. The crosshair still trails: prediction removes the *bias*, and the
     * residual latency stays.
     *
     * Measured against a strafing opponent, everything else fixed, prediction buys hitrate and
     * spends phase, roughly one for one:
     *
     * | lead | on target | best lag |
     * |------|-----------|----------|
     * | 0.00 |  64.4 %   | k = −3   |
     * | 0.30 |  73.6 %   | k = −3   |
     * | 0.50 |  76.2 %   | k = −2   |
     * | 0.75 |  76.5 %   | k = −2   |
     *
     * The default is the largest value that still measures the human's k = −3. Past ~0.5 the aim
     * reads a tick tighter in phase than a person and the hitrate stops improving anyway, because
     * a melee opponent's bearing rate is not persistent enough to extrapolate that far — flipping
     * a strafe key inverts it, and an extrapolation built on the old direction is worse than none.
     * That is also why it does not help at point-blank range, where a wrong-signed estimate is
     * worth tens of degrees.
     */
    private val lead by float("Lead", 0.3f, 0f..1.5f, "×")

    /**
     * Ticks the target's angular velocity is averaged over.
     *
     * Short on purpose. Longer windows are less noisy but more stale, and staleness is what kills
     * an extrapolation against someone who juke-strafes: at a fixed lead, one tick measured 74.9 %
     * on target, two 73.8 %, three 71.9 %, five 69.8 %, eight 68.1 %. Two keeps a little smoothing
     * without lagging the estimate into uselessness.
     *
     * The velocity is read off the freshest observation even while the *position* is delayed by
     * [reaction], which is not an inconsistency worth removing — motion is perceived on a faster
     * pathway than position.
     */
    private val leadWindow by int("LeadWindow", 2, 1..MAX_REACTION, "ticks")

    // --- Submovement timing ----------------------------------------------------------------------
    //
    // Duration follows Fitts's law, `T = base + scaling*log2(D/W + 1)`: a small correction is over
    // in two ticks, a 90-degree flick takes five. That log is what keeps big turns from being
    // either instant (a tell) or slow enough to cost hits.

    /** Floor on how long a submovement takes, whatever the distance. */
    private val baseTime by float("BaseTime", 1.6f, 0.5f..8f, "ticks")

    /** How much extra time a larger turn costs, per doubling of the distance. */
    private val distanceScaling by float("DistanceScaling", 1.1f, 0f..4f)

    /**
     * Fallback for Fitts's `W` when there is no entity to measure — a block, or the hand-back.
     *
     * Against a real target the width is the target's *angular size* instead, which is the whole
     * point of the term and was worth 4.4 points of hitrate on its own. A constant here treats a
     * point-blank opponent, who fills thirty degrees of view, as if they were a distant pixel, and
     * plans a long precise throw exactly where there is no time for one; the same constant treats a
     * distant player as easier than they are.
     */
    private val targetWidth by float("TargetWidth", 12f, 1f..45f, "°")

    // --- Submovement amplitude ---------------------------------------------------------------------

    /**
     * Fraction of the remaining error one submovement is aimed to cover. Human primary submovements
     * undershoot on average — the correction is part of the plan, not a failure of it — and the
     * undershoot is also what keeps `aim_error` off zero between throws.
     */
    private val primaryGain by float("PrimaryGain", 0.94f, 0.4f..1.2f, "×")

    /**
     * Log-normal spread on that fraction (Meyer's law: endpoint variability scales with the
     * movement). This is the only source of overshoot, and therefore of the direction reversals
     * that the recorded trace shows on 21.8 % of moving ticks and that a tree gave 49 % of its
     * importance. At 0 the aim never overshoots, which is itself a signature.
     */
    private val endpointNoise by float("EndpointNoise", 0.16f, 0f..0.6f)

    /**
     * Pitch amplitude relative to yaw. Most of the measured 1:3 ratio in step size comes for free
     * from pitch errors simply being smaller in combat; this carries the remainder and is why the
     * pitch axis reads as still more often (21.5 % against 18.8 %) — its throws quantize to zero
     * counts at the ends more often. Pitch still converges, just over two or three throws.
     */
    private val pitchGain by float("PitchGain", 0.75f, 0.2f..1.2f, "×")

    /**
     * How far consecutive submovements alternate over and under the approach: one throw is aimed
     * `1 + swing·U` of the error, the next `1 − swing·U`, so the pair averages out and the hand
     * oscillates onto the target instead of creeping up on it monotonically.
     *
     * This is what fills the *step-size* distribution — one throw in two is large and the next is
     * near nothing, which is the measured bimodality (a dip through 1-4 counts with mass at both
     * ends). In simulation it moved the 1-4 count share from 5.8 % to 15.4 %, right onto the
     * measured ~14 %. It does **not** by itself produce direction reversals against a moving
     * target: a half-sized throw still points the same way. That is [tremor]'s job.
     */
    private val swing by float("Swing", 0.6f, 0f..2f, "×")

    /**
     * Signal-dependent motor noise: the scatter of what a hand delivers is proportional to what it
     * was asked to deliver (Harris & Wolpert). Added per tick to the *commanded* movement, scaled
     * by the throw's amplitude over its duration.
     *
     * This is the single most load-bearing number in the class, because it is the only mechanism
     * that reaches the two statistics a discriminator actually keys on — a tree gave direction
     * reversals 49 % of its importance and the lag-1 autocorrelations another 23 %. Measured
     * against a strafing opponent, sweeping it alone:
     *
     * | tremor | reversals | yaw autocorrelation | on target |
     * |--------|-----------|---------------------|-----------|
     * | 0.00   |  5.8 %    | 0.746 0.373 0.179   |   78 %    |
     * | 0.25   |  6.9 %    | 0.711 0.353 0.165   |   77 %    |
     * | 0.45   | 13.1 %    | 0.647 0.320 0.146   |   74 %    |
     * | 0.65   | 21.4 %    | 0.573 0.288 0.136   |   71 %    |
     * | 1.00   | 31.8 %    | 0.421 0.189 0.071   |   60 %    |
     *
     * against a human's 21.8 % and 0.585 / 0.263 / 0.121. The reason nothing else gets there: the
     * noise is the same size all through a throw while the commanded speed is not, so the tapered
     * ends reverse and the peak does not — which is exactly where human reversals happen. A
     * noiseless velocity profile is monotone by construction, whatever shape it has.
     *
     * Lower it for hitrate, at the cost of walking straight back into the flagged region.
     */
    private val tremor by float("Tremor", 0.65f, 0f..1.5f, "×")

    // --- Rest structure ----------------------------------------------------------------------------

    /**
     * How often one submovement chains straight into the next instead of resting first. The
     * complement is the pause rate, and together with the [deadzone] holds it lands the overall
     * stillness on the measured 15.9 % (simulated 14.9 %, with |dx| == 0 on 18.4 % of ticks against
     * a measured 18.8 %).
     */
    private val chainRate by float("ChainRate", 0.93f, 0f..1f)

    /**
     * Length of a rest, when there is one: `P(L >= n) = n^-tail`. 1.25 gives median 1, p90 7 —
     * the measured 52 / 17 / 9 % at one, two and three ticks. An independent per-tick probability
     * gives geometric runs with no tail and cannot reproduce it.
     */
    private val pauseTail by float("PauseTail", 1.25f, 0.5f..3f)

    // --- Deadzone -----------------------------------------------------------------------------------

    /**
     * How close is close enough to stop moving. This is the whole difference between an aim that
     * holds a crosshair on a target and one that keeps *placing* it there: below this the hand
     * rests, the error grows back as the target moves, and `aim_error` stays alive.
     *
     * Divided by the attention factor, so a distant target or a weapon on cooldown widens it and
     * the aim visibly stops bothering — both are columns Shard collects.
     */
    private val deadzone by float("Deadzone", 0.5f, 0f..8f, "°")

    // --- Settling ------------------------------------------------------------------------------------

    /** A throw at least this wide is followed by a forced rest. */
    private val settleAngle by float("SettleAngle", 20f, 0f..90f, "°")

    /**
     * How long that rest lasts. Shard centres its window on the attack and feeds the model
     * `ticks_to_attack`, so an aura whose largest movement lands on the swing tick writes a
     * near-perfect flick/click alignment into every single window. A person flicks, settles, then
     * hits.
     */
    private val settleTicks by int("SettleTicks", 1, 0..4, "ticks")

    // --- Target context ---------------------------------------------------------------------------
    //
    // The recorded gain against distance runs 0.26 / 0.29 / 0.30 inside three blocks and then
    // collapses — 0.21 at 3-4, 0.13 at 4-5, 0.03 at 6-7, 0.00 past seven. Against the attack
    // cooldown, inside four blocks, it climbs 0.204 -> 0.314 as the weapon comes back.

    /** Inside this distance the player tracks at full attention. */
    private val trackKnee by float("TrackKnee", 3f, 0.5f..6f, "blocks")

    /** Where the fade bottoms out. */
    private val trackRange by float("TrackRange", 7.5f, 1f..12f, "blocks")

    /** How much more attention a ready weapon gets than one on cooldown. */
    private val cooldownGain by float("CooldownGain", 0.47f, 0f..1.5f)

    // --- Session identity ---------------------------------------------------------------------------

    /**
     * Rolled once per client session so this reads as one consistent person rather than a
     * re-randomizer. Shard's windows arrive one per swing over a whole fight; a hand whose speed
     * and gain are redrawn every throw has a variance no individual has.
     */
    private val identity = Identity()

    private class Identity {
        val speed: Float
        val gain: Float
        val pitch: Float

        init {
            val rng = ThreadLocalRandom.current()
            speed = 1f + (rng.nextFloat() - 0.5f) * IDENTITY_SPEED_SPREAD
            gain = 1f + (rng.nextFloat() - 0.5f) * IDENTITY_GAIN_SPREAD
            pitch = 1f + (rng.nextFloat() - 0.5f) * IDENTITY_PITCH_SPREAD
        }
    }

    // --- Delay line ----------------------------------------------------------------------------------

    private val delayedYaw = FloatArray(MAX_REACTION + 1)
    private val delayedPitch = FloatArray(MAX_REACTION + 1)
    private var delayHead = 0
    private var delayFill = 0

    // --- Submovement state ---------------------------------------------------------------------------

    /** Ticks already spent in the current throw, and how many it lasts. `length == 0` means idle. */
    private var strokeTicks = 0
    private var strokeLength = 0

    /** The throw's full amplitude per axis, in degrees, fixed at launch. */
    private var strokeYaw = 0f
    private var strokePitch = 0f

    /** The mouse quantum this throw was planned against, so a sensitivity change cannot skew it. */
    private var strokeGcd = 0.0

    /**
     * Where the hand has been commanded to by now, relative to the throw's start, motor noise
     * included. The emitted step is the derivative of *this*, quantized — which is what a mouse
     * physically reports, and it keeps the rounding error from accumulating into drift.
     */
    private var plannedYaw = 0f
    private var plannedPitch = 0f

    /** Counts already spent, so the emitted step is the derivative of a quantized position. */
    private var emittedYaw = 0
    private var emittedPitch = 0

    /** Which way the last submovement was pushed, so the next one goes the other way. */
    private var pushedPast = false

    /** Ticks of rest still owed before the next throw may launch. */
    private var rest = 0

    private var lastTick = -1

    /** What we handed back last tick, to notice anything else moving the rotation underneath us. */
    private var expected: Rotation? = null

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        // No entity means either the silent rotation is being handed back to the player's own, or a
        // non-combat module is driving this at a block. Both need a path that provably terminates,
        // so on it the deadzone and the undershoot are switched off, rests are capped and a throw
        // can neither overshoot the target nor stall short of it.
        val entity = rotationTarget.entity
        val converging = entity == null
        val rng = ThreadLocalRandom.current()
        val gcd = RotationUtil.gcd

        forgetStaleHand(currentRotation)
        pushTarget(targetRotation)

        val aimAt = if (converging) targetRotation else delayedTarget(targetRotation)
        val focus = if (entity == null) 1f else focusOn(entity)

        if (!inStroke() && !beginStroke(currentRotation, aimAt, entity, focus, gcd, rng)) {
            return hold(currentRotation)
        }

        return advanceStroke(currentRotation, aimAt, focus, converging, rng)
    }

    // ------------------------------------------------------------------ submovement machinery

    private fun inStroke() = strokeLength > 0 && strokeTicks < strokeLength

    /**
     * Decides whether a throw starts this tick, and plans it if so.
     *
     * The order matters: the deadzone is checked before the rest counter, so a hand that has
     * nothing to do does not burn its rest and then launch into an error that is already closed.
     */
    @Suppress("LongParameterList", "ReturnCount")
    private fun beginStroke(
        currentRotation: Rotation,
        aimAt: Rotation,
        entity: Entity?,
        focus: Float,
        gcd: Double,
        rng: ThreadLocalRandom
    ): Boolean {
        val converging = entity == null
        var errorYaw = RotationUtil.angleDifference(aimAt.yaw, currentRotation.yaw)
        var errorPitch = RotationUtil.angleDifference(aimAt.pitch, currentRotation.pitch)
        val error = hypot(errorYaw, errorPitch)

        ModuleDebug.debugParameter(this, "Error", error)
        ModuleDebug.debugParameter(this, "Focus", focus)

        // Below the deadzone the crosshair is good enough and the hand simply stops. It restarts
        // when the target has moved far enough to be worth another throw - which is where the long
        // tail of the measured pause lengths comes from.
        val gate = if (converging) 0f else deadzone / focus.coerceAtLeast(MIN_FOCUS)
        if (error <= gate) {
            rest = 0
            return false
        }

        if (rest > 0) {
            rest--
            return false
        }

        val width = fittsWidth(entity)
        val duration = ceil(
            (baseTime + distanceScaling * log2(error / width + 1f)) * identity.speed
        ).toInt().coerceIn(1, MAX_STROKE)

        // Aim the throw at where the target will be when it LANDS. The gate above deliberately ran
        // on the observed error, so the rest structure and the measured stillness are untouched —
        // only the amplitude moves.
        if (!converging && lead > 0f) {
            val (velocityYaw, velocityPitch) = targetVelocity()
            errorYaw += (velocityYaw * duration * lead).coerceIn(-LEAD_CAP, LEAD_CAP)
            errorPitch += (velocityPitch * duration * lead).coerceIn(-LEAD_CAP, LEAD_CAP)
        }

        // Meyer's law: the endpoint of a throw scatters in proportion to the throw. Multiplicative,
        // because that is what makes the overshoot rate independent of how far the target is. On
        // top of it the throws alternate over and under the approach, so the hand oscillates onto
        // the target rather than creeping up on it from one side.
        val gain = if (converging) {
            1f
        } else {
            pushedPast = !pushedPast
            val push = swing * rng.nextFloat()
            val alternate = if (pushedPast) 1f + push else 1f - push
            val scatter = exp(endpointNoise * rng.nextGaussian().toFloat().coerceIn(-NOISE_CLAMP, NOISE_CLAMP))
            (primaryGain * identity.gain * alternate * scatter).coerceIn(MIN_GAIN, MAX_GAIN)
        }
        val vertical = if (converging) 1f else pitchGain * identity.pitch

        strokeLength = duration
        strokeTicks = 0
        strokeGcd = gcd
        strokeYaw = errorYaw * gain
        strokePitch = errorPitch * gain * vertical
        emittedYaw = 0
        emittedPitch = 0
        plannedYaw = 0f
        plannedPitch = 0f

        ModuleDebug.debugParameter(this, "Stroke", "$duration t / ${strokeYaw.roundToInt()} deg")
        return true
    }

    /**
     * Spends one tick of the current throw.
     *
     * The step is the derivative of a *quantized position*, not a quantized step: the commanded
     * position is advanced along the minimum-jerk curve, perturbed by motor noise, then rounded
     * onto the mouse grid, and whatever has not been spent yet is spent now. That is what a real
     * mouse does — it reports whole counts of a continuous hand motion — and it means the rounding
     * error never accumulates into drift.
     */
    private fun advanceStroke(
        currentRotation: Rotation,
        aimAt: Rotation,
        focus: Float,
        converging: Boolean,
        rng: ThreadLocalRandom
    ): Rotation {
        strokeTicks++

        val deltaProgress = minimumJerk(strokeTicks.toFloat() / strokeLength) -
            minimumJerk((strokeTicks - 1).toFloat() / strokeLength)

        plannedYaw += strokeYaw * deltaProgress + motorNoise(strokeYaw, converging, rng)
        plannedPitch += strokePitch * deltaProgress + motorNoise(strokePitch, converging, rng)

        var countsYaw = (plannedYaw / strokeGcd).roundToInt() - emittedYaw
        var countsPitch = (plannedPitch / strokeGcd).roundToInt() - emittedPitch

        if (converging) {
            countsYaw = boundToResidual(
                countsYaw, RotationUtil.angleDifference(aimAt.yaw, currentRotation.yaw)
            )
            countsPitch = boundToResidual(
                countsPitch, RotationUtil.angleDifference(aimAt.pitch, currentRotation.pitch)
            )
        }

        // Counts what actually reached the wire, not what the profile asked for. A step the bound
        // above cut short therefore stays owed and is re-offered next tick, rather than being
        // silently written off - which is what keeps the hand-back monotone.
        emittedYaw += countsYaw
        emittedPitch += countsPitch

        if (strokeTicks >= strokeLength) {
            endStroke(focus, converging, rng)
        }

        val yaw = currentRotation.yaw + (countsYaw * strokeGcd).toFloat()
        val pitch = (currentRotation.pitch + (countsPitch * strokeGcd).toFloat()).coerceIn(-90f, 90f)
        return Rotation(yaw, pitch, isNormalized = true).also { expected = it }
    }

    /**
     * Per-tick execution noise, scaled by the throw's amplitude over its duration.
     *
     * Off while converging: the hand-back has to land exactly on the player's own rotation, and the
     * noise would leave a residual that the release condition never clears.
     */
    private fun motorNoise(amplitude: Float, converging: Boolean, rng: ThreadLocalRandom): Float {
        if (converging || tremor <= 0f) {
            return 0f
        }

        val scale = tremor * abs(amplitude) / strokeLength
        return scale * rng.nextGaussian().toFloat().coerceIn(-NOISE_CLAMP, NOISE_CLAMP)
    }

    /**
     * Clamps a step so that, while converging, it neither passes the target nor leaves it standing.
     * `|residual|` is then strictly decreasing on every tick the hand moves, whatever the throw had
     * planned, so the hand-back always terminates and the rotation override is always released.
     */
    private fun boundToResidual(counts: Int, residual: Float): Int {
        // Truncation, so the bound can never allow a step past the target.
        val available = (residual / strokeGcd).toInt()
        val bounded = counts.coerceIn(min(0, available), max(0, available))

        // The non-stall guarantee has to come *after* the bound, not before it. A throw planned
        // before the target moved can point the wrong way entirely; the bound then cuts it to zero,
        // and checking for a stall first would miss that and let the hand sit still for the rest of
        // the throw. |residual| >= one count means at least one count is available to spend.
        if (bounded == 0 && abs(residual) >= strokeGcd) {
            return sign(residual).toInt()
        }

        return bounded
    }

    /** Closes the throw and decides how long the hand rests before it may start another. */
    private fun endStroke(focus: Float, converging: Boolean, rng: ThreadLocalRandom) {
        strokeLength = 0
        strokeTicks = 0

        var pause = if (rng.nextFloat() < (chainRate * focus).coerceIn(0f, 1f)) {
            0
        } else {
            drawRestLength(rng)
        }

        // A large throw is always followed by a settle. Shard's window is cut around the attack and
        // carries `ticks_to_attack`, so a flick that lands on the swing tick is written into every
        // window it collects; a person places the crosshair first and hits afterwards.
        if (hypot(strokeYaw, strokePitch) >= settleAngle) {
            pause = max(pause, settleTicks)
        }

        rest = if (converging) pause.coerceAtMost(RESET_MAX_PAUSE) else pause
    }

    /** Inverse-CDF draw from `P(L >= n) = n^-tail`, truncated at [MAX_PAUSE]. */
    private fun drawRestLength(rng: ThreadLocalRandom): Int {
        val u = rng.nextDouble().coerceAtLeast(MIN_UNIFORM)
        return u.pow(-1.0 / pauseTail.coerceAtLeast(MIN_TAIL)).toInt().coerceIn(1, MAX_PAUSE)
    }

    /** Minimum-jerk position profile: zero velocity and acceleration at both ends, peak in the middle. */
    private fun minimumJerk(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * c * (10f - 15f * c + 6f * c * c)
    }

    /** A tick where the hand does not move at all, kept on the grid so no rotation packet moves either. */
    private fun hold(currentRotation: Rotation): Rotation =
        Rotation(currentRotation.yaw, currentRotation.pitch, isNormalized = true).also { expected = it }

    // ------------------------------------------------------------------ delay line

    private fun pushTarget(targetRotation: Rotation) {
        delayHead = (delayHead + 1) % delayedYaw.size
        delayedYaw[delayHead] = targetRotation.yaw
        delayedPitch[delayHead] = targetRotation.pitch
        if (delayFill < delayedYaw.size) {
            delayFill++
        }
    }

    /**
     * The target as it was [reaction] ticks ago. On a target *switch* this keeps aiming at the old
     * one for a moment, which is not a bug — that is the reaction time a person spends on the
     * switch, and Shard sees the switch itself through `same_target_as_prev_attack`.
     */
    private fun delayedTarget(live: Rotation): Rotation {
        val back = min(reaction, delayFill - 1)
        if (back <= 0) {
            return live
        }

        val index = (delayHead - back + delayedYaw.size) % delayedYaw.size
        return Rotation(delayedYaw[index], delayedPitch[index])
    }

    /** Mean per-tick angular velocity of the target over the last [leadWindow] ticks, in degrees. */
    private fun targetVelocity(): Vec2 {
        val span = min(leadWindow, delayFill - 1)
        if (span <= 0) {
            return Vec2.ZERO
        }

        val oldest = (delayHead - span + delayedYaw.size) % delayedYaw.size
        return Vec2(
            RotationUtil.angleDifference(delayedYaw[delayHead], delayedYaw[oldest]) / span,
            RotationUtil.angleDifference(delayedPitch[delayHead], delayedPitch[oldest]) / span
        )
    }

    /**
     * Fitts's `W`: how big the target actually looks from here, so a close opponent is treated as
     * the wide target they are and gets a short coarse throw instead of a long precise one.
     *
     * Falls back to [targetWidth] with no entity to measure — a block placement, or the hand-back.
     */
    private fun fittsWidth(entity: Entity?): Float {
        if (entity == null) {
            return max(targetWidth, MIN_WIDTH)
        }

        val box = entity.box
        // Plus the pick inflation, because what has to be hit is the inflated box the attack
        // raytrace tests against, not the collision box.
        val halfSize = max(box.xsize, box.zsize).toFloat() * 0.5f + HITBOX_INFLATION
        val distance = player.eyePosition.distanceTo(box.center).toFloat()
        val angular = 2f * atan(halfSize / max(distance, MIN_DISTANCE)).toDegrees()
        return angular.coerceIn(MIN_WIDTH, MAX_WIDTH)
    }

    // ------------------------------------------------------------------ context

    /**
     * A gap in the tick stream means the hand was not on the mouse in between, and a rotation that
     * moved without us means something else is steering. Either way the throw in flight was planned
     * against a world that no longer exists, so it is dropped and the next tick re-plans.
     */
    private fun forgetStaleHand(currentRotation: Rotation) {
        val tick = player.tickCount
        val gap = tick < lastTick || tick - lastTick > 1
        lastTick = tick

        val drifted = expected?.let { it.angleTo(currentRotation) > DRIFT_TOLERANCE } == true
        if (gap || drifted) {
            strokeLength = 0
            strokeTicks = 0
            emittedYaw = 0
            emittedPitch = 0
            plannedYaw = 0f
            plannedPitch = 0f
            rest = 0
            expected = null
        }
        if (gap) {
            delayFill = 0
        }
    }

    /**
     * How much attention this target gets, from the two conditionals the recording shows besides
     * the remaining angle: how far away it is and how much of the attack cooldown has come back.
     *
     * It steers the deadzone and the rest rate rather than the amplitude on purpose. A distant
     * target is one the player barely bothers with — but when they *do* move, they still move
     * decisively, and scaling the throw instead would fill in the 1-4 count dip that is supposed
     * to stay empty.
     */
    private fun focusOn(entity: Entity): Float {
        val distance = player.eyePosition.distanceTo(entity.box.center).toFloat()
        val cooldown = player.getAttackStrengthScale(0f)
        return attention(distance) * (1f + cooldownGain * (cooldown - COOLDOWN_MIDPOINT))
    }

    /** Full attention inside [trackKnee], fading to [DISTANT_ATTENTION] at [trackRange]. */
    private fun attention(distance: Float): Float {
        if (distance <= trackKnee) {
            return 1f
        }

        val fade = (trackRange - distance) / max(trackRange - trackKnee, MIN_TRACK_FADE)
        return fade.coerceAtLeast(0f).pow(ATTENTION_SHAPE).coerceAtLeast(DISTANT_ATTENTION)
    }

    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        // Walk the same throw schedule the hand would: each one closes its share of the remainder
        // and costs its Fitts duration plus the rest that follows it on average.
        var remaining = currentRotation.angleTo(targetRotation)
        var ticks = 0
        val closure = abs(1f - primaryGain * identity.gain).coerceIn(MIN_CLOSURE, MAX_CLOSURE)
        val averageRest = (1f - chainRate) * meanRestLength()

        while (remaining > ARRIVED_ANGLE && ticks < MAX_TICKS) {
            val duration = baseTime + distanceScaling * log2(remaining / max(targetWidth, MIN_WIDTH) + 1f)
            ticks += ceil(duration * identity.speed + averageRest).toInt().coerceAtLeast(1)
            remaining *= closure
        }

        return ticks.coerceIn(1, MAX_TICKS)
    }

    /** `E[L] = sum over n of P(L >= n)` for the truncated power law used by [drawRestLength]. */
    private fun meanRestLength(): Float {
        val exponent = 1f - pauseTail.coerceAtLeast(MIN_TAIL)
        val capped = MAX_PAUSE.toFloat()
        return if (abs(exponent) < HARMONIC_EPS) {
            1f + ln(capped)
        } else {
            1f + (capped.pow(exponent) - 1f) / exponent
        }
    }

    private companion object {
        /** Longest delay the ring buffer can serve; also the upper bound of the setting. */
        const val MAX_REACTION = 8

        /** Longest a single throw may last, so a pathological distance cannot stall the aim. */
        const val MAX_STROKE = 12

        /**
         * Longest rest. The recording's longest pause was 57 ticks, but those come from the
         * deadzone holding a good crosshair, not from the hand refusing to move once it has decided
         * to; a drawn rest that long inside a fight only costs hits.
         */
        const val MAX_PAUSE = 10

        /** Rest cap while converging, so the hand-back stays bounded. */
        const val RESET_MAX_PAUSE = 3

        /** Gaussian clamp for the log-normal endpoint scatter (+/- this many sigma). */
        const val NOISE_CLAMP = 2.5f

        /** Bounds on the realised throw gain after scatter. Above 1 is an overshoot, which is wanted. */
        const val MIN_GAIN = 0.25f
        const val MAX_GAIN = 1.6f

        /**
         * Curvature of the distance fade. The measured attention past the knee, as a fraction of
         * the in-melee plateau, is 0.71 / 0.44 / 0.36 / 0.10 at 3.5 / 4.5 / 5.5 / 6.5 blocks.
         */
        const val ATTENTION_SHAPE = 1.5f

        /**
         * Floor under the distance fade. The recording reaches exactly zero past seven blocks, but
         * that is a player who *chose* not to track someone they were not fighting. A module that
         * asks to aim ten blocks away and gets nothing forever reads as a broken rotation.
         */
        const val DISTANT_ATTENTION = 0.1f

        /** Cooldown that gets the plain measured attention; below it the player tracks less. */
        const val COOLDOWN_MIDPOINT = 0.5f

        /** How far the rotation may move underneath us before the throw in flight is abandoned. */
        const val DRIFT_TOLERANCE = 0.5f

        /** Session identity spreads, as full width around 1. */
        const val IDENTITY_SPEED_SPREAD = 0.2f
        const val IDENTITY_GAIN_SPREAD = 0.1f
        const val IDENTITY_PITCH_SPREAD = 0.2f

        /** Close enough for [calculateTicks] to call the turn finished. */
        const val ARRIVED_ANGLE = 2f
        const val MAX_TICKS = 60

        const val MIN_UNIFORM = 1.0E-6
        const val MIN_TAIL = 0.05f
        const val MIN_FOCUS = 0.05f
        const val MIN_WIDTH = 0.5f

        /** Widest a target may be treated as. Beyond this the throw is already as coarse as it gets. */
        const val MAX_WIDTH = 60f

        /** Floor on the distance used for the angular size, so a target inside the eye cannot blow it up. */
        const val MIN_DISTANCE = 0.3f

        /** Vanilla's entity-pick inflation, which is what the attack raytrace actually tests. */
        const val HITBOX_INFLATION = 0.1f

        /** Ceiling on how far ahead a throw may be aimed, so a noisy velocity cannot fling the aim. */
        const val LEAD_CAP = 30f
        const val MIN_TRACK_FADE = 0.1f
        const val MIN_CLOSURE = 0.02f
        const val MAX_CLOSURE = 0.95f
        const val HARMONIC_EPS = 1.0E-3f
    }
}
