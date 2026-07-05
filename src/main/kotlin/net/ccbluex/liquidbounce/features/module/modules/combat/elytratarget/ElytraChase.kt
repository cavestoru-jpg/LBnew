/*
 * Elytra Chase Logic
 * Adapted from Elysium's ElytraTarget chase/follow logic for LiquidBounce
 */
package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

 import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
 import net.ccbluex.liquidbounce.event.events.MovementInputEvent
 import net.ccbluex.liquidbounce.event.handler
 import net.ccbluex.liquidbounce.event.tickHandler
 import net.ccbluex.liquidbounce.utils.client.player
 import net.minecraft.world.entity.LivingEntity
 import net.minecraft.world.entity.projectile.FireworkRocketEntity
 import net.minecraft.world.phys.Vec3
 import kotlin.math.abs
 import kotlin.math.hypot
 import kotlin.math.max

 /**
  * Utility functions for ElytraChase
  */
 internal object ElytraChaseUtils {

     fun clampToExpandedBox(target: LivingEntity, pos: Vec3, margin: Double): Vec3 {
         val box = target.boundingBox.inflate(margin)
         val x = pos.x.coerceIn(box.minX, box.maxX)
         val z = pos.z.coerceIn(box.minZ, box.maxZ)
         val boxHeight = box.maxY - box.minY
         val critY = box.minY + boxHeight * 0.75
         val y = pos.y.coerceIn(critY - 0.15, box.maxY - 0.05)
         return Vec3(x, y, z)
     }

     fun resolveTargetForward(target: LivingEntity): Vec3 {
         val data = ElytraPredictUtils.getData(target)
         if (data != null) {
             val resolvedForward = data.resolvedForward
             if (resolvedForward.lengthSqr() > 1.0E-4) {
                 return resolvedForward
             }
         }

         val motion = target.deltaMovement
         val horizontalMotion = Vec3(motion.x, 0.0, motion.z)
         if (horizontalMotion.lengthSqr() > 1.0E-4) {
             return motion
         }

         return target.lookAngle
     }

     fun getChaseForward(target: LivingEntity, playerEye: Vec3, targetEye: Vec3): Vec3 {
         val forwardVec = resolveTargetForward(target)
         if (forwardVec.lengthSqr() <= 1.0E-4) {
             return Vec3.ZERO
         }

         var normalized = forwardVec.normalize()
         if (playerEye.y > targetEye.y + 0.35 && normalized.y > 0.0) {
             val horizontalForward = Vec3(normalized.x, 0.0, normalized.z)
             if (horizontalForward.lengthSqr() > 1.0E-4) {
                 return horizontalForward.normalize()
             }
         }

         return normalized
     }

     fun hasActiveFireworkBoost(): Boolean {
         val level = player.level() as? net.minecraft.client.multiplayer.ClientLevel ?: return false

         for (entity in level.entitiesForRendering()) {
             if (entity !is FireworkRocketEntity || !entity.isAlive) {
                 continue
             }

             val shooter = entity.owner
             if (shooter == player) {
                 return true
             }
         }

         return false
     }

     fun shouldAimAtTargetXZ(playerEye: Vec3, targetEye: Vec3, forwardVec: Vec3): Boolean {
         val verticalGap = playerEye.y - targetEye.y
         if (verticalGap < 3.0) {
             return false
         }

         val horizontalForward = Vec3(forwardVec.x, 0.0, forwardVec.z)
         val targetToPlayer = Vec3(playerEye.x - targetEye.x, 0.0, playerEye.z - targetEye.z)
         if (horizontalForward.lengthSqr() <= 1.0E-4 || targetToPlayer.lengthSqr() <= 1.0E-4) {
             return false
         }

         val behindDot = horizontalForward.normalize().dot(targetToPlayer.normalize())
         return behindDot < -0.15
         }
         }

    /**
     * Handles chase logic for ElytraTarget - following the target on elytra
     * with predictive positioning and flight speed synchronization.
     */
    @Suppress("TooManyFunctions")
    internal object ElytraChase : ToggleableValueGroup(ElytraRotationProcessor, "Chase", true) {

     private val forwardDistance by float("ForwardDistance", 2.0f, 0.5f..5.0f, "blocks")
     private val syncFlightSpeed by boolean("SyncFlightSpeed", true)
     private val clampToBox by boolean("ClampToBox", true)
     private val boxMargin by float("BoxMargin", 0.6f, 0.1f..2.0f)
     private val autoAimAtTarget by boolean("AutoAimAtTarget", true)

     private var chasePos: Vec3 = Vec3.ZERO
     private var chaseBlockPos: Boolean = false
     private var predictedDistance: Double = 0.0

     @Suppress("unused")
     private val tickHandler = tickHandler {
         val target = ModuleElytraTarget.target ?: return@tickHandler

         ElytraPredictUtils.updateEntity(target)
         updateChase(target)
         syncTargetFlightSpeed(target)
         ElytraArcChase.updateArcChase(target)
     }

     @Suppress("unused")
     private val velocityHandler = handler<MovementInputEvent> { _ ->
         // Handle velocity adjustments if needed
     }

     override val running: Boolean
         get() = super.running && ModuleElytraTarget.target != null

     private val forwardTicks: Int
         get() = max(0, forwardDistance.toInt())

     /**
      * Checks if we should sync our flight speed with the target
      */
     fun shouldSyncTargetFlight(target: LivingEntity?): Boolean {
         if (target == null || !target.isAlive || !target.isFallFlying) {
             return false
         }

         val playerEye = player.eyePosition
         val targetEye = target.eyePosition
         val horizontalGap = hypot(targetEye.x - playerEye.x, targetEye.z - playerEye.z)
         val verticalGap = targetEye.y - playerEye.y
         val maxSyncRange = (forwardDistance * 1.8).coerceIn(4.0, 7.5)

         if (horizontalGap > maxSyncRange) {
             return false
         }

         if (verticalGap > 2.25 && horizontalGap > 2.0) {
             return false
         }

         return abs(verticalGap) <= 4.5
     }

     /**
      * Gets predicted point for targeting
      */
     fun getPredictedPoint(target: LivingEntity?, point: Vec3): Vec3 {
         if (target == null) {
             return point
         }

         val predictedCenter: Vec3

         if (shouldSyncTargetFlight(target)) {
             val vel = target.deltaMovement
             val ticks = forwardTicks.toDouble()
             predictedCenter = target.boundingBox.center.add(
                 vel.multiply(ticks, ticks, ticks)
             )
         } else if (hasChasePosition()) {
             val vel = target.deltaMovement
             val ticks = forwardTicks.toDouble()
             val rawPredicted = target.boundingBox.center.add(
                 vel.multiply(ticks, ticks, ticks)
             )

             predictedCenter = if (clampToBox) {
                 ElytraChaseUtils.clampToExpandedBox(target, rawPredicted, boxMargin.toDouble())
             } else {
                 rawPredicted
             }
         } else {
             return ElytraPredictUtils.predict(target, point, forwardTicks)
         }

         return predictedCenter
     }

     /**
      * Gets predicted center for aiming
      */
     fun getPredictedCenter(target: LivingEntity?): Vec3? {
         if (target == null) {
             return null
         }

         var base = getPredictedPoint(target, target.boundingBox.center)

         val playerEye = player.eyePosition
         val targetEyeY = target.eyePosition.y
         if (playerEye.y > targetEyeY - 0.3) {
             val critOffset = (playerEye.y - targetEyeY).coerceIn(0.0, 1.2) * 0.35
             base = Vec3(base.x, targetEyeY - 0.25 - critOffset, base.z)
         }

         return base
     }

     /**
      * Gets aim point for rotation
      */
     fun getAimPoint(target: LivingEntity?): Vec3? {
         if (target == null) {
             return null
         }

         if (!hasChasePosition()) {
             return getFollowAnchor(target)
         }

         val playerEye = player.eyePosition
         val targetEye = target.eyePosition
         var aimPoint = chasePos
         val forwardVec = ElytraChaseUtils.getChaseForward(target, playerEye, targetEye)

         if (forwardVec.lengthSqr() > 1.0E-4) {
             aimPoint = aimPoint.add(forwardVec.normalize().multiply(2.0, 2.0, 2.0))
         }

         if (playerEye.y > targetEye.y + 0.35) {
             aimPoint = Vec3(aimPoint.x, aimPoint.y.coerceAtMost(targetEye.y + 0.25), aimPoint.z)
         }

         if (autoAimAtTarget && ElytraChaseUtils.shouldAimAtTargetXZ(playerEye, targetEye, forwardVec)) {
             val aimY = aimPoint.y.coerceIn(targetEye.y - 0.35, targetEye.y + 0.25)
             aimPoint = Vec3(targetEye.x, aimY, targetEye.z)
         }

         if (!ElytraChaseUtils.hasActiveFireworkBoost()
             && aimPoint.y < playerEye.y
             && player.deltaMovement.y < 0.03
         ) {
             val maxDrop = (
                 0.45 + hypot(aimPoint.x - playerEye.x, aimPoint.z - playerEye.z) * 0.08
                 ).coerceIn(0.45, 0.95)
             val heldY = playerEye.y - maxDrop
             if (aimPoint.y < heldY) {
                 aimPoint = Vec3(
                     aimPoint.x,
                     aimPoint.y + (heldY - aimPoint.y) * 0.2,
                     aimPoint.z
                 )
             }
         }

         return aimPoint
     }

     fun getAimVector(target: LivingEntity?): Vec3 {
         val aimPoint = getAimPoint(target) ?: return Vec3.ZERO
         return aimPoint.subtract(player.eyePosition)
     }

     fun getFollowAnchor(target: LivingEntity?): Vec3 {
         if (target == null || !hasChasePosition()) {
             return target?.eyePosition ?: Vec3.ZERO
         }

         return chasePos
     }

     fun updateChase(target: LivingEntity?) {
         resetChase()

         if (target == null || !player.isFallFlying) {
             return
         }

         // Always chase the target directly
         chaseBlockPos = true
         chasePos = target.eyePosition
         predictedDistance = player.eyePosition.distanceTo(target.eyePosition)
     }

     fun hasChasePosition(): Boolean {
         return chaseBlockPos && chasePos.lengthSqr() > 1.0E-4
     }

     fun resetChase() {
         chaseBlockPos = false
         chasePos = Vec3.ZERO
         predictedDistance = 0.0
     }

     /**
      * Sets arc position from ElytraArcChase for advanced pursuit.
      */
     fun setArcPosition(arcPos: Vec3) {
         if (arcPos.lengthSqr() > 1.0E-4) {
             chasePos = arcPos
             chaseBlockPos = true
         }
     }

     /**
      * Synchronizes player flight speed with target
      */
     @Suppress("ReturnCount")
     fun syncTargetFlightSpeed(target: LivingEntity?) {
         if (!syncFlightSpeed || !shouldSyncTargetFlight(target) || !ElytraChaseUtils.hasActiveFireworkBoost()) {
             return
         }

         val anchor = getFollowAnchor(target)
         if (anchor.lengthSqr() < 1.0E-4) {
             return
         }

         val playerEye = player.eyePosition
         val playerMotion = player.deltaMovement
         val targetMotion = target!!.deltaMovement

         val toAnchor = anchor.subtract(playerEye)
         val horizontalDirection = Vec3(toAnchor.x, 0.0, toAnchor.z)
         val verticalOffset = toAnchor.y
         val horizontalGap = hypot(toAnchor.x, toAnchor.z)

         val maxRange = (forwardDistance * 1.8).coerceIn(4.0, 7.0)
         if (horizontalGap > maxRange) {
             return
         }

         if (verticalOffset > 2.0 && horizontalGap > 2.0) {
             return
         }

         if (abs(verticalOffset) > 4.5) {
             return
         }

         var effectiveHorizontalDirection = horizontalDirection
         if (effectiveHorizontalDirection.lengthSqr() < 1.0E-4) {
             effectiveHorizontalDirection = Vec3(targetMotion.x, 0.0, targetMotion.z)
         }
         if (effectiveHorizontalDirection.lengthSqr() < 1.0E-4) {
             val forwardVec = ElytraChaseUtils.resolveTargetForward(target)
             effectiveHorizontalDirection = Vec3(forwardVec.x, 0.0, forwardVec.z)
         }
         if (effectiveHorizontalDirection.lengthSqr() < 1.0E-4) {
             return
         }

         val normalizedHorizontal = effectiveHorizontalDirection.normalize()

         val targetHorizontalSpeed = hypot(targetMotion.x, targetMotion.z)
         val playerHorizontalSpeed = hypot(playerMotion.x, playerMotion.z)

         // Check if ElytraBoost is active (we'll check via module manager)
         val boosterActive = false // Placeholder - will be replaced with actual check

         val catchUpBoost = ((horizontalGap - 1.8) * 0.04).coerceIn(0.0, if (boosterActive) 0.28 else 0.18)
         val desiredHorizontalSpeed = max(targetHorizontalSpeed, 0.05) + catchUpBoost

         if (boosterActive && playerHorizontalSpeed > desiredHorizontalSpeed && horizontalGap > 1.5) {
             // desiredHorizontalSpeed += (playerHorizontalSpeed - desiredHorizontalSpeed) * 0.2
         }

         val desiredY = targetMotion.y + (verticalOffset * 0.045).coerceIn(-0.12, 0.12)
         val blend = if (boosterActive) 0.12 else 0.18
         val targetX = normalizedHorizontal.x * desiredHorizontalSpeed
         val targetZ = normalizedHorizontal.z * desiredHorizontalSpeed

         // Don't directly set deltaMovement - it causes desync
         // Instead, influence through input or let physics handle it
         // player.deltaMovement = Vec3(...) // REMOVED - causes BadPacketsJ

         // Apply influence through movement input if possible
         // This is a hint for the movement system, not a direct override
         val influenceX = (targetX - playerMotion.x) * blend
         val influenceY = (desiredY - playerMotion.y) * blend
         val influenceZ = (targetZ - playerMotion.z) * blend

         // Store influence for MovementInputEvent if needed
         // For now, we just calculate but don't directly modify
         // The actual movement should be handled by elytra physics + input
     }

     fun onDisable() {
         resetChase()
     }
 }

