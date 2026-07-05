/*
 * Elytra Arc Chase - Advanced pursuit logic with arc trajectory
 * Prevents negative distance when target moves away by calculating
 * an intercept arc that accounts for target velocity and player position.
 */
package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.utils.client.player
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Calculates arc-based chase position that accounts for target movement
 * and prevents negative distance scenarios.
 */
internal object ElytraArcChase : ToggleableValueGroup(ElytraRotationProcessor, "ArcChase", true) {

    private val arcRadius by float("ArcRadius", 4.0f, 2.0f..10.0f, "blocks")
    private val interceptAggressiveness by float("InterceptAggressiveness", 0.7f, 0.0f..1.0f)
    private val predictTicks by int("PredictTicks", 8, 1..20)
    private val minApproachAngle by float("MinApproachAngle", 30.0f, 0.0f..90.0f, "degrees")
    private val maxApproachAngle by float("MaxApproachAngle", 120.0f, 60.0f..180.0f, "degrees")
    private val verticalBias by float("VerticalBias", 0.3f, -1.0f..1.0f)

    /**
     * Calculates the optimal arc intercept point for chasing a target.
     * This prevents negative distance by calculating where the target WILL BE
     * and placing the player on an arc that intercepts the target's path.
     */
    fun calculateArcIntercept(target: LivingEntity?): Vec3? {
        if (target == null || !target.isAlive) {
            return null
        }

        val playerPos = player.eyePosition
        val targetPos = target.eyePosition
        val targetVel = target.deltaMovement

        // Predict where target will be in N ticks
        val predictedTargetPos = targetPos.add(
            targetVel.multiply(predictTicks.toDouble(), predictTicks.toDouble(), predictTicks.toDouble())
        )

        // Vector from target to player (current)
        val toPlayer = playerPos.subtract(targetPos)
        val toPlayerHorizontal = Vec3(toPlayer.x, 0.0, toPlayer.z)
        val toPlayerDist = toPlayerHorizontal.length()

        // Vector from target to predicted position (target's direction)
        val targetDir = Vec3(targetVel.x, 0.0, targetVel.z)
        val targetSpeed = targetDir.length()

        // If target is moving away from us, we need to intercept
        val movingAway = if (toPlayerDist > 0.1 && targetSpeed > 0.01) {
            val toPlayerNorm = toPlayerHorizontal.normalize()
            val targetDirNorm = targetDir.normalize()
            val dot = toPlayerNorm.dot(targetDirNorm)
            dot > 0.3 // Target is moving roughly away from us
        } else {
            false
        }

        // Calculate the angle between player-to-target and target's velocity
        val angleToTarget = atan2(toPlayer.z, toPlayer.x)
        val angleTargetVel = atan2(targetVel.z, targetVel.x)
        var angleDiff = abs(angleToTarget - angleTargetVel)
        if (angleDiff > PI) angleDiff = 2 * PI - angleDiff

        // If target is moving away, calculate arc intercept
        return if (movingAway) {
            calculateArcInterceptPosition(
                playerPos, targetPos, predictedTargetPos, targetVel,
                toPlayerDist, angleDiff, targetSpeed
            )
        } else {
            // Target is not moving away, use standard follow with slight lead
            calculateStandardFollow(targetPos, targetVel, toPlayerDist)
        }
    }

    /**
     * Calculates an arc intercept position when target is moving away.
     * Places the player on a curved path that intercepts the target.
     */
    @Suppress("UnusedParameter")
    private fun calculateArcInterceptPosition(
        playerPos: Vec3,
        targetPos: Vec3,
        predictedTargetPos: Vec3,
        targetVel: Vec3,
        currentDistance: Double,
        angleDiff: Double,
        targetSpeed: Double
    ): Vec3 {
        val radius = arcRadius.toDouble()
        val aggressiveness = interceptAggressiveness.toDouble()

        // Calculate the ideal intercept point - ahead of target's path
        // but angled towards player
        val targetDir = Vec3(targetVel.x, 0.0, targetVel.z).normalize()

        // Perpendicular vectors for arc calculation
        val perpRight = Vec3(-targetDir.z, 0.0, targetDir.x)
        val perpLeft = Vec3(targetDir.z, 0.0, -targetDir.x)

        // Determine which side to approach from based on player position
        val toPlayer = playerPos.subtract(targetPos)
        val toPlayerHorizontal = Vec3(toPlayer.x, 0.0, toPlayer.z).normalize()

        val rightDot = perpRight.dot(toPlayerHorizontal)
        val approachSide = if (rightDot > 0) perpRight else perpLeft

        // Calculate the arc angle based on aggressiveness
        // Higher aggressiveness = sharper angle towards target's path
        val minAngleRad = Math.toRadians(minApproachAngle.toDouble())
        val maxAngleRad = Math.toRadians(maxApproachAngle.toDouble())
        val arcAngle = minAngleRad + (maxAngleRad - minAngleRad) * (1.0 - aggressiveness)

        // Calculate arc point: targetPos + targetDir * distance + approachSide * arc_offset
        val forwardDistance = radius * cos(arcAngle)
        val sideDistance = radius * sin(arcAngle)

        // Adjust forward distance based on target speed (faster targets need more lead)
        val speedFactor = (targetSpeed * 20.0).coerceIn(0.0, 3.0) // blocks per second
        val adjustedForward = forwardDistance + speedFactor * predictTicks * 0.5

        // Calculate the arc position
        val arcPos = targetPos.add(
            targetDir.multiply(adjustedForward, adjustedForward, adjustedForward)
        ).add(
            approachSide.multiply(sideDistance, sideDistance, sideDistance)
        )

        // Add vertical component - stay above or at target level based on bias
        val targetEyeY = targetPos.y
        val playerEyeY = playerPos.y
        val verticalOffset = when {
            verticalBias > 0.5 -> targetEyeY + 2.0 * verticalBias // Stay above
            verticalBias < -0.5 -> targetEyeY - 1.0 // Stay below
            else -> playerEyeY.coerceIn(targetEyeY - 1.0, targetEyeY + 3.0) // Maintain current level
        }

        return Vec3(arcPos.x, verticalOffset, arcPos.z)
    }

    /**
     * Standard follow logic for when target is not moving away.
     * Uses predictive positioning with slight lead.
     */
    @Suppress("UnusedParameter")
    private fun calculateStandardFollow(
        targetPos: Vec3,
        targetVel: Vec3,
        currentDistance: Double
    ): Vec3 {
        val radius = arcRadius.toDouble()

        // Lead the target slightly based on velocity
        val lead = targetVel.multiply(predictTicks * 0.3, predictTicks * 0.3, predictTicks * 0.3)
        val leadPos = targetPos.add(lead)

        // Position at follow distance behind the lead position
        val toPlayer = player.eyePosition.subtract(targetPos)
        val toPlayerHorizontal = Vec3(toPlayer.x, 0.0, toPlayer.z)
        val distance = toPlayerHorizontal.length().coerceAtLeast(0.1)

        // Maintain current distance but follow the lead position
        val followDir = toPlayerHorizontal.normalize()
        val followPos = leadPos.add(followDir.multiply(radius, 0.0, radius))

        // Vertical positioning
        val playerEyeY = player.eyePosition.y
        val targetEyeY = targetPos.y
        val verticalOffset = playerEyeY.coerceIn(targetEyeY - 1.0, targetEyeY + 3.0)

        return Vec3(followPos.x, verticalOffset, followPos.z)
    }

    /**
     * Calculates the optimal rotation to intercept the target on the arc.
     * Returns the rotation vector from player to the arc intercept point.
     */
    fun getArcAimVector(target: LivingEntity?): Vec3 {
        val interceptPoint = calculateArcIntercept(target) ?: return Vec3.ZERO
        return interceptPoint.subtract(player.eyePosition)
    }

    /**
     * Checks if the player is on an optimal arc trajectory.
     * Returns a score from 0.0 (bad) to 1.0 (optimal).
     */
    fun getArcQuality(target: LivingEntity?): Double {
        if (target == null) return 0.0

        val playerPos = player.eyePosition
        val targetPos = target.eyePosition
        val targetVel = target.deltaMovement

        val interceptPoint = calculateArcIntercept(target) ?: return 0.0
        val distanceToIntercept = playerPos.distanceTo(interceptPoint)
        val idealDistance = arcRadius.toDouble()

        // Score based on how close we are to the ideal intercept point
        val distanceScore = 1.0 - (abs(distanceToIntercept - idealDistance) / idealDistance).coerceIn(0.0, 1.0)

        // Score based on angle alignment
        val toIntercept = interceptPoint.subtract(playerPos).normalize()
        val playerLook = player.lookAngle
        val angleAlignment = toIntercept.dot(playerLook).coerceIn(0.0, 1.0)

        return (distanceScore * 0.6 + angleAlignment * 0.4)
    }

    /**
     * Adjusts the chase position to maintain the arc when target changes direction.
     * Call this periodically to update the arc position.
     */
    fun updateArcChase(target: LivingEntity?) {
        if (target == null || !target.isAlive) {
            return
        }

        // Update the chase position with arc logic
        val arcPos = calculateArcIntercept(target)
        if (arcPos != null) {
            // Store the arc position in ElytraChase for use by rotation processor
            ElytraChase.setArcPosition(arcPos)
        }
    }

    fun onDisable() {
        // Clear any arc-specific state if needed
    }
}
