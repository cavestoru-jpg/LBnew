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
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.utils.VisibilityPredicate
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.firstHit
import net.ccbluex.liquidbounce.utils.math.fma
import net.ccbluex.liquidbounce.utils.math.minus
import net.ccbluex.liquidbounce.utils.math.pointAtProportion
import net.ccbluex.liquidbounce.utils.math.toDegrees
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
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
 * Multipoint — a rotation whose entire structure is the multipoint constellation on the target
 * hitbox. Nothing here is a "path to the target with humanization sprinkled on top": the points
 * ARE the path, and the speed is derived from them.
 *
 * **The chain.** Every rebuild samples a dense constellation across the hitbox (a deterministic
 * skeleton — center, face centers, inset corners — plus [samples] random interior points), raycasts
 * each one and keeps only the spots that genuinely intersect the box and pass the visibility
 * predicate. Out of that pool it assembles an ordered chain:
 *
 *  1. **Entry** — the validated point closest in angle to where the crosshair currently is. This is
 *     the big approach flick.
 *  2. **Sweep** — [chainPoints] intermediate validated points, ordered by angular distance from the
 *     entry, so the crosshair crawls *across* the hitbox instead of parking on one pixel.
 *  3. **Anchor** — a random pick from the edge-biased best scores, where the chain comes to rest.
 *
 * Because every waypoint after the entry is a point that already provably hits the box, the whole
 * late phase of the motion cannot miss — the humanization happens *inside* the hitbox. Candidates
 * additionally have to hold an angular **slack** to the silhouette ([Safety]) that scales with the
 * target's relative speed, so the chain never rests on the very edge of a box that is about to move
 * out from under it.
 *
 * **Speed is built around the multipoints.** There is no global "turn speed" driving the motion.
 * Each leg of the chain gets its own tick budget from Fitts's law on *that leg's* angular length
 * (`T = base + scaling·log2(D/W + 1)`, times [sweepScale] for the short in-box legs), and the
 * per-tick step is the minimum-jerk share of the leg's remaining delta. Long approach leg → fast,
 * short sweep legs → slow micro-motion. [maxTurnSpeed] is only a safety ceiling.
 *
 * **Smoothness** is structural, not cosmetic: the emitted step IS a persistent velocity state, and
 * that velocity may only change by [jerk] °/t per tick. A speed discontinuity is therefore
 * impossible regardless of what the chain does — legs hand over to each other with the velocity
 * carried across, and the chain advances to the next point *before* fully arriving ([arrive]) so
 * corners are rounded rather than stopped at.
 *
 * **Deviation (отводка).** Every emitted mouse movement is bent off the hitbox: a slowly wandering
 * radial offset pointing *away* from the box center ([Deviation.outward]) plus a per-step nudge
 * perpendicular to the current motion ([Deviation.perStep]). Both are measured in **angular radii
 * of the target's hitbox**, not absolute degrees, so `1.0` means "about the silhouette edge"
 * whether the target is at melee range or across the map — an absolute-degree offset is the whole
 * box up close and invisible from range. The crosshair therefore never sits on the geometric
 * optimum and never travels a clean line toward it: the aim error has low-frequency structure
 * instead of being white and ~zero, which is the cheapest tell there is.
 * [Deviation.keepHittable] (default on) pulls the total offset back until the ray still intersects
 * the box, so the deviation is free hitrate-wise; turning it off lets the crosshair genuinely
 * wander off the hitbox.
 *
 * **The deviation is spent inside the attack cooldown** ([Deviation.Cooldown]), which is what keeps
 * "aims off the hitbox" from meaning "misses". Right after a hit there are ~12 ticks in which no
 * attack can land wherever the crosshair points, so the offset runs at full there; as the cooldown
 * fills it is walked back to zero — rate-limited, but never slower than what makes it home in the
 * ticks remaining — so the strike tick is always taken from the anchor on the hitbox.
 *
 * **Noise, everywhere.** Pink (1/f) tremor with a shared cross-axis component and signal-dependent
 * amplitude, held white micro-jitter, an Ornstein-Uhlenbeck drift, value-noise torque on the
 * velocity vector, per-tick gaussian noise on the leg pace, and an idle-drift scale so a settled
 * crosshair is never frame-perfect still.
 *
 * **Speed randomization is non-stationary and per axis** ([Identity]): a session-persistent pace
 * and axis balance, a slow warmup/fatigue walk over minutes, an independent gain per axis re-rolled
 * every leg, and a signed per-leg warp of the velocity profile ([legSkew]). Otherwise every leg
 * draws from one fixed distribution and both axes cover the same fraction of their delta each tick,
 * which makes the base trajectory a straight diagonal and lets a single fitted distribution describe
 * the whole trace. [Shaping] adds separate accelerate/decelerate knees per axis, and
 * [LowDeltaFilter] keeps a settled aim from emitting the stream of near-zero deltas that is the
 * clearest signature of a locked-on bot.
 *
 * Grim notes: this only produces rotations. They go through the normal RotationManager pipeline
 * (grid-dithered [Rotation.normalize]); all deltas are wrapDegrees-based and continuous, and no
 * packets are sent from here.
 */
@Suppress("TooManyFunctions")
class MultipointAngleSmooth(parent: ModeValueGroup<*>) : AngleSmooth("Multipoint", parent) {

    // --- Constellation -------------------------------------------------------------------------

    /** Random interior points sampled per rebuild, on top of the 15-point deterministic skeleton. */
    private val samples by int("Samples", 40, 8..128, "pts")

    /** Intermediate multipoints between the entry point and the resting anchor. */
    private val chainPoints by intRange("ChainPoints", 2..4, 0..8, "pts")

    /** Proportion of the box left untouched on each face, so we never aim flush against an edge. */
    private val edgeMargin by float("EdgeMargin", 0.10f, 0.02f..0.45f)

    /** Anchor scoring bonus for points away from the box center — biases the rest spot off-center. */
    private val edgeBias by float("EdgeBias", 0.40f, 0f..1f)

    /** How long the chain rests on its anchor before sweeping to a fresh constellation. */
    private val holdTicks by intRange("HoldTicks", 5..11, 1..40, "ticks")

    /** Ticks of the target's own velocity the candidate points are shifted by before validation. */
    private val lead by float("Lead", 1f, 0f..4f, "ticks")

    /** Accept points hidden behind blocks when nothing on the box is currently visible. */
    private val throughWalls by boolean("ThroughWalls", false)

    /** Angle the resolved aim target must move before the whole chain is rebuilt. */
    private val regenerateThreshold by float("RegenerateThreshold", 12f, 0f..90f, "°")

    /**
     * Keeps the chain off the silhouette edge of a *moving* target.
     *
     * [edgeMargin] alone cannot do this: it is an inset in box proportions, so it knows nothing
     * about how fast the target is travelling. A point 10 % in from the corner of a standing player
     * is perfectly safe and the same point on someone strafing past is a miss, because between the
     * tick the rotation is computed and the tick the server validates the attack the box has moved
     * out from under it — and [edgeBias] deliberately pushes the anchor toward exactly that edge.
     *
     * So every candidate is instead required to hold a real **angular slack**: rotations offset by
     * ±slack in yaw and pitch must still intersect the box. The slack itself is derived from how
     * far the target travels *relative to us* over [ticks], so it grows automatically with the
     * opponent's speed and shrinks with distance.
     */
    private inner class Safety : ToggleableValueGroup(this, "Safety", true) {
        /**
         * Ticks of relative target motion an anchor must be able to survive. The aim already tracks
         * the box every tick (the chain is stored as box-relative proportions), so this only has to
         * cover the send latency — a rotation set on tick N reaches the wire in tick N+1.
         */
        val ticks by float("Ticks", 1.5f, 0f..6f, "ticks")

        /** Angular slack required regardless of motion, so a still target is not aimed at edge-on. */
        val minAngle by float("MinAngle", 1.5f, 0f..15f, "°")
    }

    private val safety = tree(Safety())

    // --- Speed, derived from the chain ---------------------------------------------------------

    /** Fitts `a` — baseline duration of a leg regardless of its length. */
    private val baseTime by floatRange("BaseTime", 1.6f..2.6f, 0.5f..20f, "ticks")

    /** Fitts `b` — how much extra time a longer leg costs (logarithmic in its angle). */
    private val distanceScaling by float("DistanceScaling", 1.15f, 0f..5f)

    /** Fitts `W` — assumed target angular size; smaller makes long legs proportionally slower. */
    private val targetWidth by float("TargetWidth", 7f, 1f..45f, "°")

    /** Duration multiplier for the short in-box sweep legs — they are deliberately lazier. */
    private val sweepScale by float("SweepScale", 1.7f, 0.5f..6f, "×")

    /** Advance to the next multipoint at this fraction of the leg length (rounds the corners). */
    private val arrive by float("Arrive", 0.28f, 0.05f..0.9f)

    /** Safety ceiling only — the leg budgets, not this, set the actual pace. */
    private val maxTurnSpeed by float("MaxTurnSpeed", 70f, 5f..180f, "°/t")

    /** Maximum change of the emitted per-tick step. This is what makes the motion C¹ smooth. */
    private val jerk by float("Jerk", 22f, 1f..180f, "°/t²")

    /** Per-tick gaussian noise on the leg pace, so the velocity profile is never metronomic. */
    private val speedNoise by floatRange("SpeedNoise", 0.10f..0.30f, 0f..1f)

    /**
     * Per-leg signed warp of the minimum-jerk velocity profile. At 0 every leg runs the same
     * symmetric bell with peak speed at exactly the halfway point — no real flick peaks dead-center,
     * and one fixed easing curve is a fingerprint. A positive roll front-loads the leg (fast launch,
     * long homing tail), a negative one back-loads it.
     *
     * The warp is endpoint-preserving (0→0, 1→1), so the leg still lands exactly on its waypoint.
     */
    private val legSkew by float("LegSkew", 0.4f, 0f..1f)

    /**
     * Makes the speed distribution non-stationary and unties the two axes.
     *
     * Without this every leg draws its pace from the same fixed distribution forever, and yaw and
     * pitch share one pace and one leg budget — so both axes converge proportionally and the base
     * trajectory is a straight diagonal in (yaw, pitch). A classifier fitting speed statistics over
     * a whole trace then matches a single distribution perfectly, which is the cheapest tell there
     * is. Here the pace carries a session identity, a slow warmup/fatigue walk, and an independent
     * per-leg gain on each axis.
     */
    private inner class Identity : ToggleableValueGroup(this, "Identity", true) {
        /** How far this session's persistent pace and axis gains may deviate from 1 (±fraction). */
        val warp by float("Warp", 0.12f, 0f..0.4f)

        /** Pitch runs at this fraction of yaw's pace — real hands turn horizontally faster. */
        val pitchRatio by float("PitchRatio", 0.82f, 0.4f..1.2f, "×")

        /** Per-leg re-roll of the axis gains on top of the session identity (±fraction). */
        val axisJitter by float("AxisJitter", 0.12f, 0f..0.5f)

        /** Amplitude of the slow warmup/fatigue walk of the overall pace (±fraction). */
        val drift by float("Drift", 0.15f, 0f..0.5f)

        /** Value-noise rate of that walk. Tiny on purpose: it should play out over minutes. */
        val driftRate by float("DriftRate", 0.01f, 0.001f..0.2f)
    }

    private val identity = tree(Identity())

    /**
     * Asymmetric shaping layered on the profile: a delta-proportional factor with separate knees
     * for the far (accelerating) and near (decelerating) regimes, floored so it can never stall.
     * Real motion does not accelerate and brake on the same curve, and the knees are per axis so
     * the two never brake in lockstep.
     */
    private inner class Shaping : ToggleableValueGroup(this, "Shaping", true) {
        val yawAccel by float("YawAccel", 3f, 0.1f..60f, "°")
        val pitchAccel by float("PitchAccel", 4f, 0.1f..60f, "°")
        val yawDecel by float("YawDecel", 8f, 0.1f..90f, "°")
        val pitchDecel by float("PitchDecel", 10f, 0.1f..90f, "°")

        /** Floor on the factor, so a near-settled axis still closes instead of creeping forever. */
        val minFactor by float("MinFactor", 0.5f, 0.05f..1f, "×")
    }

    private val shaping = tree(Shaping())

    /**
     * Continuous elliptical wander of the resolved aim point around its multipoint, instead of
     * holding one spot until the chain is rebuilt. Two independent oscillators — a circle in the
     * box's XZ plane plus a vertical one — at unrelated rates trace a Lissajous figure that never
     * closes on itself, and it is smooth by construction rather than a random re-pick.
     *
     * Amplitudes are in box proportions, so they follow the target's size. If an orbited point
     * would lose the [Safety] slack, that tick falls back to the un-orbited point.
     */
    private inner class Orbit : ToggleableValueGroup(this, "Orbit", true) {
        val horizontal by float("Horizontal", 0.06f, 0f..0.45f, "bbox")
        val vertical by float("Vertical", 0.10f, 0f..0.45f, "bbox")

        /** Keep the two rates in an unrelated ratio so the figure does not repeat. */
        val horizontalRate by float("HorizontalRate", 0.21f, 0.005f..2f, "rad/t")
        val verticalRate by float("VerticalRate", 0.13f, 0.005f..2f, "rad/t")
    }

    private val orbit = tree(Orbit())

    /**
     * Replaces a sub-threshold rotation delta with a plausible one.
     *
     * A stream of near-zero deltas is the signature of a bot locked onto a target, and tiny deltas
     * are exactly where sensitivity/GCD analysis is most reliable — a sub-quantum delta is something
     * a real mouse cannot produce. Note [Rotation.normalize] takes the opposite position downstream
     * (it keeps an exactly-zero delta at zero so a still player emits no rotation packets); that
     * rule is about an idle player, while this only fires while a target is being aimed at, where a
     * rotation goes out on every tick regardless.
     *
     * The replacement keeps the direction the axis was already moving and is validated against the
     * [Safety] slack — it is mirrored, then dropped entirely, rather than costing a hit.
     */
    private inner class LowDeltaFilter : ToggleableValueGroup(this, "LowDeltaFilter", true) {
        val threshold by float("Threshold", 0.15f, 0f..5f, "°")

        /**
         * Kept deliberately sub-degree. The replacement has to clear a couple of sensitivity
         * quanta to look like a real mouse movement (the GCD is ~0.15° at sensitivity 0.5), but it
         * must stay under [SETTLE_DEG] — a replacement larger than the settle threshold would mean
         * the chain never counts as arrived, so the idle behaviour never engages and the crosshair
         * wobbles by a full degree forever.
         */
        val replace by floatRange("Replace", 0.20f..0.50f, 0f..10f, "°")
    }

    private val lowDeltaFilter = tree(LowDeltaFilter())

    // --- Deviation off the hitbox --------------------------------------------------------------

    private inner class Deviation : ToggleableValueGroup(this, "Deviation", true) {
        /**
         * Magnitude of the persistent offset pointing away from the hitbox center, measured in
         * **angular radii of the target's hitbox** rather than absolute degrees.
         *
         * Absolute degrees are the wrong unit here: a player box spans ~11° horizontally and ~33°
         * vertically at 3 blocks but several times that at melee range, so a fixed "0.5°" offset is
         * a rounding error on the box at any realistic distance — the crosshair never visibly
         * leaves it. In box radii, `1.0` is roughly the silhouette edge along the offset direction,
         * so `> 1.0` reliably takes the aim off the hitbox at every distance. Scaling is elliptical
         * (separate yaw/pitch radii) so it follows the box's actual shape.
         */
        val outward by floatRange("Outward", 0.40f..0.90f, 0f..4f, "×box")

        /** Sideways nudge applied to every single emitted movement, also in box radii. */
        val perStep by float("PerStep", 0.30f, 0f..2f, "×box")

        /**
         * Absolute ceiling on the total deviation. At point-blank the hitbox spans a huge angle,
         * and an unclamped box-radius offset would fling the crosshair right off the screen.
         */
        val maxAngle by float("MaxAngle", 20f, 0f..90f, "°")

        /** Value-noise rate of the offset's direction and magnitude wander (lower = slower). */
        val wander by float("Wander", 0.06f, 0.005f..1f)

        /**
         * How fast the offset itself may change, i.e. how quickly the crosshair swings off the box
         * and back. The offset is added on top of the jerk-limited step, so without this cap it
         * would be the one part of the motion that can teleport. When [Cooldown] is on this is only
         * a floor — the return is always allowed to go faster when it has to beat the cooldown.
         */
        val slew by float("Slew", 8f, 0.5f..90f, "°/t")

        /**
         * Scale the total deviation back until a ray from the deviated rotation still intersects
         * the hitbox. On = the deviation is hitrate-free; off = the crosshair may leave the box.
         */
        val keepHittable by boolean("KeepHittable", true)

        /**
         * Spends the deviation **inside the weapon's attack cooldown** instead of at random.
         *
         * The whole point of aiming off the hitbox is to not look like an aimbot, and the whole
         * point of an aimbot is to land the hit. Those only conflict if the deviation is active at
         * the moment the click goes out — so tie it to the cooldown: right after a hit there are
         * ~12 ticks in which no attack can land no matter where the crosshair points, and the
         * deviation is free there. As the cooldown fills, the offset is walked back to zero so the
         * strike tick is always taken from the anchor on the hitbox. Diverted between hits, honest
         * on the hit.
         */
        inner class Cooldown : ToggleableValueGroup(this, "Cooldown", true) {
            /** Cooldown progress up to which the deviation stays at full, then it ramps home. */
            val holdUntil by float("HoldUntil", 0.55f, 0f..1f)

            /**
             * Be fully back on the anchor this many ticks BEFORE the weapon is actually ready.
             * A rotation set on tick N only reaches the wire in tick N+1's move packet, so a margin
             * here is what keeps the strike tick clean.
             */
            val returnTicks by int("ReturnTicks", 3, 0..20, "ticks")
        }

        val cooldown = tree(Cooldown())
    }

    private val deviation = tree(Deviation())

    // --- Noise ---------------------------------------------------------------------------------

    private inner class Tremor : ToggleableValueGroup(this, "Tremor", true) {
        val yaw by floatRange("Yaw", 0.04f..0.12f, 0f..2f, "°")
        val pitch by floatRange("Pitch", 0.03f..0.09f, 0f..2f, "°")

        /** 0 = independent per-axis noise, 1 = fully shared — real motor noise is correlated. */
        val coupling by float("Coupling", 0.50f, 0f..1f)

        /** Harris-Wolpert: tremor amplitude scales with the current speed, vanishing at the settle. */
        val signalNoise by float("SignalNoise", 0.55f, 0f..1f)
    }

    private inner class Jitter : ToggleableValueGroup(this, "Jitter", true) {
        val yaw by floatRange("Yaw", 0f..0.07f, 0f..2f, "°")
        val pitch by floatRange("Pitch", 0f..0.05f, 0f..2f, "°")

        /** Ticks a sample is held for — holding reads as a drifting hand, not 20 Hz shake. */
        val interval by intRange("Interval", 1..3, 1..20, "ticks")
    }

    private inner class Drift : ToggleableValueGroup(this, "Drift", true) {
        val maxYaw by float("MaxYaw", 0.7f, 0f..10f, "°")
        val maxPitch by float("MaxPitch", 0.4f, 0f..10f, "°")
        val step by float("Step", 0.06f, 0.001f..2f, "°")
        val reversion by float("Reversion", 0.05f, 0f..1f)
    }

    private inner class Torque : ToggleableValueGroup(this, "Torque", true) {
        /** Rotation applied to the velocity vector per tick, so the path meanders organically. */
        val amplitude by float("Amplitude", 0.06f, 0f..0.5f, "rad")
        val rate by float("Rate", 0.12f, 0.01f..1f)

        /** Below this angle to the waypoint the torque fades out, so it can't push off the box. */
        val fadeAngle by float("FadeAngle", 6f, 0f..45f, "°")
    }

    private val tremor = tree(Tremor())
    private val jitter = tree(Jitter())
    private val drift = tree(Drift())
    private val torque = tree(Torque())

    /** Fraction of the noise kept once the chain has come to rest on its anchor. */
    private val idleDrift by float("IdleDrift", 0.6f, 0f..1f, "×")

    // --- Chain state ---------------------------------------------------------------------------

    /** The multipoint chain, stored as box-relative proportions so it tracks the moving target. */
    private val chain = ArrayList<Vec3>(MAX_CHAIN)
    private var waypointIndex = 0
    private var chainDone = false
    private var holdLeft = 0
    private var plannedTarget: Rotation? = null

    private var legTick = 0
    private var legTicks = 1
    private var legArrive = ARRIVE_MIN_DEG
    private var ticksSinceBuild = Int.MAX_VALUE

    // --- Motion state --------------------------------------------------------------------------

    private var velYaw = 0f
    private var velPitch = 0f
    private var lastCallAt = 0L

    /** Session identity: this "player" keeps one pace and one axis balance for the whole session. */
    private val sessionPace: Float
    private val sessionYaw: Float
    private val sessionPitch: Float

    init {
        val rng = ThreadLocalRandom.current()
        val warp = identity.warp
        sessionPace = 1f + (rng.nextFloat() - 0.5f) * warp
        sessionYaw = 1f + (rng.nextFloat() - 0.5f) * warp
        sessionPitch = 1f + (rng.nextFloat() - 0.5f) * warp
    }

    /** Per-leg axis gains and profile skew, re-rolled by [rollLegIdentity]. */
    private var legYawGain = 1f
    private var legPitchGain = 1f
    private var legSkewValue = 0f

    /** Slow warmup/fatigue multiplier on the pace, and the noise driving its wander. */
    private var paceDrift = 1f
    private var sessionTicks = 0L
    private val noiseDrift = ValueNoise()

    /** Phases of the two aim-point orbit oscillators. */
    private var orbitPhaseH = 0.0
    private var orbitPhaseV = 0.0

    /** Per-axis angular slack required from the silhouette this tick, see [updateSlack]. */
    private var slackYaw = 0f
    private var slackPitch = 0f

    // --- Noise state ---------------------------------------------------------------------------

    private var driftYaw = 0f
    private var driftPitch = 0f

    /** Last emitted deviation, kept so its change can be rate-limited (see [slewDeviation]). */
    private var lastDevYaw = 0f
    private var lastDevPitch = 0f
    private var heldJitterYaw = 0f
    private var heldJitterPitch = 0f
    private var jitterHold = 0

    private val pinkYaw = PinkNoise()
    private val pinkPitch = PinkNoise()
    private val pinkCommon = PinkNoise()

    private val noiseTorque = ValueNoise()
    private val noiseDevDir = ValueNoise()
    private val noiseDevMag = ValueNoise()
    private val noiseDevStep = ValueNoise()

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val rng = ThreadLocalRandom.current()

        // A gap in processing means the aim was released — do not carry a stale chain into the
        // next engagement.
        val now = System.nanoTime()
        if (now - lastCallAt > STALE_NANOS) {
            resetState()
        }
        lastCallAt = now

        stepDrift(rng)
        stepPaceDrift(rng)
        advanceOrbit()

        // Reset path (or any consumer without an entity, e.g. block placers): no constellation to
        // build, so glide straight onto the requested rotation with no deviation and no noise —
        // RotationManager needs this to converge exactly, otherwise the silent rotation can never
        // be handed back to the player.
        val entity = rotationTarget.entity
        if (entity == null) {
            clearChain()
            return plainGlide(currentRotation, targetRotation)
        }

        val eyes = player.eyePosition
        val box = entity.boundingBox

        // Relative, not absolute: what moves the target across our crosshair is how fast it travels
        // *with respect to us*. Two players strafing in formation need no lead at all.
        val relative = entity.deltaMovement.subtract(player.deltaMovement)
        val leadVec = relative.scale(lead.toDouble())
        updateSlack(eyes, box, relative)

        ensureChain(eyes, box, leadVec, currentRotation, targetRotation)

        // Nothing on the box is hittable this tick — keep aiming at whatever the PointTracker
        // resolved so the aim never stalls, but still humanize it.
        if (chain.isEmpty()) {
            val moved = stepToward(currentRotation, targetRotation, rng)
            val fallback = humanize(moved, currentRotation, eyes, box, rng, settled = false)
            return applyLowDeltaFilter(currentRotation, fallback, eyes, box, rng)
        }

        advanceChain(currentRotation, eyes, box, leadVec)

        val guide = resolveGuide(eyes, box, leadVec) ?: targetRotation
        val moved = stepToward(currentRotation, guide, rng)
        val settled = chainDone && currentRotation.angleTo(guide) <= SETTLE_DEG

        ModuleDebug.debugParameter(this, "ChainSize", chain.size)
        ModuleDebug.debugParameter(this, "Waypoint", waypointIndex)
        ModuleDebug.debugParameter(this, "LegTick", "$legTick/$legTicks")
        ModuleDebug.debugParameter(this, "Settled", settled)
        ModuleDebug.debugParameter(this, "PaceDrift", paceDrift)

        val result = humanize(moved, currentRotation, eyes, box, rng, settled)
        return applyLowDeltaFilter(currentRotation, result, eyes, box, rng)
    }

    // --- Chain ---------------------------------------------------------------------------------

    /**
     * Rebuilds the chain when there is none, when the resolved aim target jumped further than
     * [regenerateThreshold] (target switch / big movement), or when the chain has been resting on
     * its anchor for its full [holdTicks] window — the latter is what keeps the crosshair sweeping
     * across the hitbox instead of parking on one spot for the whole fight.
     */
    private fun ensureChain(eyes: Vec3, box: AABB, leadVec: Vec3, current: Rotation, target: Rotation) {
        if (ticksSinceBuild != Int.MAX_VALUE) {
            ticksSinceBuild++
        }

        val planned = plannedTarget
        val empty = chain.isEmpty()
        val stale = empty ||
            planned == null ||
            planned.angleTo(target) > regenerateThreshold ||
            (chainDone && holdLeft <= 0)

        if (!stale) {
            return
        }

        // Each rebuild raycasts the whole constellation, so rate-limit it. A live target's aim
        // point can swing past [regenerateThreshold] on nearly every tick in close combat, and
        // rebuilding that often would both burn raycasts and hand the motion a new chain before
        // it ever got to walk the old one.
        if (!empty && ticksSinceBuild < MIN_REBUILD_TICKS) {
            return
        }

        buildChain(eyes, box, leadVec, current)
        plannedTarget = target
    }

    private fun buildChain(eyes: Vec3, box: AABB, leadVec: Vec3, current: Rotation) {
        val candidates = collectCandidates(eyes, box, leadVec, current)

        chain.clear()
        waypointIndex = 0
        chainDone = false
        holdLeft = holdTicks.random()
        legTick = 0
        ticksSinceBuild = 0

        if (candidates.isEmpty()) {
            // Fallback tracking runs on a one-tick leg, so [profileStep] asks for the whole
            // remaining delta and the jerk limiter alone shapes the motion. Leaving a stale
            // budget here would freeze the aim on the first step of an expired profile.
            legTicks = 1
            return
        }

        val rng = ThreadLocalRandom.current()

        // Only points that hold the angular slack may be aimed at. If nothing does (a tiny or very
        // distant target, or one moving so fast that no part of the box is safe) we degrade to the
        // full pool but rank by centrality instead of by edge bias — the least bad anchor is the
        // most central one, never the corner the edge bias would otherwise reach for.
        val safe = candidates.filter { it.safe }
        val usable = safe.ifEmpty { candidates }
        val degraded = safe.isEmpty()

        // Entry: the validated point the crosshair can reach with the smallest turn — this is
        // where the approach flick lands on the hitbox.
        val entry = usable.minBy { it.angle }

        // Anchor: random pick out of the best edge-biased scores, so the resting spot shifts every
        // rebuild instead of being the deterministic geometric optimum.
        val pool = usable.filter { it !== entry }.ifEmpty { usable }
        val ranked = if (degraded) pool.sortedBy { it.centerDist } else pool.sortedBy { it.score }
        val topK = max(MIN_TOP_K, ranked.size / TOP_K_DIVISOR).coerceAtMost(ranked.size)
        val anchor = ranked[rng.nextInt(topK)]

        // Sweep: intermediate points ordered by angular distance from the entry, so the crosshair
        // crawls across the box from the entry toward the anchor rather than zig-zagging.
        val sweepCount = chainPoints.random().coerceAtMost(MAX_CHAIN - 2)
        val sweep = pool.asSequence()
            .filter { it !== anchor }
            .shuffled()
            .take(sweepCount)
            .sortedBy { it.rotation.angleTo(entry.rotation) }

        chain += entry.prop
        sweep.forEach { chain += it.prop }
        chain += anchor.prop

        startLeg(current, entry.rotation)
        ModuleDebug.debugParameter(this, "Candidates", candidates.size)
    }

    /**
     * Samples the constellation and keeps only the points that survive a real raycast. Every
     * candidate is shifted by the target's [leadVec] BEFORE validation, so a point that the lead
     * would push off the box is simply dropped, and the surviving ones bias toward the leading
     * side of a strafing opponent.
     */
    private fun collectCandidates(eyes: Vec3, box: AABB, leadVec: Vec3, current: Rotation): List<Candidate> {
        val rng = ThreadLocalRandom.current()
        val margin = edgeMargin.toDouble().coerceIn(MIN_MARGIN, MAX_MARGIN)
        val far = 1.0 - margin

        val proportions = skeleton(margin, far)
        repeat(samples) {
            proportions += Vec3(
                rng.nextDouble(margin, far),
                rng.nextDouble(margin, far),
                rng.nextDouble(margin, far),
            )
        }

        val visible = ArrayList<Candidate>(proportions.size)
        val hidden = ArrayList<Candidate>(proportions.size)

        for (prop in proportions) {
            val spot = box.pointAtProportion(prop.x, prop.y, prop.z).add(leadVec)
            // Elongate the line so floating-point precision does not bump the hit off the face.
            val hit = box.firstHit(eyes, eyes.fma(RAY_ELONGATION, spot - eyes)) ?: continue

            val rotation = Rotation.lookingAt(point = hit, from = eyes)
            val angle = rotation.angleTo(current)
            val centerDist = (prop.distanceTo(BOX_CENTER) / MAX_CENTER_DIST).toFloat()
            val candidate = Candidate(
                prop = prop,
                rotation = rotation,
                angle = angle,
                score = angle - edgeBias * EDGE_BONUS_DEG * centerDist,
                centerDist = centerDist,
                safe = hasSlack(rotation, eyes, box),
            )

            if (VisibilityPredicate.Outline.isVisible(eyes, hit)) {
                visible += candidate
            } else {
                hidden += candidate
            }
        }

        return visible.ifEmpty { if (throughWalls) hidden else emptyList() }
    }

    /** Deterministic part of the constellation: center, the six face centers, the eight corners. */
    private fun skeleton(margin: Double, far: Double): MutableList<Vec3> {
        val c = 0.5
        return mutableListOf(
            Vec3(c, c, c),
            Vec3(margin, c, c), Vec3(far, c, c),
            Vec3(c, margin, c), Vec3(c, far, c),
            Vec3(c, c, margin), Vec3(c, c, far),
            Vec3(margin, margin, margin), Vec3(margin, margin, far),
            Vec3(margin, far, margin), Vec3(margin, far, far),
            Vec3(far, margin, margin), Vec3(far, margin, far),
            Vec3(far, far, margin), Vec3(far, far, far),
        )
    }

    /**
     * Advances to the next multipoint once the crosshair is within the leg's arrive threshold (or
     * the leg ran out of budget). Advancing *before* fully arriving is what rounds the corner —
     * the velocity carries over into the next leg instead of decaying to zero at every point.
     */
    private fun advanceChain(current: Rotation, eyes: Vec3, box: AABB, leadVec: Vec3) {
        if (chainDone && holdLeft > 0) {
            holdLeft--
        }

        // The lead can push a held point off the box (its ray then misses entirely). Drop the
        // chain so the next tick rebuilds instead of freezing on an unreachable waypoint.
        val guide = resolveGuide(eyes, box, leadVec) ?: run {
            clearChain()
            return
        }
        val reached = current.angleTo(guide) <= legArrive

        if (waypointIndex < chain.lastIndex) {
            if (reached || legTick >= legTicks) {
                waypointIndex++
                startLeg(current, resolveGuide(eyes, box, leadVec) ?: guide)
                return
            }
        } else if (reached) {
            chainDone = true
        }

        legTick++
    }

    /** The live rotation of the current multipoint, re-resolved so it tracks the moving hitbox. */
    private fun resolveGuide(eyes: Vec3, box: AABB, leadVec: Vec3): Rotation? {
        val prop = chain.getOrNull(waypointIndex) ?: return null
        val plain = resolveAt(prop, eyes, box, leadVec) ?: return null

        if (!orbit.enabled) {
            return plain
        }

        val orbited = resolveAt(orbitedProportion(prop), eyes, box, leadVec) ?: return plain
        // The orbit may only wander inside the safe area — it must never push the guide onto the
        // silhouette that [Safety] just spent a whole constellation avoiding.
        return if (hasSlack(orbited, eyes, box)) orbited else plain
    }

    private fun resolveAt(prop: Vec3, eyes: Vec3, box: AABB, leadVec: Vec3): Rotation? {
        val spot = box.pointAtProportion(prop.x, prop.y, prop.z).add(leadVec)
        val hit = box.firstHit(eyes, eyes.fma(RAY_ELONGATION, spot - eyes)) ?: return null
        return Rotation.lookingAt(point = hit, from = eyes)
    }

    /**
     * The multipoint displaced along its orbit. The horizontal component is a real circle in the
     * XZ plane (x and z a quarter turn apart) rather than the same offset applied to both axes,
     * which would lock the wander to a 45° diagonal instead of an orbit.
     */
    private fun orbitedProportion(prop: Vec3): Vec3 {
        val horizontal = orbit.horizontal.toDouble()
        val vertical = orbit.vertical.toDouble()
        val margin = edgeMargin.toDouble().coerceIn(MIN_MARGIN, MAX_MARGIN)
        val far = 1.0 - margin

        return Vec3(
            (prop.x + sin(orbitPhaseH) * horizontal).coerceIn(margin, far),
            (prop.y + sin(orbitPhaseV) * vertical).coerceIn(margin, far),
            (prop.z + cos(orbitPhaseH) * horizontal).coerceIn(margin, far),
        )
    }

    private fun advanceOrbit() {
        if (!orbit.enabled) {
            return
        }
        orbitPhaseH = (orbitPhaseH + orbit.horizontalRate) % TAU
        orbitPhaseV = (orbitPhaseV + orbit.verticalRate) % TAU
    }

    /**
     * Gives the new leg its own tick budget from Fitts's law on *its own* angular length. This is
     * where "speed is built around the multipoints" actually happens: the pace of every tick is a
     * share of a budget that only the point spacing decided.
     */
    private fun startLeg(current: Rotation, guide: Rotation) {
        val angle = current.angleTo(guide)
        val sweepLeg = waypointIndex > 0

        legTicks = fittsTicks(angle, if (sweepLeg) sweepScale else 1f)
        legArrive = if (waypointIndex >= chain.lastIndex) {
            // Land properly on the resting anchor instead of stopping short of it.
            ARRIVE_MIN_DEG
        } else {
            max(ARRIVE_MIN_DEG, angle * arrive)
        }
        legTick = 0
        rollLegIdentity()
    }

    /**
     * Per-leg re-roll of the axis gains and the velocity-profile skew, on top of the session
     * identity. This is what stops every leg from being drawn out of one fixed distribution.
     */
    private fun rollLegIdentity() {
        val rng = ThreadLocalRandom.current()

        if (identity.enabled) {
            val jitter = identity.axisJitter
            legYawGain = sessionYaw * (1f + (rng.nextFloat() - 0.5f) * 2f * jitter)
            legPitchGain = sessionPitch * identity.pitchRatio *
                (1f + (rng.nextFloat() - 0.5f) * 2f * jitter)
        } else {
            legYawGain = 1f
            legPitchGain = 1f
        }

        legSkewValue = if (legSkew > 0f) (rng.nextFloat() - 0.5f) * 2f * legSkew else 0f
    }

    /**
     * Slow warmup ramp times a very-low-frequency wander of the overall pace. Both are sub-tick
     * trends: they make a single fitted speed distribution stop matching the whole trace, which is
     * the point — a stationary distribution is what a classifier locks onto first.
     */
    private fun stepPaceDrift(rng: ThreadLocalRandom) {
        sessionTicks++

        if (!identity.enabled || identity.drift <= 0f) {
            paceDrift = 1f
            return
        }

        val warm = (WARMUP_FLOOR + (1f - WARMUP_FLOOR) * (sessionTicks.toFloat() / WARMUP_TICKS))
            .coerceAtMost(1f)
        paceDrift = warm * (1f + identity.drift * noiseDrift.next(rng, identity.driftRate))
    }

    /** `T = (base + scaling·log2(D/W + 1)) · scale`, floored by what [maxTurnSpeed] can cover. */
    private fun fittsTicks(angle: Float, scale: Float): Int {
        val index = log2(angle / targetWidth.coerceAtLeast(MIN_WIDTH) + 1f)
        val duration = (baseTime.random() + distanceScaling * index) * scale
        val physical = ceil(angle / maxTurnSpeed).toInt()
        return max(duration.roundToInt(), max(1, physical))
    }

    private fun clearChain() {
        chain.clear()
        waypointIndex = 0
        chainDone = false
        holdLeft = 0
        legTick = 0
        legTicks = 1
        legArrive = ARRIVE_MIN_DEG
        plannedTarget = null
        ticksSinceBuild = Int.MAX_VALUE
    }

    // --- Motion --------------------------------------------------------------------------------

    /**
     * One tick of motion toward [guide]. The desired step is the minimum-jerk share of the leg's
     * *live* remaining delta (so it keeps tracking a moving waypoint), the velocity may only move
     * toward it by [jerk], and the result is capped, torqued and clamped so it never passes the
     * waypoint.
     */
    private fun stepToward(current: Rotation, guide: Rotation, rng: ThreadLocalRandom): Rotation {
        val delta = current.rotationDeltaTo(guide)

        // Two independent draws. A shared pace makes both axes cover the same fraction of their
        // remaining delta every tick, which leaves the base trajectory a straight diagonal.
        var desiredYaw = profileStep(delta.deltaYaw, legTick, legTicks) * pace(rng) * legYawGain
        var desiredPitch = profileStep(delta.deltaPitch, legTick, legTicks) * pace(rng) * legPitchGain

        if (shaping.enabled) {
            desiredYaw = shape(desiredYaw, delta.deltaYaw, shaping.yawAccel, shaping.yawDecel)
            desiredPitch = shape(desiredPitch, delta.deltaPitch, shaping.pitchAccel, shaping.pitchDecel)
        }

        val maxChange = jerk
        velYaw += (desiredYaw - velYaw).coerceIn(-maxChange, maxChange)
        velPitch += (desiredPitch - velPitch).coerceIn(-maxChange, maxChange)

        applyTorque(rng, current.angleTo(guide))

        val speed = hypot(velYaw, velPitch)
        if (speed > maxTurnSpeed) {
            val scale = maxTurnSpeed / speed
            velYaw *= scale
            velPitch *= scale
        }

        // Never step past the waypoint. Writing the clamped value back into the velocity keeps the
        // state honest — the velocity is always exactly what was emitted last tick.
        velYaw = clampStep(velYaw, delta.deltaYaw)
        velPitch = clampStep(velPitch, delta.deltaPitch)

        ModuleDebug.debugParameter(this, "Speed", hypot(velYaw, velPitch))

        return Rotation(current.yaw + velYaw, (current.pitch + velPitch).coerceIn(-90f, 90f))
    }

    /**
     * Exponential approach used on the reset/no-entity path. Still jerk-limited and capped so the
     * hand-off stays smooth, but free of deviation and noise so it converges exactly — which is
     * what [net.ccbluex.liquidbounce.utils.aiming.RotationManager] needs to release the override.
     */
    private fun plainGlide(current: Rotation, target: Rotation): Rotation {
        val delta = current.rotationDeltaTo(target)
        val desiredYaw = delta.deltaYaw * RESET_GAIN
        val desiredPitch = delta.deltaPitch * RESET_GAIN

        val maxChange = jerk
        velYaw += (desiredYaw - velYaw).coerceIn(-maxChange, maxChange)
        velPitch += (desiredPitch - velPitch).coerceIn(-maxChange, maxChange)

        val speed = hypot(velYaw, velPitch)
        if (speed > maxTurnSpeed) {
            val scale = maxTurnSpeed / speed
            velYaw *= scale
            velPitch *= scale
        }

        velYaw = clampStep(velYaw, delta.deltaYaw)
        velPitch = clampStep(velPitch, delta.deltaPitch)

        return Rotation(current.yaw + velYaw, (current.pitch + velPitch).coerceIn(-90f, 90f))
    }

    /**
     * The share of [remaining] to cover this tick under the minimum-jerk profile
     * `s(t) = 10t³ − 15t⁴ + 6t⁵` — the velocity bell of a human reach. Re-aimed at the live
     * remaining delta every tick, so a moving waypoint is tracked without replanning. Past the
     * budget it asks for the whole remainder; the jerk limiter still smooths the landing.
     */
    private fun profileStep(remaining: Float, tick: Int, total: Int): Float {
        if (total <= 0 || tick >= total) {
            return remaining
        }

        val from = minJerk(skewT(tick.toFloat() / total))
        val to = minJerk(skewT((tick + 1).toFloat() / total))
        val outstanding = 1f - from
        return if (outstanding < PROFILE_EPS) remaining else remaining * (to - from) / outstanding
    }

    private fun minJerk(t: Float): Float = t * t * t * (10f - 15f * t + 6f * t * t)

    /**
     * Endpoint-preserving warp of the profile parameter. A positive [legSkewValue] raises t (ahead
     * of schedule, so the speed peak lands early with a long homing tail), a negative one lowers
     * it. 0→0 and 1→1 either way, so the leg still ends exactly on its waypoint.
     */
    private fun skewT(t: Float): Float =
        if (legSkewValue == 0f) t else t.pow(1f / 2f.pow(legSkewValue * SKEW_STRENGTH))

    /** One pace draw: gaussian tick noise times the session identity and its slow drift. */
    private fun pace(rng: ThreadLocalRandom): Float {
        val base = 1f + rng.nextGaussian().toFloat() * speedNoise.random()
        val gain = if (identity.enabled) sessionPace * paceDrift else 1f
        return (base * gain).coerceAtLeast(MIN_PACE)
    }

    /**
     * Delta-proportional factor with separate knees above and below [decel], floored by
     * [Shaping.minFactor]. Above the decel knee it is effectively 1 (full pace); below it the
     * factor shrinks with the remaining angle, so an axis eases into its waypoint on a different
     * curve than the one it left the previous waypoint on. The knee switch is a step, which the
     * jerk limiter downstream absorbs.
     */
    private fun shape(step: Float, remaining: Float, accel: Float, decel: Float): Float {
        val magnitude = abs(remaining)
        val knee = if (magnitude > decel) decel else accel
        return step * (magnitude / (knee + 1f)).coerceIn(shaping.minFactor, 1f)
    }

    private fun clampStep(step: Float, remaining: Float): Float =
        if (remaining == 0f) 0f else step.coerceIn(-abs(remaining), abs(remaining))

    /** Rotates the velocity vector by a slow value-noise angle, faded out near the waypoint. */
    private fun applyTorque(rng: ThreadLocalRandom, angleToGuide: Float) {
        if (!torque.enabled || torque.amplitude <= 0f) {
            return
        }

        val fade = if (torque.fadeAngle > 0f) (angleToGuide / torque.fadeAngle).coerceIn(0f, 1f) else 1f
        val theta = torque.amplitude * noiseTorque.next(rng, torque.rate) * fade
        if (theta == 0f) {
            return
        }

        val cs = cos(theta)
        val sn = sin(theta)
        val y = velYaw
        val p = velPitch
        velYaw = y * cs - p * sn
        velPitch = y * sn + p * cs
    }

    // --- Deviation & noise ---------------------------------------------------------------------

    private fun humanize(
        moved: Rotation,
        current: Rotation,
        eyes: Vec3,
        box: AABB,
        rng: ThreadLocalRandom,
        settled: Boolean
    ): Rotation {
        var offsetYaw = 0f
        var offsetPitch = 0f

        if (deviation.enabled) {
            val boxCenter = Rotation.lookingAt(point = box.center, from = eyes)
            val (yawRadius, pitchRadius) = boxAngularRadii(eyes, box)
            val (rawYaw, rawPitch) = deviationOffset(moved, boxCenter, yawRadius, pitchRadius, rng)

            // Spend the deviation in the cooldown window and walk it home before the strike tick.
            val scale = cooldownScale()
            val (devYaw, devPitch) = slewDeviation(rawYaw * scale, rawPitch * scale)

            offsetYaw += devYaw
            offsetPitch += devPitch

            ModuleDebug.debugParameter(this, "CooldownScale", scale)
            ModuleDebug.debugParameter(this, "DeviationDeg", hypot(devYaw, devPitch))
        } else {
            lastDevYaw = 0f
            lastDevPitch = 0f
        }

        val (noiseYaw, noisePitch) = noiseOffset(rng, settled)
        offsetYaw += noiseYaw
        offsetPitch += noisePitch

        ModuleDebug.debugParameter(this, "OffsetYaw", offsetYaw)
        ModuleDebug.debugParameter(this, "OffsetPitch", offsetPitch)

        if (deviation.enabled && deviation.keepHittable) {
            return withHittableOffset(moved, offsetYaw, offsetPitch, eyes, box)
        }

        return applyOffset(moved, offsetYaw, offsetPitch)
    }

    /**
     * The deviation off the hitbox, in two parts, both expressed in **angular radii of the box**
     * (see [Deviation.outward]) and only converted to degrees at the very end:
     *  - a **radial** offset pointing away from the box center, its direction swung by a slow
     *    value-noise angle and its magnitude wandering inside [Deviation.outward];
     *  - a **per-step** nudge perpendicular to this tick's movement, so every individual mouse
     *    movement is bent rather than only the resting position.
     */
    private fun deviationOffset(
        moved: Rotation,
        boxCenter: Rotation,
        yawRadius: Float,
        pitchRadius: Float,
        rng: ThreadLocalRandom
    ): Pair<Float, Float> {
        val radial = boxCenter.rotationDeltaTo(moved)
        val length = radial.length()

        // Away from the box center; when we sit exactly on it, pick a noise-driven direction.
        val dirYaw: Float
        val dirPitch: Float
        if (length < DIR_EPS) {
            val angle = noiseDevDir.next(rng, deviation.wander) * PI.toFloat()
            dirYaw = cos(angle)
            dirPitch = sin(angle)
        } else {
            dirYaw = radial.deltaYaw / length
            dirPitch = radial.deltaPitch / length
        }

        // Swing the radial direction so the offset is not perfectly outward every tick.
        val swing = noiseDevDir.next(rng, deviation.wander) * DEV_DIR_SPREAD
        val cs = cos(swing)
        val sn = sin(swing)
        val outYaw = dirYaw * cs - dirPitch * sn
        val outPitch = dirYaw * sn + dirPitch * cs

        val wander = (noiseDevMag.next(rng, deviation.wander) + 1f) * 0.5f
        val magnitude = deviation.outward.random() * (DEV_MAG_FLOOR + (1f - DEV_MAG_FLOOR) * wander)

        // Perpendicular to the motion while the chain is moving. Once it has settled the speed is
        // ~0 and there is no motion to be perpendicular to, so fall back to the tangent of the
        // radial direction — otherwise the per-step nudge silently switches off exactly when the
        // crosshair is resting on the target, which is when it matters most.
        val speed = hypot(velYaw, velPitch)
        val perpYaw: Float
        val perpPitch: Float
        if (speed > DIR_EPS) {
            perpYaw = -velPitch / speed
            perpPitch = velYaw / speed
        } else {
            perpYaw = -outPitch
            perpPitch = outYaw
        }
        val nudge = deviation.perStep * noiseDevStep.next(rng, PER_STEP_RATE)

        var offsetYaw = (outYaw * magnitude + perpYaw * nudge) * yawRadius
        var offsetPitch = (outPitch * magnitude + perpPitch * nudge) * pitchRadius

        val total = hypot(offsetYaw, offsetPitch)
        if (deviation.maxAngle > 0f && total > deviation.maxAngle) {
            val scale = deviation.maxAngle / total
            offsetYaw *= scale
            offsetPitch *= scale
        }

        return offsetYaw to offsetPitch
    }

    /**
     * How much of the deviation the attack cooldown currently affords, in `[0, 1]`.
     *
     * Full while the cooldown is fresh (no click can land there whatever the crosshair does), then
     * smoothstepped down to zero as it fills, offset by [Cooldown.returnTicks] so we are already
     * home a few ticks before the weapon is actually ready. A weapon that is ready — or an item
     * with no meaningful attack delay — affords nothing: a hit could land on any tick, so the aim
     * stays honest.
     */
    private fun cooldownScale(): Float {
        val cooldown = deviation.cooldown
        if (!cooldown.enabled) {
            return 1f
        }

        val delay = player.currentItemAttackStrengthDelay
        if (delay <= 0f) {
            return 0f
        }

        val progress = (player.attackStrengthTicker + cooldown.returnTicks) / delay
        val hold = cooldown.holdUntil
        return when {
            progress <= hold -> 1f
            progress >= 1f -> 0f
            else -> {
                val t = (progress - hold) / (1f - hold).coerceAtLeast(PROFILE_EPS)
                1f - t * t * (3f - 2f * t)
            }
        }
    }

    /**
     * Rate-limits the change of the deviation itself, so the swing off the hitbox and the return
     * are movements rather than teleports (the offset is added on top of the jerk-limited step, so
     * without this it would be the one part of the motion that can jump).
     *
     * With [Cooldown] on, [Deviation.slew] is only a floor: the allowed rate is raised to whatever
     * clears the pending offset within the ticks left before the weapon is ready. A lazy slew would
     * otherwise still leave the crosshair off the box on the strike tick — exactly the miss this
     * whole mechanism exists to prevent.
     */
    private fun slewDeviation(targetYaw: Float, targetPitch: Float): Pair<Float, Float> {
        val slew = if (deviation.cooldown.enabled) {
            max(deviation.slew, hypot(lastDevYaw, lastDevPitch) / ticksUntilReady())
        } else {
            deviation.slew
        }

        lastDevYaw += (targetYaw - lastDevYaw).coerceIn(-slew, slew)
        lastDevPitch += (targetPitch - lastDevPitch).coerceIn(-slew, slew)
        return lastDevYaw to lastDevPitch
    }

    /** Ticks left until the deviation has to be home, i.e. [Cooldown.returnTicks] before ready. */
    private fun ticksUntilReady(): Float {
        val delay = player.currentItemAttackStrengthDelay
        if (delay <= 0f) {
            return 1f
        }
        return (delay - player.attackStrengthTicker - deviation.cooldown.returnTicks)
            .coerceAtLeast(1f)
    }

    /**
     * Angular half-size of the target hitbox as seen from [eyes], separately for yaw and pitch.
     * This is the unit the deviation is measured in, so `1.0 ×box` lands roughly on the silhouette
     * edge at any distance instead of being a fixed number of degrees that means "the whole box"
     * up close and "nothing at all" from range.
     */
    private fun boxAngularRadii(eyes: Vec3, box: AABB): Pair<Float, Float> {
        val distance = eyes.distanceTo(box.center).coerceAtLeast(MIN_BOX_DISTANCE)
        val horizontal = max(box.xsize, box.zsize) * 0.5
        val vertical = box.ysize * 0.5
        return atan2(horizontal, distance).toDegrees().toFloat() to
            atan2(vertical, distance).toDegrees().toFloat()
    }

    private fun noiseOffset(rng: ThreadLocalRandom, settled: Boolean): Pair<Float, Float> {
        var yaw = 0f
        var pitch = 0f

        if (tremor.enabled) {
            // Harris-Wolpert: noise variance tracks the control signal, so the tremor shrinks
            // exactly when the crosshair is settling and precision matters.
            val scale = ((1f - tremor.signalNoise) +
                tremor.signalNoise * (hypot(velYaw, velPitch) / SIGNAL_REF_SPEED)).coerceIn(0f, 2f)
            val common = pinkCommon.next()
            yaw += pinkMix(pinkYaw, common) * tremor.yaw.random() * scale
            pitch += pinkMix(pinkPitch, common) * tremor.pitch.random() * scale
        }

        if (jitter.enabled) {
            advanceJitter(rng)
            yaw += heldJitterYaw
            pitch += heldJitterPitch
        }

        yaw += driftYaw
        pitch += driftPitch

        val scale = if (settled) idleDrift else 1f
        return (yaw * scale) to (pitch * scale)
    }

    private fun advanceJitter(rng: ThreadLocalRandom) {
        if (jitterHold > 0) {
            jitterHold--
            return
        }

        heldJitterYaw = rng.nextGaussian().toFloat() * jitter.yaw.random()
        heldJitterPitch = rng.nextGaussian().toFloat() * jitter.pitch.random()
        jitterHold = (jitter.interval.random() - 1).coerceAtLeast(0)
    }

    /** Ornstein-Uhlenbeck walk — a slow, mean-reverting offset with correlated structure. */
    private fun stepDrift(rng: ThreadLocalRandom) {
        if (!drift.enabled) {
            driftYaw = 0f
            driftPitch = 0f
            return
        }

        driftYaw = ((1f - drift.reversion) * driftYaw + rng.nextGaussian().toFloat() * drift.step)
            .coerceIn(-drift.maxYaw, drift.maxYaw)
        driftPitch = ((1f - drift.reversion) * driftPitch + rng.nextGaussian().toFloat() * drift.step)
            .coerceIn(-drift.maxPitch, drift.maxPitch)
    }

    private fun pinkMix(axis: PinkNoise, common: Float): Float {
        val c = tremor.coupling
        return axis.next() * (1f - c) + common * c
    }

    private fun applyOffset(rotation: Rotation, yaw: Float, pitch: Float): Rotation =
        Rotation(rotation.yaw + yaw, (rotation.pitch + pitch).coerceIn(-90f, 90f))

    /**
     * Halves the offset until the deviated rotation still holds the safety slack, so the deviation
     * costs nothing hitrate-wise. Note this requires slack rather than a bare hit: pulling back
     * only until the ray *just* clips the box would park the crosshair on the silhouette, which is
     * the exact position a moving target slips out of. Gives up on the offset entirely rather than
     * emitting a rotation that misses.
     */
    private fun withHittableOffset(
        moved: Rotation,
        yaw: Float,
        pitch: Float,
        eyes: Vec3,
        box: AABB
    ): Rotation {
        var scale = 1f
        repeat(PULLBACK_STEPS) {
            val candidate = applyOffset(moved, yaw * scale, pitch * scale)
            if (hasSlack(candidate, eyes, box) && hitsBox(candidate, eyes, box)) {
                return candidate
            }
            scale *= 0.5f
        }
        return moved
    }

    private fun hitsBox(rotation: Rotation, eyes: Vec3, box: AABB): Boolean =
        box.firstHit(eyes, eyes.fma(HIT_PROBE_DISTANCE, rotation.directionVector)) != null

    /**
     * Boosts a sub-threshold emitted delta up to a plausible magnitude, per axis. The replacement
     * keeps the direction the axis was already travelling (a random sign only when it was standing
     * still), and is validated against the safety slack: mirrored on failure, and dropped entirely
     * if that fails too. Hiding a small delta never wins over landing the hit.
     */
    private fun applyLowDeltaFilter(
        from: Rotation,
        to: Rotation,
        eyes: Vec3,
        box: AABB,
        rng: ThreadLocalRandom
    ): Rotation {
        if (!lowDeltaFilter.enabled || lowDeltaFilter.threshold <= 0f) {
            return to
        }

        val delta = from.rotationDeltaTo(to)
        val yawLow = abs(delta.deltaYaw) < lowDeltaFilter.threshold
        val pitchLow = abs(delta.deltaPitch) < lowDeltaFilter.threshold
        if (!yawLow && !pitchLow) {
            return to
        }

        val yaw = if (yawLow) {
            lowDeltaFilter.replace.random() * replacementSign(delta.deltaYaw, rng)
        } else {
            delta.deltaYaw
        }
        val pitch = if (pitchLow) {
            lowDeltaFilter.replace.random() * replacementSign(delta.deltaPitch, rng)
        } else {
            delta.deltaPitch
        }

        boosted(from, yaw, pitch, eyes, box)?.let { return it }
        // Mirror only the axes that were actually replaced; a real delta keeps its direction.
        boosted(
            from,
            if (yawLow) -yaw else yaw,
            if (pitchLow) -pitch else pitch,
            eyes,
            box,
        )?.let { return it }

        return to
    }

    private fun boosted(from: Rotation, yaw: Float, pitch: Float, eyes: Vec3, box: AABB): Rotation? {
        val rotation = Rotation(from.yaw + yaw, (from.pitch + pitch).coerceIn(-90f, 90f))
        return if (hasSlack(rotation, eyes, box)) rotation else null
    }

    private fun replacementSign(delta: Float, rng: ThreadLocalRandom): Float = when {
        delta > DIR_EPS -> 1f
        delta < -DIR_EPS -> -1f
        else -> if (rng.nextBoolean()) 1f else -1f
    }

    /**
     * Recomputes the per-axis angular slack an anchor must hold this tick: whatever the target
     * covers relative to us over [Safety.ticks], as an angle at the current distance, floored by
     * [Safety.minAngle] — then capped at [MAX_SLACK_FRACTION] of that axis' box radius.
     *
     * The cap is what makes this usable, and it has to be per axis. A player box is roughly three
     * times taller than it is wide (~5.7° vs ~16.7° of angular radius at 3 blocks), so a single
     * shared requirement derived from motion — easily 10°+ against someone strafing — is satisfiable
     * vertically and impossible horizontally, and every candidate would be rejected. Asking instead
     * for "at most half the room this axis actually has" degrades into a plain stay-in-the-middle
     * rule when the target is too fast to fully compensate for, which is the correct fallback.
     */
    private fun updateSlack(eyes: Vec3, box: AABB, relative: Vec3) {
        if (!safety.enabled) {
            slackYaw = 0f
            slackPitch = 0f
            return
        }

        val distance = eyes.distanceTo(box.center).coerceAtLeast(MIN_BOX_DISTANCE)
        val travel = relative.length() * safety.ticks
        val motion = atan2(travel, distance).toDegrees().toFloat()
        val wanted = max(safety.minAngle, motion)

        val (yawRadius, pitchRadius) = boxAngularRadii(eyes, box)
        slackYaw = wanted.coerceAtMost(yawRadius * MAX_SLACK_FRACTION)
        slackPitch = wanted.coerceAtMost(pitchRadius * MAX_SLACK_FRACTION)

        ModuleDebug.debugParameter(this, "SlackWanted", wanted)
        ModuleDebug.debugParameter(this, "SlackYaw", slackYaw)
        ModuleDebug.debugParameter(this, "SlackPitch", slackPitch)
    }

    /**
     * True when [rotation] can be nudged by the current slack in either direction on both axes and
     * still intersect the box — i.e. it is not sitting on the silhouette.
     *
     * Four probes are enough: a point near one edge fails the probe pushing toward it, and a corner
     * point fails both a yaw and a pitch probe, so corners are rejected without testing diagonals.
     */
    private fun hasSlack(rotation: Rotation, eyes: Vec3, box: AABB): Boolean {
        if (slackYaw <= 0f && slackPitch <= 0f) {
            return true
        }

        return probe(rotation.yaw + slackYaw, rotation.pitch, eyes, box) &&
            probe(rotation.yaw - slackYaw, rotation.pitch, eyes, box) &&
            probe(rotation.yaw, rotation.pitch + slackPitch, eyes, box) &&
            probe(rotation.yaw, rotation.pitch - slackPitch, eyes, box)
    }

    private fun probe(yaw: Float, pitch: Float, eyes: Vec3, box: AABB): Boolean =
        hitsBox(Rotation(yaw, pitch.coerceIn(-90f, 90f)), eyes, box)

    // --- Lifecycle -----------------------------------------------------------------------------

    private fun resetState() {
        clearChain()
        velYaw = 0f
        velPitch = 0f
        jitterHold = 0
        heldJitterYaw = 0f
        heldJitterPitch = 0f
        lastDevYaw = 0f
        lastDevPitch = 0f
        legYawGain = 1f
        legPitchGain = 1f
        legSkewValue = 0f
        // The orbit phases, the pace drift and the session identity are deliberately NOT reset:
        // they are session-scale trends, and re-rolling them per engagement would put the
        // stationary distribution right back.
    }

    /**
     * Worst-case journey estimate for KillAura's ON_TICK gate: the approach leg at the slowest
     * base time plus the full sweep budget, so the aim is never late.
     */
    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        val distance = currentRotation.angleTo(targetRotation)
        val index = log2(distance / targetWidth.coerceAtLeast(MIN_WIDTH) + 1f)
        val approach = baseTime.endInclusive + distanceScaling * index
        val sweep = chainPoints.last * baseTime.endInclusive * sweepScale
        val physical = ceil(distance / maxTurnSpeed).toInt()

        return max(ceil((approach + sweep) * TICKS_MARGIN).toInt(), physical).coerceIn(1, MAX_TICKS)
    }

    private class Candidate(
        val prop: Vec3,
        val rotation: Rotation,
        val angle: Float,
        val score: Float,
        /** Distance from the box center, normalized to `[0, 1]`. */
        val centerDist: Float,
        /** Whether this point holds the required angular slack to the silhouette. */
        val safe: Boolean,
    )

    /**
     * Voss-McCartney pink noise: sums rows refreshed at geometrically halving rates, giving a 1/f
     * spectrum — the signature of physiological tremor, where a plain RNG is flat-white and reads
     * as machine-generated to a frequency-domain classifier.
     */
    private class PinkNoise(private val octaves: Int = PINK_OCTAVES) {
        private val rows = FloatArray(octaves)
        private var runningSum = 0f
        private var counter = 0
        private val norm = sqrt(octaves / 3f)

        init {
            val rng = ThreadLocalRandom.current()
            for (i in rows.indices) {
                rows[i] = rng.nextFloat() * 2f - 1f
                runningSum += rows[i]
            }
        }

        fun next(): Float {
            counter++
            val row = Integer.numberOfTrailingZeros(counter).coerceAtMost(rows.size - 1)
            val sample = ThreadLocalRandom.current().nextFloat() * 2f - 1f
            runningSum += sample - rows[row]
            rows[row] = sample
            return runningSum / norm
        }
    }

    /**
     * 1-D interpolated value noise: smootherstep between random lattice values, drawing a fresh one
     * whenever the phase crosses an integer. Broadband, so unlike a sine it has no single spectral
     * spike to fingerprint. Output is roughly in [-1, 1].
     */
    private class ValueNoise {
        private var current = 0.0
        private var next = 0.0
        private var fraction = 0.0
        private var seeded = false

        fun next(rng: ThreadLocalRandom, step: Float): Float {
            if (!seeded) {
                current = rng.nextDouble() * 2.0 - 1.0
                next = rng.nextDouble() * 2.0 - 1.0
                seeded = true
            }

            fraction += step.toDouble()
            while (fraction >= 1.0) {
                fraction -= 1.0
                current = next
                next = rng.nextDouble() * 2.0 - 1.0
            }

            val t = fraction
            val s = t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
            return (current + (next - current) * s).toFloat()
        }
    }

    private companion object {
        val BOX_CENTER: Vec3 = Vec3(0.5, 0.5, 0.5)

        /** Largest possible distance of a box-relative proportion from the box center. */
        val MAX_CENTER_DIST: Double = sqrt(3.0) / 2.0

        /** Degrees of scoring bonus a fully off-center point gets at EdgeBias = 1. */
        const val EDGE_BONUS_DEG = 30f

        const val MIN_MARGIN = 0.02
        const val MAX_MARGIN = 0.45
        const val RAY_ELONGATION = 2.0
        const val MIN_TOP_K = 3
        const val TOP_K_DIVISOR = 6
        const val MAX_CHAIN = 10

        /** Minimum ticks between two constellation rebuilds (each one raycasts every candidate). */
        const val MIN_REBUILD_TICKS = 2

        const val ARRIVE_MIN_DEG = 0.6f
        const val SETTLE_DEG = 1.0f
        const val MIN_WIDTH = 0.5f
        const val MIN_PACE = 0.15f
        const val PROFILE_EPS = 1e-4f
        const val MAX_TICKS = 80

        /** Strength of the per-leg velocity-profile skew warp. */
        const val SKEW_STRENGTH = 1.5f

        /** Warmup ramp of the pace drift: starts here and reaches 1 over [WARMUP_TICKS]. */
        const val WARMUP_FLOOR = 0.85f
        const val WARMUP_TICKS = 600f

        const val TAU = 2.0 * PI

        /**
         * Slack [calculateTicks] adds for the per-axis gains and the shaping floor, both of which
         * can stretch the settle past the raw Fitts duration.
         */
        const val TICKS_MARGIN = 1.25f

        /** Gain of the exponential approach used on the reset path. */
        const val RESET_GAIN = 0.45f

        const val DIR_EPS = 1e-3f

        /** Half-width (radians) of the swing applied to the radial deviation direction. */
        const val DEV_DIR_SPREAD = 1.0f
        const val DEV_MAG_FLOOR = 0.35f
        const val PER_STEP_RATE = 0.35f

        /** Floor on the eye-to-box distance, so the angular radii stay finite at point-blank. */
        const val MIN_BOX_DISTANCE = 0.5

        /** Never demand more slack than this share of an axis' box radius (see [updateSlack]). */
        const val MAX_SLACK_FRACTION = 0.5f

        const val SIGNAL_REF_SPEED = 20f
        const val PINK_OCTAVES = 5

        /** Ray length used to test whether a deviated rotation still intersects the hitbox. */
        const val HIT_PROBE_DISTANCE = 8.0

        const val PULLBACK_STEPS = 6

        /** Processing gap after which the chain and motion state are considered stale. */
        const val STALE_NANOS = 250_000_000L
    }

}
