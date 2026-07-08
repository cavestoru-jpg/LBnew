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
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.config.types.group.Mode
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.EventState
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.PlayerNetworkMovementTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.getMovementDirectionOfInput
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FIRST_PRIORITY
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.movement.getDirectionalInputForDegrees
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments

/**
 * KnockbackDisplace module
 *
 * Delays knockback hits by one tick to redirect knockback using a silent rotation.
 * Ported from Echo client.
 */
@Suppress("detekt:TooManyFunctions")
object ModuleKnockbackDisplace : ClientModule("KnockbackDisplace", ModuleCategories.COMBAT) {

    private const val ATTACK_TIMEOUT_TICKS = 1

    private val supportKnockbackEnchant by boolean("KnockbackEnchant", true)

    private val direction = modes(this, "Direction", Back, arrayOf(Left, Right, Back))
    private val yawOffset by float("YawOffset", 90.0f, 0.0f..180.0f)

    private val triggerMode by enumChoice("Trigger", TriggerMode.KILL_AURA, TriggerMode.entries.toSet())

    private var hadSilentRotation = false
    private var waitingForSpoofedMovement = false
    private var readyToReplayAttack = false
    private var releasingSpoofRotation = false
    private var replayingAttack = false

    private var pendingTargetId = -1
    private var timeoutTicks = 0

    private var queuedYaw = 0.0f
    private var queuedPitch = 0.0f
    private var previousServerYaw = 0.0f
    private var previousServerPitch = 0.0f

    override fun onDisabled() {
        resetState()
    }

    override val tag: String?
        get() = direction.activeMode.tagName

    /**
     * Echo's EventStartAttack. We intercept the attack intent, cancel it, and replay it one tick
     * later with a spoofed rotation so the knockback vector points the desired direction.
     *
     * Runs at the highest priority so KillAura and other combat modules see the cancelled event
     * and do not send their own attack packet before we have spoofed the movement.
     */
    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = FIRST_PRIORITY) { event ->
        if (!shouldStageAttack(event)) {
            return@handler
        }

        val player = player ?: return@handler
        val target = event.entity

        // Use the camera yaw as the base for the spoofed displacement. KillAura may have set a
        // silent rotation, but the camera still points where the player is looking.
        queuedYaw = getQueuedYaw(player.yRot)
        queuedPitch = player.xRot
        pendingTargetId = target.id
        timeoutTicks = ATTACK_TIMEOUT_TICKS

        hadSilentRotation = RotationManager.currentRotation != null

        val serverRotation = RotationManager.serverRotation
        previousServerYaw = serverRotation.yaw
        previousServerPitch = serverRotation.pitch

        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = Rotation(queuedYaw, queuedPitch),
                entity = target,
                ticksUntilReset = 1,
                resetThreshold = 1.0f,
                considerInventory = false,
                movementCorrection = MovementCorrection.SILENT
            ),
            Priority.IMPORTANT_FOR_USAGE_2,
            this
        )

        waitingForSpoofedMovement = true
        readyToReplayAttack = false
        replayingAttack = false

        event.cancelEvent()
    }

    /**
     * Keep the silent rotation active during the movement packet we are spoofing.
     * Echo's EventMove.Pre sets yaw/pitch on the move packet; LiquidBounce uses RotationManager.
     */
    @Suppress("unused")
    private val movementTickHandler = handler<PlayerNetworkMovementTickEvent>(priority = 1001) { event ->
        if (event.state != EventState.PRE) return@handler
        if (!waitingForSpoofedMovement && !releasingSpoofRotation) return@handler

        RotationManager.currentRotation = Rotation(queuedYaw, queuedPitch, isNormalized = true)
    }

    /**
     * Apply movement correction (movefix) during the spoofed rotation window.
     *
     * The server sees [queuedYaw] as the look direction for the current tick, but the client camera
     * is still facing the real yaw. We remap the player's input so that the physical movement vector
     * (which is calculated from the spoofed yaw) points in the same world direction as the player
     * intended with the real camera.
     */
    @Suppress("unused")
    private val movementInputHandler = handler<MovementInputEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (!waitingForSpoofedMovement && !releasingSpoofRotation) return@handler

        val player = player ?: return@handler
        val input = event.directionalInput
        if (!input.isMoving) return@handler

        val intendedWorldYaw = getMovementDirectionOfInput(player.yRot, input)
        val relativeToSpoofed = Mth.wrapDegrees(intendedWorldYaw - queuedYaw)

        event.directionalInput = getDirectionalInputForDegrees(
            DirectionalInput.NONE,
            relativeToSpoofed,
            deadAngle = 0.0f
        )
    }

    /**
     * Echo's EventMove.Post. After the spoofed movement packet was sent, mark the staged attack
     * as ready to replay on the next input tick.
     */
    @Suppress("unused")
    private val movePostHandler = handler<PlayerNetworkMovementTickEvent>(priority = -1001) { event ->
        if (event.state != EventState.POST) return@handler

        if (waitingForSpoofedMovement) {
            waitingForSpoofedMovement = false
            readyToReplayAttack = true
            return@handler
        }

        if (!releasingSpoofRotation) return@handler

        finishRelease()
    }

    /**
     * Echo's EventHandleInput.Early. Replay the delayed attack now that the spoofed rotation is on
     * the server and the movement packet for that tick has already been sent.
     */
    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = 1001) { _ ->
        if (!readyToReplayAttack) return@handler

        timeoutTicks--
        if (timeoutTicks < 0) {
            resetState()
            return@handler
        }

        val target = getPendingTarget() ?: run {
            resetState()
            return@handler
        }

        if (!canReplayAttack(target)) {
            resetState()
            return@handler
        }

        readyToReplayAttack = false
        replayingAttack = true

        mc.gameMode?.attack(player, target)
        if (player?.isSpectator != true) {
            player?.swing(InteractionHand.MAIN_HAND)
        }

        // Release the spoofed rotation now that the attack has been replayed.
        if (hadSilentRotation) {
            restorePreviousSilentRotation()
        } else {
            beginReleaseToPlayerRotation()
        }
    }

    @Suppress("ReturnCount")
    private fun shouldStageAttack(event: AttackEntityEvent): Boolean {
        val player = player ?: return false
        val target = event.entity

        if (event.isCancelled) return false
        if (waitingForSpoofedMovement) return false
        if (readyToReplayAttack) return false
        if (releasingSpoofRotation) return false
        if (replayingAttack) return false
        if (target !is LivingEntity) return false
        if (!target.shouldBeAttacked()) return false
        if (player.getAttackStrengthScale(0.5f) <= 0.9f) return false
        if (target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) >= 1.0) return false
        if (target.isBlocking) return false
        if (!hasExtraKnockback()) return false
        if (!canReplayAttack(target)) return false
        if (!isTriggerMet()) return false

        return true
    }

    private fun isTriggerMet(): Boolean {
        return when (triggerMode) {
            TriggerMode.ALWAYS -> true
            TriggerMode.ONLY_SPRINT -> player?.isSprinting == true
            TriggerMode.ONLY_WTAP -> !ModuleKillAura.running
            TriggerMode.KILL_AURA -> ModuleKillAura.running
        }
    }

    private fun isPendingTarget(entity: Entity?): Boolean {
        if (entity == null) return false
        return entity.id == pendingTargetId
    }

    private fun getPendingTarget(): Entity? {
        val level = mc.level ?: return null
        return level.getEntity(pendingTargetId)
    }

    private fun canReplayAttack(target: Entity?): Boolean {
        val player = player ?: return false
        val level = mc.level ?: return false
        val livingTarget = target as? LivingEntity ?: return false
        if (mc.gameMode == null) return false
        if (!livingTarget.shouldBeAttacked()) return false

        val weapon = player.getItemInHand(InteractionHand.MAIN_HAND)
        if (weapon.isEmpty) return false
        if (player.isHandsBusy) return false
        if (player.cannotAttackWithItem(weapon, 0)) return false

        return player.distanceToSqr(livingTarget) <= 9.0
    }

    private fun hasExtraKnockback(): Boolean {
        val player = player ?: return false
        if (player.isSprinting) return true

        if (!supportKnockbackEnchant) return false

        val weapon = player.getItemInHand(InteractionHand.MAIN_HAND)
        val registry = mc.level?.registryAccess() ?: return false
        val knockbackHolder = registry.get(Enchantments.KNOCKBACK).orElse(null) ?: return false

        return EnchantmentHelper.getItemEnchantmentLevel(knockbackHolder, weapon) > 0
    }

    private fun getQueuedYaw(baseYaw: Float): Float = when (direction.activeMode) {
        Left -> Mth.wrapDegrees(baseYaw - yawOffset)
        Right -> Mth.wrapDegrees(baseYaw + yawOffset)
        else -> Mth.wrapDegrees(baseYaw + 180.0f)
    }

    private fun restorePreviousSilentRotation() {
        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = Rotation(previousServerYaw, previousServerPitch),
                ticksUntilReset = 1,
                resetThreshold = 1.0f,
                considerInventory = false,
                movementCorrection = MovementCorrection.SILENT
            ),
            Priority.IMPORTANT_FOR_USAGE_2,
            this
        )
        clearState()
    }

    private fun beginReleaseToPlayerRotation() {
        val player = player
        if (player == null) {
            RotationManager.currentRotation = null
            clearState()
            return
        }

        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = Rotation(player.yRot, player.xRot),
                ticksUntilReset = 1,
                resetThreshold = 1.0f,
                considerInventory = false,
                movementCorrection = MovementCorrection.SILENT
            ),
            Priority.IMPORTANT_FOR_USAGE_2,
            this
        )
        releasingSpoofRotation = true
        waitingForSpoofedMovement = false
        readyToReplayAttack = false
        replayingAttack = false
        pendingTargetId = -1
        timeoutTicks = 0
    }

    private fun finishRelease() {
        RotationManager.currentRotation = null
        clearState()
    }

    private fun resetState() {
        if (player != null) {
            if (hadSilentRotation) {
                restorePreviousSilentRotation()
            } else {
                RotationManager.currentRotation = null
            }
        } else {
            RotationManager.currentRotation = null
        }

        clearState()
    }

    private fun clearState() {
        hadSilentRotation = false
        waitingForSpoofedMovement = false
        readyToReplayAttack = false
        releasingSpoofRotation = false
        replayingAttack = false
        pendingTargetId = -1
        timeoutTicks = 0
    }

    object Left : DisplaceDirection("Left") {
        override val tagName: String
            get() = if (yawOffset > 0.0f) "Left ${yawOffset.toInt()}" else "Left"
    }

    object Right : DisplaceDirection("Right") {
        override val tagName: String
            get() = if (yawOffset > 0.0f) "Right ${yawOffset.toInt()}" else "Right"
    }

    object Back : DisplaceDirection("Back") {
        override val tagName: String
            get() = "Back"
    }

    abstract class DisplaceDirection(name: String) : Mode(name) {
        abstract val tagName: String
        override val parent: ModeValueGroup<*>
            get() = direction
    }

    @Suppress("unused")
    enum class TriggerMode(override val tag: String) : Tagged {
        ALWAYS("Always"),
        ONLY_SPRINT("OnlySprint"),
        ONLY_WTAP("OnlyWtap"),
        KILL_AURA("KillAura")
    }

}
