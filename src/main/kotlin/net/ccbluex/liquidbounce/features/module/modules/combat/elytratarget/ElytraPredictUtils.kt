/*
 * ElytraTarget Prediction Utilities
 * Adapted from Elysium's PredictUtils for LiquidBounce
 */
package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.math.fma
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Position data cache for entity prediction
 */
class PositionData {
    var serverX: Double = 0.0
    var serverY: Double = 0.0
    var serverZ: Double = 0.0
    var prevServerX: Double = 0.0
    var prevServerY: Double = 0.0
    var prevServerZ: Double = 0.0
    var backUpX: Double = 0.0
    var backUpY: Double = 0.0
    var backUpZ: Double = 0.0
    var lastSpeed: Double = 0.0
    var prevSpeed: Double = 0.0
    var lastUpdate: Long = 0

    val resolvedPos: Vec3
        get() = Vec3(serverX, serverY, serverZ)

    val resolvedForward: Vec3
        get() = Vec3(serverX - prevServerX, serverY - prevServerY, serverZ - prevServerZ)

    fun update(x: Double, y: Double, z: Double) {
        backUpX = prevServerX
        backUpY = prevServerY
        backUpZ = prevServerZ

        prevServerX = serverX
        prevServerY = serverY
        prevServerZ = serverZ
        serverX = x
        serverY = y
        serverZ = z

        prevSpeed = lastSpeed
        lastSpeed = resolvedForward.length() * 20.0
        lastUpdate = System.currentTimeMillis()
    }

    fun isSpeedChanged(): Boolean {
        return lastSpeed >= 20.0 || (lastSpeed != prevSpeed && lastSpeed == 0.0)
    }
}

/**
 * Utility for predicting entity positions, especially for elytra combat.
 * Adapted from Elysium's PredictUtils.
 */
object ElytraPredictUtils {

    private val positionCache = ConcurrentHashMap<UUID, PositionData>()

    fun updateEntity(entity: LivingEntity) {
        val data = positionCache.computeIfAbsent(entity.uuid) { PositionData() }
        data.update(entity.x, entity.y, entity.z)
    }

    fun getData(entity: LivingEntity): PositionData? {
        return positionCache[entity.uuid]
    }

    fun predict(entity: LivingEntity, pos: Vec3, ticks: Int): Vec3 {
        val data = getData(entity)

        if (data != null && entity.isFallFlying) {
            val forward = data.resolvedForward
            val horizontalSpeed = hypot(forward.x, forward.z) * 20.0
            val verticalSpeed = abs(forward.y) * 20.0

            if (horizontalSpeed <= 5.0 && verticalSpeed <= 5.0) {
                return pos
            }

            return pos.add(forward.multiply(ticks.toDouble(), ticks.toDouble(), ticks.toDouble()))
        }

        return predictElytraPhysics(entity, pos, ticks)
    }

    @Suppress("ReturnCount")
    fun predict(entity: LivingEntity, ticks: Int, extraForward: Float, isMeFlying: Boolean): Vec3 {
        val data = getData(entity)
        val pos = Vec3(entity.x, entity.y + entity.eyeHeight / 2.0f.toDouble(), entity.z)

        if (data == null) {
            return predictElytraPhysics(entity, pos, ticks)
        }

        val forward = data.resolvedForward
        val speed = data.lastSpeed
        val isHighSpeed = data.isSpeedChanged()

        if (entity.isFallFlying) {
            val horizontalSpeed = hypot(forward.x, forward.z) * 20.0
            val verticalSpeed = abs(forward.y) * 20.0

            if (horizontalSpeed <= 5.0 && verticalSpeed <= 5.0) {
                return pos
            }

            val shouldPredict = isMeFlying && isHighSpeed
            val predictMultiplier = if (shouldPredict) {
                ticks + 2.0f + extraForward
            } else {
                ticks.toFloat()
            }

            val linearPredict = pos.add(
                forward.multiply(
                    predictMultiplier.toDouble(),
                    predictMultiplier.toDouble(),
                    predictMultiplier.toDouble()
                )
            )

            return if (shouldPredict) {
                val arcOffset = Vec3(
                    -forward.z * 0.5 * predictMultiplier,
                    forward.y * 0.3,
                    forward.x * 0.5 * predictMultiplier
                )
                linearPredict.add(arcOffset)
            } else {
                linearPredict
            }
        }

        return predictElytraPhysics(entity, pos, ticks)
    }

    fun predictElytraPhysics(entity: LivingEntity, pos: Vec3, ticks: Int): Vec3 {
        val velocity = entity.deltaMovement

        if (!entity.isFallFlying) {
            return pos.add(velocity.multiply(ticks.toDouble(), ticks.toDouble(), ticks.toDouble()))
        }

        val horizontalDelta = hypot(entity.x - entity.xo, entity.z - entity.zo) * 20.0
        val verticalDelta = abs(entity.y - entity.yo) * 20.0

        if (horizontalDelta <= 5.0 && verticalDelta <= 5.0) {
            return pos
        }

        var resultPos = pos
        var resultVel = velocity

        for (i in 0 until ticks) {
            val rotation = entity.lookAngle
            val pitchRad = Math.toRadians(entity.xRot.toDouble()).toFloat()
            val horizontalSpeed = kotlin.math.sqrt(resultVel.x * resultVel.x + resultVel.z * resultVel.z)
            val velocityLength = resultVel.length()
            var cos = kotlin.math.cos(pitchRad.toDouble()).toFloat()
            cos = (cos * cos * kotlin.math.min(1.0, rotation.length() / 0.4)).toFloat()

            resultVel = resultVel.add(0.0, -0.08 * (-1.0 + cos * 0.75), 0.0)

            if (resultVel.y < 0.0 && horizontalSpeed > 0.0) {
                val lift = resultVel.y * -0.1 * cos
                resultVel = resultVel.add(
                    rotation.x * lift / horizontalSpeed,
                    lift,
                    rotation.z * lift / horizontalSpeed
                )
            }

            if (pitchRad < 0.0f && horizontalSpeed > 0.0) {
                val lift = velocityLength * (-kotlin.math.sin(pitchRad.toDouble())) * 0.04
                resultVel = resultVel.add(
                    -rotation.x * lift / horizontalSpeed,
                    lift * 3.2,
                    -rotation.z * lift / horizontalSpeed
                )
            }

            if (horizontalSpeed > 0.0) {
                resultVel = resultVel.add(
                    (rotation.x / horizontalSpeed * velocityLength - resultVel.x) * 0.1,
                    0.0,
                    (rotation.z / horizontalSpeed * velocityLength - resultVel.z) * 0.1
                )
            }

            resultVel = resultVel.multiply(0.99, 0.98, 0.99)
            resultPos = resultPos.add(resultVel)
        }

        return resultPos
    }

    fun bypassElytraHacking(target: LivingEntity, forwardTicks: Float): Vec3 {
        val look = target.lookAngle
        val rotation = target.lookAngle
        val deltaToPlayer = target.position().add(0.0, target.bbHeight * 0.6, 0.0).subtract(player.eyePosition)
        val blendedDirection = look.add(rotation.subtract(look).scale(look.length()))
        return deltaToPlayer.add(blendedDirection.normalize().scale(forwardTicks.toDouble()))
    }

    fun cleanup() {
        val now = System.currentTimeMillis()
        positionCache.entries.removeIf { now - it.value.lastUpdate > 10000L }
    }

    fun clear() {
        positionCache.clear()
    }
}
