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
import net.ccbluex.liquidbounce.deeplearn.DeepLearningEngine
import net.ccbluex.liquidbounce.deeplearn.clone.CloneCombatSignals
import net.ccbluex.liquidbounce.deeplearn.clone.CloneModels
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug
import net.ccbluex.liquidbounce.lang.translation
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.entity.box
import net.ccbluex.liquidbounce.utils.entity.lastPos
import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Aims by sampling from a model trained on the player's own recorded aim.
 *
 * Every other smoother here builds a trajectory out of formulas — Fitts's law, pink noise, spring
 * damping — which reproduces how human aim *looks* but not how it is *distributed*. A classifier
 * does not care what the curve looks like; it cares whether the step sizes, the pauses and the
 * corrections come from the same distribution as a person's. This mode has no shape of its own:
 * it draws each tick from what the player actually did in comparable situations.
 *
 * Two consequences fall out of that and are load-bearing:
 *
 * - The output goes onto the sensitivity grid *exactly*, as an integer number of mouse counts,
 *   and is marked normalized so [Rotation.normalize] leaves it alone. The deliberate off-grid
 *   dither that protects the other modes from GCD analysis would here be a tell in its own right,
 *   because a real mouse cannot produce a fractional count.
 * - The post-processors are suppressed. Fail, ShortStop and Jitter add hand-made deviations on top,
 *   which is precisely the kind of signature the model exists to avoid — and the player's own
 *   misses and pauses are already in the sampled distribution.
 */
class CloneAngleSmooth(
    parent: ModeValueGroup<*>
) : AngleSmooth("Clone", parent, arrayListOf("AI", "Minarai")) {

    private val modelChoice = modes<CloneModels.ModelChoice>("Model", 0) { group ->
        CloneModels.register(group)
    }

    /**
     * Scales both the spread of the sampled step and the sharpness of the mixture choice. `1` is
     * the player as recorded; below that the clone becomes a cleaner, more consistent version of
     * them, above that a sloppier one. It reaches the aim only — see `CloneModel.sampleAttack`.
     *
     * Readable from outside so `.clone eval` can score the clone at the setting it is actually
     * being run at instead of at one nobody selected.
     */
    val temperature by float("Temperature", 1f, 0f..1.5f)

    /**
     * Whether the clone also decides when to click.
     *
     * With this off the aim is the player's but the clicks are still the clicker's own cadence,
     * and the *pairing* of the two — where the crosshair was when the swing went out — stays
     * bot-shaped no matter how good the aim is. That pairing is one of the easiest things for a
     * classifier to check, which is why this defaults on.
     */
    private val driveClicks by boolean("DriveClicks", true)

    /**
     * Used for the reset path and whenever no model is available.
     *
     * Explicit turn speeds because the default is 180°/tick — an instant snap. Selecting Clone
     * without having trained anything used to produce exactly that, with the humanization
     * processors suppressed on top of it.
     */
    private val fallback = LinearAngleSmooth(
        parent,
        horizontalTurnSpeed = 18f..32f,
        verticalTurnSpeed = 12f..22f
    )

    /**
     * Only while a model is actually driving. With none selected the output comes from the
     * fallback, and stripping Fail/ShortStop/Jitter off a plain linear turn would leave the
     * least human option in the client rather than the most.
     */
    override val suppressesPostProcessors: Boolean
        get() = modelChoice.activeMode.model != null

    /**
     * The anchor is taken from the target entity's hitbox centre and the passed target rotation is
     * ignored, because the model was trained against where the *player* aimed rather than against
     * the point KillAura picked.
     */
    override val derivesTargetFromEntity: Boolean get() = true

    private val features = FloatArray(FeatureSchema.FEATURES)

    private var lastTick = -1
    private var lastEntityId: Int? = null
    private var previousAction = floatArrayOf(0f, 0f)
    private var previousTarget: TargetGeometry? = null

    private var attackTick = -1
    private var attackDecision = false
    private var outOfCoverage = 0

    private class TargetGeometry(val yaw: Float, val pitch: Float, val distance: Float)

    /**
     * The model's click decision, or `null` when it has not run this tick and therefore has no
     * opinion. Callers fall back to their own scheduling on `null` rather than freezing.
     */
    val attackDecisionThisTick: Boolean?
        get() = if (driveClicks && attackTick == player.tickCount) attackDecision else null

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val model = modelChoice.activeMode.model
        if (!DeepLearningEngine.isInitialized || model == null) {
            notifyUnavailable(model == null)
            return fallback.process(rotationTarget, currentRotation, targetRotation)
        }

        val entity = rotationTarget.entity

        // With no entity this is the reset, where the silent rotation is handed back to the
        // player's real one. The model must not drive it, for two reasons that compound:
        //
        // It was never trained for it — every target-derived feature here is a fabrication, and
        // the angular velocity would be computed from the player's own mouse motion mislabelled
        // as the target's. And it cannot be trusted to finish: its output is a sample with real
        // probability mass on exactly zero, so it can park a couple of degrees short forever.
        // RotationManager only releases once the residual reaches zero, and it only snaps the
        // last bit shut inside ResetThreshold — park outside that and the override is held for
        // good, with every movement packet carrying a rotation the player never made.
        if (entity == null) {
            model.resetState()
            lastEntityId = null
            previousTarget = null
            previousAction[0] = 0f
            previousAction[1] = 0f
            return fallback.process(rotationTarget, currentRotation, targetRotation)
        }

        val tick = player.tickCount

        // A respawn or dimension change builds a fresh LocalPlayer whose tickCount restarts near
        // zero, so the gap test below goes negative and never fires. Detect it explicitly.
        if (tick < lastTick) {
            lastTick = Int.MIN_VALUE
        }

        // Only a genuine gap in the tick stream resets the memory. A target *switch* deliberately
        // does not: a person swinging between two opponents does not reset their arm, and wiping
        // the hidden state mid-motion would restart the acceleration profile at exactly the moment
        // an anticheat can see a target change — an event-aligned artefact, which is far easier to
        // detect than any statistical one.
        if (tick - lastTick > 1) {
            model.resetState()
            previousAction[0] = 0f
            previousAction[1] = 0f
            previousTarget = null
        }
        lastTick = tick

        // The target's angular velocity is a difference between two consecutive positions *of the
        // same target*. Across a switch there is no such quantity, so the reference is dropped
        // even though the model's memory is not.
        val entityId = entity?.id
        if (entityId != lastEntityId) {
            previousTarget = null
        }
        lastEntityId = entityId

        // The anchor is the hitbox centre, not the point KillAura picked. The model was trained
        // against where the *player* aimed, so conditioning it on the bot's choice would feed the
        // bot's own behaviour back into it.
        val target = if (entity != null) {
            Rotation.lookingAt(point = entity.box.center, from = player.eyePosition)
        } else {
            targetRotation
        }
        val previous = previousTarget

        // With no entity this is the reset path, where the silent rotation is being handed back to
        // the player's real one. That is still mouse movement on the wire and has to look like the
        // player's, so the model drives it too — the angle it has to close is in distribution even
        // though there is nothing to measure a distance to. Reusing the last known distance keeps
        // that feature plausible instead of feeding a zero the model has only ever seen paired
        // with "no target at all".
        val distance = when {
            entity != null -> player.eyePosition.distanceTo(entity.box.center).toFloat()
            previous != null -> previous.distance
            else -> DEFAULT_DISTANCE
        }

        // Movement is resolved in the player's own frame, so "strafing around the target" and
        // "walking at it" are distinguishable — they produce visibly different mouse motion.
        val movement = FeatureSchema.toLocalMovement(
            player.x - player.lastPos.x,
            player.z - player.lastPos.z,
            player.yRot
        )

        FeatureSchema.fillFromGeometry(
            out = features,
            prevDxDeg = previousAction[0],
            prevDyDeg = previousAction[1],
            ownYaw = currentRotation.yaw,
            ownPitch = currentRotation.pitch,
            moveForward = movement[0],
            moveStrafe = movement[1],
            attackedPrev = attackDecision && attackTick == tick - 1,
            hasTarget = true,
            targetYaw = target.yaw,
            targetPitch = target.pitch,
            distance = distance,
            hadPrevTarget = previous != null,
            prevTargetYaw = previous?.yaw ?: 0f,
            prevTargetPitch = previous?.pitch ?: 0f,
            prevDistance = previous?.distance ?: 0f,
            hurtTime = (entity as? LivingEntity)?.hurtTime ?: 0,
            onTarget = entity != null && isInCrosshair(entity, currentRotation, distance),
            cooldown = player.getAttackStrengthScale(0f),
            sprinting = player.isSprinting,
            usingItem = player.isUsingItem,
            knockedBack = CloneCombatSignals.receivedVelocity
        )
        previousTarget = TargetGeometry(target.yaw, target.pitch, distance)

        // Read before stepping: step() standardizes the array in place, so afterwards these are
        // z-scores rather than degrees.
        //
        // Nothing is done about being outside what the profile covers — silently swapping in a
        // hand-written smoother would put its signature back on the wire. It is surfaced instead,
        // because "the clone spends half the fight extrapolating" is a fact about the recording
        // that the user can act on and the model cannot.
        if (hypot(features[FeatureSchema.F_DELTA_YAW], features[FeatureSchema.F_DELTA_PITCH])
            > model.metadata.coverageAngle
        ) {
            outOfCoverage++
        }

        // `.clone reload` can close this model from another thread between ticks. Falling back for
        // one tick is a far better outcome than letting that race take the aim pipeline down.
        val step = runCatching { model.step(features, temperature, ThreadLocalRandom.current()) }
            .getOrElse { return fallback.process(rotationTarget, currentRotation, targetRotation) }

        // Back onto the grid. The model works in degrees so it survives a sensitivity change, but
        // what leaves this method has to be a whole number of counts at the *current* sensitivity.
        val gcd = RotationUtil.gcd
        val deltaYaw = (step.deltaYaw / gcd).roundToInt() * gcd
        val deltaPitch = (step.deltaPitch / gcd).roundToInt() * gcd

        previousAction[0] = deltaYaw.toFloat()
        previousAction[1] = deltaPitch.toFloat()

        attackDecision = step.attack
        attackTick = tick

        ModuleDebug.debugParameter(this, "DeltaYaw", deltaYaw)
        ModuleDebug.debugParameter(this, "DeltaPitch", deltaPitch)
        ModuleDebug.debugParameter(this, "Attack", step.attack)
        ModuleDebug.debugParameter(this, "OutOfCoverage", outOfCoverage)

        return Rotation(
            currentRotation.yaw + deltaYaw.toFloat(),
            (currentRotation.pitch + deltaPitch.toFloat()).coerceIn(-90f, 90f),
            isNormalized = true
        )
    }

    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        val model = modelChoice.activeMode.model ?: return fallback.calculateTicks(
            currentRotation,
            targetRotation
        )

        val angle = currentRotation.angleTo(targetRotation)
        val speed = model.metadata.approachSpeedFor(angle)
        return ceil(angle / speed).toInt().coerceIn(1, MAX_TICKS)
    }

    /**
     * Whether the crosshair is actually on the hitbox, by the same test the recorder applied when it
     * wrote the training label — `ModuleCloneRecorder.isInCrosshair`, down to the range margin.
     *
     * It has to be the same test and not an angular threshold. A hitbox is far more forgiving
     * vertically than horizontally (at three blocks a player's box admits about ±6° of yaw but ±18°
     * of pitch), so a single angle cannot stand in for it at any threshold: 3° was true on 2 % of the
     * recorded combat ticks where the raytrace was true on 44 %. Feeding the model a column that is
     * off almost always, having trained it on one that is on half the time, silences whatever the
     * model learned to condition on it — including when the player swings.
     */
    private fun isInCrosshair(entity: Entity, rotation: Rotation, distance: Float) =
        findEntityInCrosshair(
            range = distance.toDouble() + CROSSHAIR_RANGE_MARGIN,
            rotation = rotation
        ) { it === entity } != null

    private fun notifyUnavailable(missingModel: Boolean) {
        if (!notificationChronometer.hasElapsed(NOTIFICATION_INTERVAL)) {
            return
        }
        notificationChronometer.reset()

        if (missingModel) {
            chat(markAsError(translation("liquidbounce.rotationSystem.angleSmooth.clone.noModel")))
        } else {
            chat(markAsError(translation("liquidbounce.unsupportedDeepLearning")))
        }
        chat(
            markAsError(
                translation("liquidbounce.rotationSystem.angleSmooth.clone.fallback", fallback.name)
            )
        )
    }

    companion object {
        private const val NOTIFICATION_INTERVAL = 5000L
        private const val MAX_TICKS = 30

        /** Slack past the box centre so the ray reaches the near face. Matches the recorder's. */
        private const val CROSSHAIR_RANGE_MARGIN = 1.0

        /** Stand-in for the reset path before any target has been seen. Typical melee range. */
        private const val DEFAULT_DISTANCE = 3f

        // Knockback used to be inferred here from horizontal speed, which ordinary sprint-jumping
        // exceeds — so a column that was near-always zero in training was near-always one in
        // play. Both sides now read CloneCombatSignals.

        private val notificationChronometer = Chronometer()
    }
}
