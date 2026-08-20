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
package net.ccbluex.liquidbounce.features.module.modules.misc.clonerecorder

import net.ccbluex.liquidbounce.config.gson.adapter.toUnderlinedString
import net.ccbluex.liquidbounce.config.gson.publicGson
import net.ccbluex.liquidbounce.deeplearn.clone.CloneCombatSignals
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema
import net.ccbluex.liquidbounce.deeplearn.clone.data.AimSequence
import net.ccbluex.liquidbounce.deeplearn.clone.data.AimTick
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil.angleDifference
import net.ccbluex.liquidbounce.utils.client.FloatValueProvider
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.clickablePath
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.combat.TargetPriority
import net.ccbluex.liquidbounce.utils.combat.TargetTracker
import net.ccbluex.liquidbounce.utils.entity.box
import net.ccbluex.liquidbounce.utils.entity.lastPos
import net.ccbluex.liquidbounce.utils.entity.lastRotation
import net.ccbluex.liquidbounce.utils.entity.rotation
import net.ccbluex.liquidbounce.utils.entity.ping
import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.minecraft.world.entity.LivingEntity
import java.time.LocalDateTime
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Records the player's own aim so a clone can be trained from it.
 *
 * The value of the recording is that it is *untouched*: overshoots, corrections, idle ticks and
 * plain misses are the shape of a specific person's aim, and any filtering of "bad" ticks would
 * remove exactly what makes the profile theirs. The only thing rejected here is data that is not
 * the player's own — anything recorded while a module was steering the rotation would teach the
 * clone to imitate the client it is supposed to replace.
 */
object ModuleCloneRecorder : ClientModule("CloneRecorder", ModuleCategories.MISC, disableOnQuit = true) {

    init {
        // Recording is a deliberate, per-session act; it has no business being in a shared config.
        doNotIncludeAlways()
    }

    private val profile by text("Profile", "default")

    private val targetTracker = tree(
        TargetTracker(
            defaultPriority = TargetPriority.DIRECTION,
            rangeValue = FloatValueProvider("Range", 8f, 3f..12f)
        )
    )

    /**
     * Keep only the ticks around combat. Off, the profile captures the whole session — useful for
     * studying idle behaviour, wasteful for training a clone.
     */
    private val onlyAroundCombat by boolean("OnlyAroundCombat", true)

    private val gym = tree(CloneGym)

    /** Flush this often so a crash costs at most a few minutes of recording. */
    private const val FLUSH_INTERVAL = 5_000

    /**
     * Ticks kept either side of a fight. Two seconds each way, matching the context an anticheat
     * cuts around an attack — the approach and the disengage are behaviour, the walk between
     * fights is not.
     */
    private const val LEAD_TICKS = 40
    private const val TRAIL_TICKS = 40

    /** Fraction of a grid step a delta may sit off before it counts as contaminated. */
    private const val GRID_TOLERANCE = 0.05

    /** A handful of stray ticks is float noise; a steady stream is another module. */
    private const val GRID_WARN_AFTER = 40

    private val sequences = mutableListOf<AimSequence>()
    private val ticks = mutableListOf<AimTick>()

    /** Recent target-less ticks, kept only long enough to become the lead-in of the next fight. */
    private val leadIn = ArrayDeque<AimTick>()
    private var sinceTarget = 0

    private var recordedTotal = 0
    private var sinceFlush = 0

    /** State captured at the start of the previous tick, waiting for its action to be known. */
    private var pending: Pending? = null
    private var sequenceGcd = 0.0
    private var sessionTick = 0

    /** Serializes background writes so two flushes cannot interleave in the profile folder. */
    private val flushLock = Any()

    /** Ticks whose movement did not land on the sensitivity grid — see [checkGridPurity]. */
    private var offGridTicks = 0
    private var gridWarned = false

    @Suppress("LongParameterList")
    private class Pending(
        val rotation: Rotation,
        val targetYaw: Float,
        val targetPitch: Float,
        val distance: Float,
        val hurtTime: Int,
        val targetWidth: Float,
        val targetHeight: Float,
        val moveForward: Float,
        val moveStrafe: Float,
        val onTarget: Boolean,
        val hasTarget: Boolean,
        val attackCooldown: Float,
        val sprinting: Boolean,
        val sneaking: Boolean,
        val onGround: Boolean,
        val usingItem: Boolean,
        val health: Float,
        val targetsInRange: Int,
        val ping: Int,
        val sessionTick: Int
    )

    override fun onEnabled() {
        sequences.clear()
        ticks.clear()
        recordedTotal = 0
        sinceFlush = 0
        sessionTick = 0
        offGridTicks = 0
        gridWarned = false
        pending = null
        sequenceGcd = RotationUtil.gcd

        chat(regular("Recording profile "), variable(profile), regular("..."))
    }

    override fun onDisabled() {
        breakSequence()
        flush(final = true)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        breakSequence()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        // All three combat signals come from the shared object, so the recorder and the live aim
        // path read the same quantities — the attack flag counts real ServerboundAttackPackets
        // that survived cancellation, which is exactly what the label has to mean.
        val attackedDuringLastTick = CloneCombatSignals.attackedLastTick
        val velocityDuringLastTick = CloneCombatSignals.receivedVelocity
        val damageDuringLastTick = CloneCombatSignals.tookDamage
        sessionTick++

        // A rotation the player did not produce is not a sample of the player. This is the one
        // guard that has to hold, because a poisoned profile is not visible in the data — it only
        // shows up later as a clone that imitates the previous smoother.
        if (RotationManager.currentRotation != null || mc.screen != null || player.isDeadOrDying) {
            breakSequence()
            return@handler
        }

        val gcd = RotationUtil.gcd
        if (gcd != sequenceGcd) {
            breakSequence()
            sequenceGcd = gcd
        }

        val target = gym.target ?: targetTracker.selectFirst()
        val eyes = player.eyePosition
        val rotation = player.rotation

        commitPending(
            rotation,
            gcd,
            attackedDuringLastTick,
            velocityDuringLastTick,
            damageDuringLastTick
        )

        val targetRotation = target?.let { Rotation.lookingAt(point = it.box.center, from = eyes) }
        val movement = FeatureSchema.toLocalMovement(
            player.x - player.lastPos.x,
            player.z - player.lastPos.z,
            rotation.yaw
        )

        pending = Pending(
            rotation = rotation,
            targetYaw = targetRotation?.yaw ?: 0f,
            targetPitch = targetRotation?.pitch ?: 0f,
            distance = target?.let { eyes.distanceTo(it.box.center).toFloat() } ?: 0f,
            hurtTime = target?.hurtTime ?: 0,
            targetWidth = target?.box?.let { (it.maxX - it.minX).toFloat() } ?: 0f,
            targetHeight = target?.box?.let { (it.maxY - it.minY).toFloat() } ?: 0f,
            moveForward = movement[0],
            moveStrafe = movement[1],
            onTarget = target != null && isInCrosshair(target, rotation),
            hasTarget = target != null,
            attackCooldown = player.getAttackStrengthScale(0f),
            sprinting = player.isSprinting,
            sneaking = player.isShiftKeyDown,
            onGround = player.onGround(),
            usingItem = player.isUsingItem,
            health = player.health,
            targetsInRange = targetTracker.targets().count(),
            ping = player.ping,
            sessionTick = sessionTick
        )

        // Completed sequences go to disk, but the one in progress keeps running — chopping it here
        // would manufacture breaks every few minutes and destroy exactly the long-range continuity
        // a session-drift model would need.
        if (sinceFlush >= FLUSH_INTERVAL) {
            flush(final = false)
        }
    }

    /**
     * Turns the state captured last tick into a sample, now that the movement that followed it is
     * known. The action is the *difference* between the two rotations, quantized back into whole
     * mouse counts — which is what the player's hardware actually produced.
     */
    @Suppress("LongParameterList")
    private fun commitPending(
        current: Rotation,
        gcd: Double,
        attacked: Boolean,
        receivedVelocity: Boolean,
        tookDamage: Boolean
    ) {
        val previous = pending ?: return

        val deltaYaw = angleDifference(current.yaw, previous.rotation.yaw)
        val deltaPitch = angleDifference(current.pitch, previous.rotation.pitch)
        checkGridPurity(deltaYaw, deltaPitch, gcd)

        accept(
            AimTick(
                ownYaw = previous.rotation.yaw,
                ownPitch = previous.rotation.pitch,
                dx = (deltaYaw / gcd).roundToInt(),
                dy = (deltaPitch / gcd).roundToInt(),
                targetYaw = previous.targetYaw,
                targetPitch = previous.targetPitch,
                distance = previous.distance,
                hurtTime = previous.hurtTime,
                targetWidth = previous.targetWidth,
                targetHeight = previous.targetHeight,
                moveForward = previous.moveForward,
                moveStrafe = previous.moveStrafe,
                onTarget = previous.onTarget,
                attacked = attacked,
                hasTarget = previous.hasTarget,
                attackCooldown = previous.attackCooldown,
                sprinting = previous.sprinting,
                sneaking = previous.sneaking,
                onGround = previous.onGround,
                usingItem = previous.usingItem,
                receivedVelocity = receivedVelocity,
                tookDamage = tookDamage,
                health = previous.health,
                targetsInRange = previous.targetsInRange,
                ping = previous.ping,
                sessionTick = previous.sessionTick
            )
        )
        sinceFlush++
    }

    /**
     * Files one finished tick, keeping only what sits around combat.
     *
     * The clone is only ever asked to aim at something, and the detectors that matter only look at
     * combat too — Shard collects nothing outside a couple of seconds of an attack. Recording an
     * hour of walking to get ten minutes of fighting spends the training budget on a regime that
     * is never deployed, and it is what made the first profiles read as 1% attacks with the
     * "target" behind the player.
     *
     * So: while a target is tracked the tick is kept; ticks just before one appears are kept as
     * lead-in (they hold the approach); ticks just after it goes are kept as trail (the disengage,
     * and the rotation handing itself back). Anything beyond that closes the sequence.
     */
    private fun accept(tick: AimTick) {
        if (!onlyAroundCombat) {
            ticks.add(tick)
            return
        }

        if (tick.hasTarget) {
            if (ticks.isEmpty()) {
                ticks.addAll(leadIn)
            }
            leadIn.clear()
            ticks.add(tick)
            sinceTarget = 0
            return
        }

        if (ticks.isEmpty()) {
            // Nothing in progress: hold the tick only as possible lead-in for the next fight.
            leadIn.addLast(tick)
            while (leadIn.size > LEAD_TICKS) {
                leadIn.removeFirst()
            }
            return
        }

        ticks.add(tick)
        sinceTarget++
        if (sinceTarget >= TRAIL_TICKS) {
            breakSequence()
        }
    }

    /**
     * Warns once if the recorded movement is not landing on the sensitivity grid.
     *
     * Every delta a mouse produces is a whole number of counts. If it is not, something is
     * rewriting the rotation — another module, a mod, a macro — and the profile is a recording of
     * that thing rather than of the player. Catching it in the first seconds is worth a great deal
     * more than discovering it after an hour of play.
     */
    private fun checkGridPurity(deltaYaw: Float, deltaPitch: Float, gcd: Double) {
        val tolerance = gcd * GRID_TOLERANCE
        val yawOff = abs(deltaYaw - (deltaYaw / gcd).roundToInt() * gcd) > tolerance
        val pitchOff = abs(deltaPitch - (deltaPitch / gcd).roundToInt() * gcd) > tolerance

        if (!yawOff && !pitchOff) {
            return
        }

        offGridTicks++
        if (gridWarned || offGridTicks < GRID_WARN_AFTER) {
            return
        }

        gridWarned = true
        chat(
            markAsError(
                "Recorded movement is not on the sensitivity grid — something is rewriting your " +
                    "rotation. Disable other modules before recording, or this profile is useless."
            )
        )
    }

    private fun isInCrosshair(target: LivingEntity, rotation: Rotation): Boolean {
        val range = player.eyePosition.distanceTo(target.box.center) + 1.0
        return findEntityInCrosshair(range, rotation) { it === target }?.entity != null
    }

    private fun breakSequence() {
        pending = null
        sinceTarget = 0
        leadIn.clear()

        if (ticks.size < AimSequence.MIN_LENGTH) {
            ticks.clear()
            return
        }

        sequences.add(
            AimSequence(
                version = AimSequence.VERSION,
                profile = profile,
                gcd = sequenceGcd,
                sensitivity = mc.options.sensitivity().get(),
                timestamp = System.currentTimeMillis(),
                ticks = ticks.toList()
            )
        )
        recordedTotal += ticks.size
        ticks.clear()
    }

    private fun flush(final: Boolean) {
        sinceFlush = 0

        if (sequences.isEmpty()) {
            if (final) {
                chat(regular("No aim recorded."))
            }
            return
        }

        // Snapshot on the game thread, write on a background one: serializing minutes of ticks to
        // JSON was a visible hitch, and a flush lands mid-fight by design. On failure the batch is
        // handed back to the front of the queue so the next flush retries it instead of losing it.
        val batch = sequences.toList()
        sequences.clear()

        val recorded = batch.sumOf { it.ticks.size }
        val count = batch.size
        val withTarget = batch.sumOf { sequence -> sequence.ticks.count { it.hasTarget } }
        val share = if (recorded == 0) 0f else withTarget.toFloat() / recorded * 100f
        val folder = AimSequence.folderOf(profile)

        thread(name = "clone-recorder-flush", isDaemon = false) {
            synchronized(flushLock) {
                runCatching {
                    folder.mkdirs()

                    val baseName = LocalDateTime.now().toUnderlinedString()
                    var file = folder.resolve("$baseName.json")
                    var index = 0
                    while (file.exists()) {
                        file = folder.resolve("${baseName}_${index++}.json")
                    }

                    file.bufferedWriter().use { writer ->
                        publicGson.toJson(batch, writer)
                    }
                    file
                }.onFailure { error ->
                    mc.execute {
                        sequences.addAll(0, batch)
                        chat(
                            markAsError(
                                "Failed to write recording (kept in memory): ${error.localizedMessage}"
                            )
                        )
                    }
                }.onSuccess { file ->
                    mc.execute {
                        chat(
                            regular("Wrote "),
                            variable("$recorded"),
                            regular(" ticks in "),
                            variable("$count"),
                            regular(" sequences ("),
                            variable("%.0f%%".format(share)),
                            regular(" with a target) to "),
                            clickablePath(file)
                        )
                    }
                }
            }
        }
    }
}
