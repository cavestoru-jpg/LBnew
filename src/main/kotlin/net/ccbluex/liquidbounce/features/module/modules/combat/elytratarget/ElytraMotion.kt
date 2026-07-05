/*
 * Elytra Motion - Freezes movement during elytra combat
 * Adapted from Elysium's ElytraMotion for LiquidBounce
 */
package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.raytracing.isLookingAtEntity
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Freezes player movement while fighting on elytra
 * to improve hit accuracy.
 */
internal object ElytraMotion : ToggleableValueGroup(ModuleElytraTarget, "Motion", false) {

    private val mode by enumChoice("Mode", MotionMode.NEW)
    private val moment by boolean("Moment", true)
    private val speedCheck by boolean("SpeedCheck", true)
    private val attackDistance by float("AttackDistance", 3.0f, 1.0f..6.0f, "blocks")
    private val autoFirework by boolean("AutoFirework", false)

    private var freeze: Boolean = false
    private var wasLocked: Boolean = false
    private var frozenPosition: Vec3? = null
    private var beforeFreezeVelocity: Vec3? = null

    private val timer = Chronometer()

    override val running: Boolean
        get() = super.running && ModuleElytraTarget.target != null

    enum class MotionMode(override val tag: String) : net.ccbluex.liquidbounce.config.types.list.Tagged {
        NEW("New"),
        OLD("Old")
    }

    @Suppress("unused")
    private val tickHandler = tickHandler {
        if (!player.isFallFlying || shouldSuspendForElytraTarget()) {
            unfreeze()
            return@tickHandler
        }

        when (mode) {
            MotionMode.NEW -> updateNew()
            MotionMode.OLD -> updateOld()
        }

        if (autoFirework) {
            val target = ModuleElytraTarget.target
            if (target != null && timer.hasElapsed(500)) {
                Slots.OffhandWithHotbar.findSlot(Items.FIREWORK_ROCKET)?.let {
                    useHotbarSlotOrOffhand(it, 0)
                }
                timer.reset()
            }
        }
    }

    @Suppress("unused")
    private val velocityHandler = handler<MovementInputEvent> { event ->
        if (!freeze) return@handler

        // Only cancel input, don't directly modify position or deltaMovement
        // Direct position modification causes desync with server (BadPacketsJ)
        if (mode == MotionMode.NEW && player.isFallFlying) {
            event.directionalInput = net.ccbluex.liquidbounce.utils.movement.DirectionalInput.NONE
        }

        if (mode == MotionMode.OLD && player.isFallFlying) {
            event.directionalInput = net.ccbluex.liquidbounce.utils.movement.DirectionalInput.NONE
        }
    }

    private fun updateNew() {
        val target = ModuleElytraTarget.target
        val isSpeed = speedCheck && target != null && getEntityBPS(target) >= 20

        // Check if rotations are ready (looking at target)
        val rotationsReady = target != null && RotationManager.currentRotation?.let { rotation ->
            isLookingAtEntity(
                toEntity = target,
                rotation = rotation,
                range = attackDistance.toDouble() + 1.0,
                throughWallsRange = 0.0
            ) != null
        } ?: false

        val shouldFreeze = target != null
            && getHeadDistance(target) <= attackDistance.toDouble()
            && !isSpeed
            && (!moment || !target.isFallFlying)
            && rotationsReady

        if (shouldFreeze) {
            if (!freeze) {
                frozenPosition = player.position()
                beforeFreezeVelocity = player.deltaMovement
            }
            freeze = true
            lockKeys()
        } else {
            if (beforeFreezeVelocity != null) {
                player.deltaMovement = Vec3(
                    beforeFreezeVelocity!!.x,
                    0.0,
                    beforeFreezeVelocity!!.z
                )
            }
            unfreeze()
        }
    }

    private fun updateOld() {
        if (!player.isFallFlying) {
            freeze = false
            unlockKeys()
            return
        }

        val target = ModuleElytraTarget.target
        val elytraTarget = ModuleElytraTarget
        freeze = checkOld(target)
        unlockKeys()
    }

    private fun checkOld(target: net.minecraft.world.entity.LivingEntity?): Boolean {
        if (target == null) return false

        if (player.isFallFlying) {
            val canTarget = ElytraChase.shouldSyncTargetFlight(target)
            return !canTarget && player.distanceTo(target) < attackDistance
        }

        return false
    }

    private fun shouldSuspendForElytraTarget(): Boolean {
        val target = ModuleElytraTarget.target
        val auraFlightActive = player.isFallFlying
                && target != null
                && target.isFallFlying

        if (auraFlightActive) {
            freeze = false
            frozenPosition = null
            beforeFreezeVelocity = null
        }
        return auraFlightActive
    }

    private fun getHeadDistance(target: net.minecraft.world.entity.LivingEntity): Double {
        val playerEye = player.eyePosition
        val targetHead = target.eyePosition.add(0.0, (target.y - target.yo) * 2.0, 0.0)
        return playerEye.distanceTo(targetHead)
    }

    private fun getEntityBPS(entity: net.minecraft.world.entity.LivingEntity): Double {
        val dx = entity.x - entity.xo
        val dz = entity.z - entity.zo
        return sqrt(dx * dx + dz * dz) * 20.0
    }

    private fun unfreeze() {
        freeze = false
        frozenPosition = null
        beforeFreezeVelocity = null
        unlockKeys()
    }

    private fun lockKeys() {
        if (!wasLocked) {
            // In LiquidBounce we use input handling differently
            // The freeze is handled via velocity handler
            wasLocked = true
        }
    }

    private fun unlockKeys() {
        if (wasLocked) {
            wasLocked = false
        }
    }

    fun onDisable() {
        freeze = false
        frozenPosition = null
        beforeFreezeVelocity = null
        unlockKeys()
    }
}
