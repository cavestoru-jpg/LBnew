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

package net.ccbluex.liquidbounce.features.module.modules.combat.spearelytratarget

import net.ccbluex.liquidbounce.additions.shooter
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.input.InputTracker.isPressedOnAny
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * Rams a target with a braced spear while gliding.
 *
 * A spear does not kill by being swung — it kills by being *held* (right-click) while you fly
 * through the target fast enough. See [SpearKinetics] for the exact vanilla rule; the short version
 * is that damage is applied server-side every tick of the charge, needs a windup, needs speed, and
 * needs the target inside a **band** of 2 to 4.5 blocks along the look direction. Closer than the
 * band's inner edge and nothing lands at all, which is why a naive "fly at their face" never works.
 *
 * That shape forces a three-phase cycle, the same one vanilla's own `SpearUseGoal` uses for mobs:
 *
 * ```
 * CLOSE ── band is delayTicks away ──► STRIKE ── passed through / window spent ──► RECOVER
 *   ▲                                                                                │
 *   └────────────────── contact cooldown spent, gap reopened ────────────────────────┘
 * ```
 *
 * The module is self-contained: its own target tracker, its own aim, its own attack timing. It
 * needs no KillAura and does not care whether one is running — KillAura swings, and swinging is not
 * how this weapon works.
 */
@Suppress("TooManyFunctions")
object ModuleSpearElytraTarget : ClientModule("SpearElytraTarget", ModuleCategories.COMBAT) {

    private val targetTracker = tree(SpearElytraTargetTracker)

    /**
     * Restricts targeting to opponents who are themselves gliding.
     *
     * Off by default, and the name is about *our* delivery method, not theirs: the ram works just
     * as well on someone standing on the ground, which is exactly what the dive-and-climb half of
     * [Recovery] is for. Defaulting this on made the module silently pick nobody against a target
     * on foot — and made that whole recovery branch unreachable.
     */
    private val glidingOnly by boolean("GlidingTargetsOnly", false)
    private val playersOnly by boolean("PlayersOnly", true)
    private val maxTargetRange by float("MaxTargetRange", 96f, 16f..256f, "blocks")

    /**
     * The standard rotation engine rather than a raw instant snap, so the aim carries the same
     * smoothing and humanisation as every other combat module. This is the part bystanders actually
     * see: the server-visible rotation is identical under every non-`OFF` correction, so a
     * teleporting crosshair reads as a bot no matter which camera mode is picked.
     *
     * Defaults to [MovementCorrection.CHANGE_LOOK] — moving the real camera means there is no
     * silent-rotation signature to spot at all, and the wing is steered by the same angle that is
     * on the wire.
     *
     * Trade-off worth knowing: this aim is also the flight control, so a slow AngleSmooth turns
     * every correction into a wide arc and passes start to miss. If a run keeps ending with
     * [lastPassBandTicks] at zero, raise the smoother's turn speed before touching anything else.
     */
    private val rotations = tree(
        RotationsValueGroup(this, MovementCorrection.CHANGE_LOOK, combatSpecific = true)
    )

    /**
     * Extra ticks of charge started before the target is predicted to enter the strike band, on top
     * of the spear's own windup. Covers jitter in the closing-speed estimate — starting early only
     * spends charge window, starting late misses the pass entirely.
     *
     * Sampled fresh per pass: bracing on the same exact tick of every approach is a pattern nobody
     * produces by hand.
     */
    private val chargeLead by intRange("ChargeLead", 2..5, 0..20, "ticks")

    private var chargeLeadTicks = 3

    /**
     * Refuse to charge when we are too slow for the hit to register anyway. Off means charge on
     * geometry alone, which looks right and deals nothing.
     */
    private val requireStrikeSpeed by boolean("RequireStrikeSpeed", true)

    private val autoSwap by boolean("AutoSwap", true)

    init {
        tree(Recovery)
        tree(Boost)
        tree(AutoLaunch)
    }

    private val targetRenderer = tree(TargetRenderer(this) { target })

    private enum class Phase { CLOSE, STRIKE, RECOVER }

    private var phase = Phase.CLOSE
    private var strikeTicks = 0
    private var recoverTicks = 0
    private var breakAwayPoint: Vec3? = null

    /**
     * Ticks of the current pass spent with the target actually inside the reach band. Zero at the
     * end of a pass means the run was geometrically fine and still could not have dealt damage —
     * the charge was late, or we went straight to point-blank. Surfaced through [lastPassBandTicks]
     * because it is the one number that tells a miss from a bad tune.
     */
    private var ticksInBand = 0

    /**
     * Band ticks of the pass that just finished. 0 = the tip never covered the target.
     */
    var lastPassBandTicks = 0
        private set

    /** Hotbar slot held before we swapped to a spear, or -1 when we did not swap. */
    private var restoreSlot = -1

    /** True while we are the reason the use key is held. */
    private var forcingUse = false

    /** Set each tick by the aim pass, consumed by the input pass later in the same tick. */
    private var wantsCharge = false

    internal val target: LivingEntity?
        get() = targetTracker.target

    val isControlling: Boolean
        get() = running && player.isFallFlying && targetTracker.target != null

    @Suppress("unused")
    private val rotationUpdateHandler = handler<RotationUpdateEvent> {
        Boost.tickCooldown()
        updateTarget()

        if (!player.isFallFlying) {
            AutoLaunch.tick()
            reset()
            return@handler
        }

        AutoLaunch.reset()

        val target = targetTracker.target
        val slot = if (autoSwap) SpearKinetics.findSpearSlot() else heldSpearSlot()
        val profile = slot?.let(SpearKinetics::profileFor)

        if (target == null || profile == null) {
            reset()
            return@handler
        }

        advancePhase(target, profile)
        aim(target)

        wantsCharge = phase == Phase.STRIKE
        applySpearSlot(profile)

        if (Boost.running) {
            Boost.tryLaunch(target, profile, phase)
        }
    }

    /**
     * The use key is driven here rather than in the aim pass because [GameTickEvent] is dispatched
     * at tick HEAD, before vanilla's `handleKeybinds` reads the key — so a charge decided this tick
     * is already held when vanilla starts the use, with no tick of lag.
     */
    @Suppress("unused")
    private val inputHandler = handler<GameTickEvent> {
        holdUse(wantsCharge)
    }

    // ---------------------------------------------------------------- phases

    private fun advancePhase(target: LivingEntity, profile: SpearKinetics.Profile) {
        when (phase) {
            Phase.CLOSE -> advanceClose(target, profile)
            Phase.STRIKE -> advanceStrike(target, profile)
            Phase.RECOVER -> advanceRecover(target, profile)
        }
    }

    private fun advanceClose(target: LivingEntity, profile: SpearKinetics.Profile) {
        // Already too close to reach past the shaft's near edge, so no charge started from here can
        // land. Without this the run keeps aiming at a target it can no longer hit and circles it
        // at point-blank until something else breaks the loop — several seconds of orbiting in
        // plain view, which is exactly what a wing never does by accident.
        if (SpearKinetics.isInsideDeadZone(target, profile)) {
            beginRecover(target)
            return
        }

        val ticksOut = SpearKinetics.ticksUntilStrikeBand(target, profile) ?: return
        val inWindow = ticksOut <= profile.delayTicks + chargeLeadTicks
        val fastEnough = !requireStrikeSpeed || SpearKinetics.hasStrikeSpeed(target, profile)

        if (inWindow && fastEnough) {
            phase = Phase.STRIKE
            strikeTicks = 0
        }
    }

    private fun advanceStrike(target: LivingEntity, profile: SpearKinetics.Profile) {
        strikeTicks++

        if (SpearKinetics.isInStrikeBand(target, profile)) {
            ticksInBand++
        }

        // Past the near edge the shaft starts behind the target: nothing this pass can connect any
        // more, whether or not it already did.
        val passedThrough = SpearKinetics.isInsideDeadZone(target, profile)
        val windowSpent = strikeTicks > profile.lethalUntilTick
        val openingUp = SpearKinetics.closingSpeed(target) <= 0.0 &&
            SpearKinetics.gapTo(target) > profile.maxReach

        if (passedThrough || windowSpent || openingUp) {
            beginRecover(target)
        }
    }

    private fun advanceRecover(target: LivingEntity, profile: SpearKinetics.Profile) {
        recoverTicks++

        val gapOpen = SpearKinetics.gapTo(target) >= Recovery.returnDistance
        val cooled = recoverTicks >= profile.contactCooldownTicks

        // A grounded target is attacked from above, so the next run cannot begin until the height
        // for it has been bought back. Skipping this is what flies the second pass into the floor.
        val readyToDive = !isGrounded(target) || player.y - target.y >= Recovery.diveHeight

        if (cooled && gapOpen && readyToDive || recoverTicks >= MAX_RECOVER_TICKS) {
            phase = Phase.CLOSE
            breakAwayPoint = null
            chargeLeadTicks = chargeLead.random()
            return
        }

        // The break-away point is reachable, and once reached, still aiming at it means turning
        // back onto it — an orbit around a fixed point that holds until the tick cap expires.
        // Push it further out along the same heading instead, so the recovery stays a straight
        // climbing extension until the gap and the height are genuinely there.
        if (hasReached(breakAwayPoint)) {
            extendBreakAway(target)
        }
    }

    private fun hasReached(point: Vec3?): Boolean {
        if (point == null) {
            return false
        }

        val toPoint = point.subtract(player.position())
        if (toPoint.lengthSqr() <= REACHED_RADIUS * REACHED_RADIUS) {
            return true
        }

        // Overshot without passing close to it — a wing at ram speed can miss a point by more than
        // the radius, and turning back for it is the same orbit by another route.
        val heading = flatten(SpearKinetics.motionOf(player)) ?: return false
        return heading.dot(toPoint.normalize()) < OVERSHOT_DOT
    }

    private fun extendBreakAway(target: LivingEntity) {
        val heading = flatten(SpearKinetics.motionOf(player)) ?: return
        val grounded = isGrounded(target)
        val extend = if (grounded) Recovery.groundExtend else Recovery.airExtend
        val climb = if (grounded) Recovery.groundClimb else Recovery.airClimb

        breakAwayPoint = player.position()
            .add(heading.scale(extend.toDouble()))
            .add(0.0, climb.toDouble(), 0.0)
    }

    /**
     * Sets up the break-away, which is shaped by where the target is.
     *
     * A target **on the ground** is struck in a dive, so the recovery is mostly a pull-up: little
     * forward travel, a lot of climb. Height is the resource the next pass spends, and it can only
     * be bought with the speed this one still has.
     *
     * A target **in the air** is already at altitude, so there is nothing to climb back to — the
     * recovery is a long flat extension that opens the gap and gives room to turn. A steep climb
     * here would only bleed the speed the next strike needs.
     */
    private fun beginRecover(target: LivingEntity) {
        phase = Phase.RECOVER
        recoverTicks = 0
        strikeTicks = 0
        lastPassBandTicks = ticksInBand
        ticksInBand = 0

        // Carry straight on rather than turning here: a turn at ram speed costs more height than
        // the distance it saves, and the turn is what the CLOSE intercept is for anyway.
        val heading = flatten(SpearKinetics.motionOf(player))
            ?: flatten(player.position().subtract(target.position()))
            ?: return

        val grounded = isGrounded(target)
        val extend = if (grounded) Recovery.groundExtend else Recovery.airExtend
        val climb = if (grounded) Recovery.groundClimb else Recovery.airClimb

        breakAwayPoint = player.position()
            .add(heading.scale(extend.toDouble()))
            .add(0.0, climb.toDouble(), 0.0)
    }

    private fun isGrounded(target: LivingEntity) = !target.isFallFlying

    // ---------------------------------------------------------------- aiming

    private fun aim(target: LivingEntity) {
        val from = player.position()

        val point = when (phase) {
            // Lead the target so the two paths meet, instead of tail-chasing a glider that is as
            // fast as we are and never converging.
            Phase.CLOSE -> interceptPoint(target)

            // The server raycasts along the look direction, so on the pass the crosshair has to be
            // on the body itself. Aim at the middle of the hitbox, not the feet — the band is only
            // 2.5 blocks deep and the margin matters.
            Phase.STRIKE -> target.position().add(0.0, target.bbHeight * 0.5, 0.0)

            Phase.RECOVER -> breakAwayPoint ?: interceptPoint(target)
        }

        // Only the phase decision consults the profile; the aim itself is never bent away from the
        // target, because the server raycasts along the look and an offset aim simply misses.
        val rotation = Rotation.lookingAt(point, from)
        val plan = rotations.toRotationTarget(rotation, target, considerInventory = false)

        RotationManager.setRotationTarget(
            plan = flyable(plan),
            priority = Priority.IMPORTANT_FOR_USAGE_3,
            provider = this
        )
    }

    /**
     * The gliding hook in `MixinLivingEntity` only steers the wing while the active target's
     * correction is not `OFF`. Picking `OFF` in the rotation settings would therefore leave the
     * aircraft uncontrolled with nothing on screen to explain it, so that one choice is overridden
     * to the nearest correction that still flies.
     */
    private fun flyable(plan: RotationTarget): RotationTarget {
        if (plan.movementCorrection != MovementCorrection.OFF) {
            return plan
        }

        return RotationTarget(
            plan.rotation,
            plan.entity,
            plan.processors,
            plan.ticksUntilReset,
            plan.resetThreshold,
            plan.considerInventory,
            MovementCorrection.STRICT,
            plan.whenReached
        )
    }

    /**
     * Where to point so that our path and the target's meet, given both speeds.
     *
     * Solves `|R + V·t| = s·t` for the smallest positive `t`, i.e.
     * `(V·V - s²)·t² + 2(R·V)·t + R·R = 0`, with R the offset to the target, V its velocity and s
     * our speed. Falls back to aiming straight at it when there is no solution — we are too slow to
     * catch it on this heading, and pure pursuit at least keeps the pressure on.
     */
    private fun interceptPoint(target: LivingEntity): Vec3 {
        val aimAt = target.position().add(0.0, target.bbHeight * 0.5, 0.0)
        val relative = aimAt.subtract(player.position())
        val targetVelocity = SpearKinetics.motionOf(target)
        val ourSpeed = SpearKinetics.ownSpeed()

        if (ourSpeed < MIN_INTERCEPT_SPEED) {
            return aimAt
        }

        val a = targetVelocity.lengthSqr() - ourSpeed * ourSpeed
        val b = 2.0 * relative.dot(targetVelocity)
        val c = relative.lengthSqr()

        val meetTime = solveMeetTime(a, b, c) ?: return aimAt

        // Two gliders travel at almost the same speed, which drives the quadratic's leading term to
        // zero and lets the meet time run away. Worse, its sign flips as the target crosses our
        // line of approach, so the aim point jumps from far ahead of them to far behind between
        // neighbouring ticks and the wing weaves instead of closing. Cap the lead by how long pure
        // pursuit would take: no honest intercept is far longer than that, and a runaway solution
        // is exactly what this bound discards.
        val pursuitTicks = relative.length() / ourSpeed
        val cap = minOf(MAX_LEAD_TICKS, pursuitTicks * LEAD_CAP_FACTOR)

        return aimAt.add(targetVelocity.scale(meetTime.coerceAtMost(cap)))
    }

    // ---------------------------------------------------------------- weapon

    private fun heldSpearSlot() = Slots.Hotbar.findSlot { SpearKinetics.isKinetic(it) }
        ?.takeIf { it.hotbarIndex == player.inventory.selectedSlot }

    /**
     * A real hotbar swap, not a silent one. The charge is a *use*, and the client decides the use
     * animation and duration from the slot it believes is selected — a silent swap would leave the
     * client charging one item while the server charges another.
     *
     * The spear is held for the whole engagement rather than swapped in per pass. Everyone nearby
     * can see the held item, and a weapon that appears for one tick of every approach and vanishes
     * again is a far louder tell than simply fighting with a spear out. It goes back only when the
     * engagement ends, which is what a player does too.
     */
    private fun applySpearSlot(profile: SpearKinetics.Profile) {
        if (!autoSwap) {
            return
        }

        val wanted = profile.slot.hotbarIndex ?: return
        val selected = player.inventory.selectedSlot

        if (selected != wanted) {
            if (restoreSlot == -1) {
                restoreSlot = selected
            }
            player.inventory.selectedSlot = wanted
        }
    }

    private fun restoreHeldSlot() {
        if (restoreSlot in 0..8) {
            player.inventory.selectedSlot = restoreSlot
        }
        restoreSlot = -1
    }

    /**
     * Holding the use key is what keeps the charge alive: vanilla releases the item the moment it
     * sees the key up, so this has to be re-asserted every tick, and released back to the player's
     * real input rather than forced false.
     */
    private fun holdUse(hold: Boolean) {
        val key = mc.options.keyUse

        if (hold) {
            key.isDown = true
            forcingUse = true
        } else if (forcingUse) {
            key.isDown = key.isPressedOnAny
            forcingUse = false
        }
    }

    // ---------------------------------------------------------------- target

    private fun updateTarget() {
        targetTracker.validate { isSuitable(it) }

        if (targetTracker.target == null) {
            targetTracker.selectFirst { isSuitable(it) }
        }
    }

    private fun isSuitable(entity: LivingEntity): Boolean {
        if (entity === player || !entity.isAlive) {
            return false
        }

        if (playersOnly && entity !is Player) {
            return false
        }

        if (glidingOnly && !entity.isFallFlying) {
            return false
        }

        return player.distanceTo(entity) <= maxTargetRange
    }

    // ---------------------------------------------------------------- state

    private fun reset() {
        phase = Phase.CLOSE
        strikeTicks = 0
        recoverTicks = 0
        breakAwayPoint = null
        wantsCharge = false
        restoreHeldSlot()
    }

    override fun onDisabled() {
        targetTracker.reset()
        holdUse(false)
        reset()
        Boost.reset()
        AutoLaunch.reset()
    }

    private fun flatten(vector: Vec3): Vec3? {
        val flat = Vec3(vector.x, 0.0, vector.z)
        return if (flat.lengthSqr() > 1.0E-4) flat.normalize() else null
    }

    /**
     * Smallest strictly positive root of `a·t² + b·t + c = 0`, handling the near-linear case.
     */
    @Suppress("ReturnCount")
    private fun solveMeetTime(a: Double, b: Double, c: Double): Double? {
        if (kotlin.math.abs(a) < 1.0E-6) {
            if (kotlin.math.abs(b) < 1.0E-6) {
                return null
            }
            val t = -c / b
            return t.takeIf { it > 0.0 }
        }

        val discriminant = b * b - 4.0 * a * c
        if (discriminant < 0.0) {
            return null
        }

        val root = sqrt(discriminant)
        val first = (-b - root) / (2.0 * a)
        val second = (-b + root) / (2.0 * a)

        return listOfNotNull(first.takeIf { it > 0.0 }, second.takeIf { it > 0.0 }).minOrNull()
    }

    private const val MAX_RECOVER_TICKS = 80
    private const val MIN_INTERCEPT_SPEED = 0.05
    private const val MAX_LEAD_TICKS = 40.0

    /** Ceiling on the intercept lead, as a multiple of the pure-pursuit time to the target. */
    private const val LEAD_CAP_FACTOR = 2.0

    /** How close counts as having arrived at the break-away point. */
    private const val REACHED_RADIUS = 4.0

    /** Heading-vs-target dot below which the point counts as flown past rather than approached. */
    private const val OVERSHOT_DOT = -0.3

    /**
     * How the break-away is flown. The two sets exist because the geometry genuinely differs: a
     * grounded target is attacked downhill and the height has to be earned back before the next
     * run, while an airborne one is met level and only needs separation and turning room.
     */
    private object Recovery : ValueGroup("Recovery") {

        /** Forward travel after a pass on a grounded target — short, because this is a pull-up. */
        val groundExtend by float("GroundExtend", 12f, 4f..48f, "blocks")

        /** Height bought back after a dive. Paid for out of the speed the pass still carries. */
        val groundClimb by float("GroundClimb", 16f, 0f..48f, "blocks")

        /** Forward travel after a pass on a flying target — long and flat, to open turning room. */
        val airExtend by float("AirExtend", 22f, 4f..64f, "blocks")

        /** Barely any climb against a target that is already at altitude. */
        val airClimb by float("AirClimb", 4f, 0f..32f, "blocks")

        /**
         * Height advantage required over a grounded target before the next dive may start. Without
         * it the second pass is flown into the floor.
         */
        val diveHeight by float("DiveHeight", 12f, 0f..48f, "blocks")

        /** Gap that must reopen before the next approach begins. */
        val returnDistance by float("ReturnDistance", 24f, 8f..64f, "blocks")
    }

    /**
     * Speed is damage for a kinetic weapon, so rockets are thrust and thrust is DPS. Fired on the
     * approach, never during the charge — a rocket lit mid-strike arrives too late to change the
     * speed that pass and only wastes the stack.
     */
    private object Boost : ToggleableValueGroup(ModuleSpearElytraTarget, "Boost", true) {

        private val cooldown by int("Cooldown", 10, 0..60, "ticks")
        private val whileBoosting by boolean("WhileBoosting", false)

        private var cooldownTicks = 0

        fun reset() {
            cooldownTicks = 0
        }

        fun tickCooldown() {
            if (cooldownTicks > 0) {
                cooldownTicks--
            }
        }

        fun tryLaunch(target: LivingEntity, profile: SpearKinetics.Profile, phase: Phase): Boolean {
            if (phase == Phase.STRIKE || cooldownTicks > 0) {
                return false
            }

            if (!whileBoosting && hasOwnRocketInAir()) {
                return false
            }

            // Already fast enough to kill on the next pass; more thrust only widens the turn.
            if (phase == Phase.CLOSE && SpearKinetics.hasStrikeSpeed(target, profile)) {
                return false
            }

            val slot = Slots.OffhandWithHotbar.findSlot(Items.FIREWORK_ROCKET) ?: return false

            useHotbarSlotOrOffhand(slot, 0)
            cooldownTicks = cooldown
            return true
        }

        private fun hasOwnRocketInAir() = world.entitiesForRendering().any {
            it is FireworkRocketEntity && it.isAlive && it.shooter === player
        }
    }

    private object AutoLaunch : ToggleableValueGroup(ModuleSpearElytraTarget, "AutoLaunch", true) {

        private val delay by int("Delay", 6, 0..15, "ticks")

        private var ticksNotFlying = 0

        fun reset() {
            ticksNotFlying = 0
        }

        @Suppress("ReturnCount")
        fun tick() {
            if (!enabled) {
                ticksNotFlying = 0
                return
            }

            if (ticksNotFlying < delay) {
                ticksNotFlying++
                return
            }

            if (player.onGround() || player.isPassenger || player.isInWater || player.abilities.flying) {
                return
            }

            val chest = player.getItemBySlot(EquipmentSlot.CHEST)
            if (!chest.`is`(Items.ELYTRA) || chest.nextDamageWillBreak()) {
                return
            }

            player.startFallFlying()
            network.send(
                ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING)
            )
            ticksNotFlying = 0
        }
    }
}


