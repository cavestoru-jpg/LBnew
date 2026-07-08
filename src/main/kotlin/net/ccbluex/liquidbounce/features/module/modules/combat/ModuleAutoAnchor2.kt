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

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.InputHandleEvent
import net.ccbluex.liquidbounce.event.events.KeyEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.block.isCharged
import net.ccbluex.liquidbounce.utils.client.interaction
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.combat.autoanchor.AnchorAimSearch
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findClosestSlot
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.ccbluex.liquidbounce.utils.input.isPressed
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * AutoAnchor2 module — Echo AutoAnchor port.
 *
 * Combines Echo's charge/detonation sequence with LiquidBounce's placement and
 * rotation abstractions. Unlike the legacy [ModuleAutoAnchor], this module can
 * optionally place the respawn anchor itself, place a safety block between the
 * player and anchor, and fully rotate to the anchor aim point.
 *
 * Echo-style features kept:
 *   - Activate key / hold mode (same-use-key support via the regular bind system)
 *   - Auto placement with exposure-aware scoring near the closest target
 *   - Safety block placement before charging (optional)
 *   - Charge count / charge delay / explode delay
 *   - Silent / non-silent auto-aim to the anchor aim point
 */
@Suppress("MagicNumber", "LargeClass", "TooManyFunctions", "CognitiveComplexMethod", "ReturnCount", "LoopWithTooManyJumpStatements", "MaxLineLength", "UnusedParameter")
object ModuleAutoAnchor2 : ClientModule("AutoAnchor2", ModuleCategories.COMBAT) {

    private enum class Mode(override val tag: String) : Tagged {
        CLICK("Click"),
        HOLD("Hold")
    }

    private val mode by enumChoice("Mode", Mode.CLICK, Mode.entries.toSet())
    private val activateKey by key("ActivateKey", InputConstants.UNKNOWN)
    private val repeat by boolean("Repeat", true)
    private val autoAim by boolean("AutoAim", true)
    private val silentAim by boolean("SilentAim", false)
    private val aimSpeed by int("AimSpeed", 120, 0..600)
    private val renderPosition by boolean("RenderPosition", true)
    private val fillColor by color("FillColor", Color4b(255, 120, 0, 96))
    private val outlineColor by color("OutlineColor", Color4b(255, 255, 255, 96))
    private val canPlaceLegit by boolean("CanPlaceLegit", true)
    private val safeAnchor by boolean("SafeAnchor", false)
    private val safetyTimeout by intRange("SafetyTimeout", 0..2000, 0..2000, "ms")
    private val minDamage by float("MinDamage", 6.0f, 0.0f..20.0f)
    private val charges by intRange("Charges", 1..4, 1..4, " charges")
    private val chargeDelay by intRange("ChargeDelay", 1..1, 0..20, " ticks")
    private val explodeSlot by int("ExplodeSlot", 1, 1..9)
    private val explodeDelay by intRange("ExplodeDelay", 1..1, 0..20, " ticks")
    private val range by float("Range", 4.0f, 1.0f..6.0f)
    private val wallsRange by float("WallsRange", 3.0f, 0.0f..6.0f)
    private val actionRate by int("ActionRate", 4, 1..20)
    private val noSelfDamage by boolean("NoSelfDamage", true)
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..36.0f)

    private val rotations = tree(RotationsValueGroup(this))

    private enum class AnchorStep { PLACE_SAFETY, CHARGE, EXPLODE }

    private const val VANILLA_PLACE_COOLDOWN_TICKS = 4
    private const val MAX_ANCHOR_CHARGES = 4
    private const val ROTATION_SETTLE_THRESHOLD = 1.7f

    private var placeCooldown = 0
    private var anchorStep: AnchorStep? = null
    private var activeAnchorPos: BlockPos? = null
    private var remainingCharges = 0
    private var nextAnchorActionTick = 0
    private var cachedAnchorAim: Vec3? = null
    private var safetyStepStartMillis = 0L
    private var clickQueued = false
    private var holdCycleCompleted = false
    private var wasAiming = false
    private var keyWasDown = false

    private var currentTarget: LivingEntity? = null
    private var renderAnchor: BlockPos? = null
    private var renderBase: BlockPos? = null

    private var actionsThisWindow = 0
    private var windowStart = 0L
    private var lastActionTick = 0

    override fun onEnabled() {
        placeCooldown = 0
        resetAnchorSequence()
        clickQueued = false
        holdCycleCompleted = false
        wasAiming = false
        currentTarget = null
        renderAnchor = null
        renderBase = null
        actionsThisWindow = 0
        windowStart = 0L
        lastActionTick = 0
        super.onEnabled()
    }

    override fun onDisabled() {
        resetAnchorSequence()
        clickQueued = false
        holdCycleCompleted = false
        wasAiming = false
        currentTarget = null
        renderAnchor = null
        renderBase = null
        actionsThisWindow = 0
        disengageRotations()
    }

    private val tickHandler = handler<GameTickEvent> {
        if (placeCooldown > 0) placeCooldown--

        val now = System.currentTimeMillis()
        if (now - windowStart >= 1000L) {
            actionsThisWindow = 0
            windowStart = now
        }
        if (actionsThisWindow >= actionRate || player.tickCount == lastActionTick) {
            return@handler
        }

        val target = findTarget(range) ?: run {
            currentTarget = null
            resetAnchorSequence()
            return@handler
        }
        currentTarget = target

        val keyDown = isActivateKeyDown

        if (mode == Mode.HOLD) {
            if (!keyDown) {
                keyWasDown = false
                resetAnchorSequence()
                return@handler
            }
            if (!repeat && holdCycleCompleted && !isAnchorSequenceActive()) {
                return@handler
            }
        } else {
            // CLICK
            if (!clickQueued && !isAnchorSequenceActive()) {
                return@handler
            }
            if (!keyDown && clickQueued) {
                clickQueued = false
            }
        }

        if (isAnchorSequenceActive()) {
            continueAnchorSequence()
            return@handler
        }

        runFreshAnchorPlacement()
    }

    @Suppress("unused")
    private val inputHandler = handler<InputHandleEvent> {
        val keyDown = isActivateKeyDown

        if (mode == Mode.HOLD) {
            keyWasDown = keyDown
            return@handler
        }

        // CLICK
        if (keyDown && !keyWasDown) {
            clickQueued = true
        }
        keyWasDown = keyDown
    }

    private val isActivateKeyDown: Boolean
        get() {
            val useKey = mc.options.keyUse.key
            if (activateKey == useKey) {
                return mc.options.keyUse.isDown
            }

            return when (activateKey) {
                useKey -> false
                else -> activateKey.isPressed
            }
        }

    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!renderPosition) return@handler

        renderEnvironmentForWorld(event.matrixStack) {
            renderAnchor?.let { pos ->
                val color = if (isChargedAnchor(pos)) Color4b(0, 255, 0, 96) else fillColor
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), color, outlineColor)
                }
            }
            renderBase?.let { pos ->
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), Color4b(0, 165, 255, 64), outlineColor)
                }
            }
        }
    }

    private fun runFreshAnchorPlacement() {
        val partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)
        val bestHit = findBestPlacementHit(partialTick)

        if (bestHit == null) {
            clickQueued = false
            return
        }

        val anchorSlot = findHotbarSlot(Items.RESPAWN_ANCHOR) ?: run {
            clickQueued = false
            return
        }

        if (placeCooldown > 0) return
        if (anchorSlot.itemStack.item != Items.RESPAWN_ANCHOR) return

        if (autoAim) {
            val aimPoint = bestHit.hitResult.location
            if (!isRotationSettled(aimPoint)) {
                setRotation(aimPoint)
                return
            }
        }

        if (canPlaceLegit && !isReadyToPlace(bestHit, partialTick)) return

        placeAnchor(bestHit, anchorSlot)
    }

    private fun placeAnchor(placement: PlacementHit, anchorSlot: HotbarItemSlot) {
        val hit = placement.hitResult
        if (!clickBlock(hit, anchorSlot)) return
        placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
        beginAnchorSequence(placement.placementPos, rollChargeCount())
    }

    private fun beginAnchorSequence(anchorPos: BlockPos, chargeCount: Int) {
        activeAnchorPos = anchorPos
        remainingCharges = (chargeCount - getAnchorCharge(anchorPos)).coerceAtLeast(0)
        anchorStep = if (safeAnchor) AnchorStep.PLACE_SAFETY else AnchorStep.CHARGE
        nextAnchorActionTick = player.tickCount + if (anchorStep == AnchorStep.CHARGE) rollTickDelay(chargeDelay) else 0
        cachedAnchorAim = AnchorAimSearch.findClearAimPoint(anchorPos, partialTick())
        safetyStepStartMillis = System.currentTimeMillis()
        renderAnchor = anchorPos
    }

    private fun continueAnchorSequence() {
        val pos = activeAnchorPos ?: run { finishAnchorSequence(); return }
        if (!isRespawnAnchor(pos) || !isAnchorWithinInteractionRange(pos)) {
            finishAnchorSequence()
            return
        }
        if (player.tickCount < nextAnchorActionTick) return

        when (anchorStep) {
            AnchorStep.PLACE_SAFETY -> placeSafetyBlock()
            AnchorStep.CHARGE -> chargeActiveAnchor()
            AnchorStep.EXPLODE -> explodeActiveAnchor()
            null -> {}
        }
    }

    private fun placeSafetyBlock() {
        val ranked = rankedSafetyCandidates()

        if (!shouldPlaceSafety(ranked)) {
            advanceToChargeStep()
            return
        }

        val timeoutMs = safetyTimeout.random()
        if (timeoutMs > 0 && System.currentTimeMillis() - safetyStepStartMillis >= timeoutMs) {
            advanceToChargeStep()
            return
        }

        val placement = pickSafetyPlacement(ranked) ?: return
        if (autoAim) {
            val aimPoint = placement.hitResult.location
            if (!isRotationSettled(aimPoint)) {
                setRotation(aimPoint)
                return
            }
        }
        if (canPlaceLegit && !isReadyToPlace(placement, partialTick())) return

        val safetySlot = findSafetyBlockSlot() ?: run { advanceToChargeStep(); return }
        if (clickBlock(placement.hitResult, safetySlot)) {
            placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
            advanceToChargeStep()
        }
    }

    private fun shouldPlaceSafety(ranked: List<BlockPos>): Boolean {
        if (!safeAnchor) return false
        val pos = activeAnchorPos ?: return false
        if (minDamage > 0.0f) {
            val selfDamage = calculateDamage(Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), player)
            if (selfDamage < minDamage) return false
        }
        val ideal = ranked.firstOrNull() ?: return false
        return world.getBlockState(ideal).isAir
    }

    private fun rankedSafetyCandidates(): List<BlockPos> {
        val result = ArrayList<BlockPos>(8)
        val anchorPos = activeAnchorPos ?: return result
        val feet = player.blockPosition()
        val feetCenter = Vec3.atCenterOf(feet)
        val anchorCenter = Vec3.atCenterOf(anchorPos)
        val toAnchor = anchorCenter.subtract(feetCenter)

        for (dx in -1..1) {
            for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                val pos = feet.offset(dx, 0, dz)
                val toCand = Vec3.atCenterOf(pos).subtract(feetCenter)
                if (toCand.x * toAnchor.x + toCand.z * toAnchor.z <= 0.0) continue
                result.add(pos)
            }
        }
        result.sortBy { Vec3.atCenterOf(it).distanceToSqr(anchorCenter) }
        return result
    }

    private fun pickSafetyPlacement(ranked: List<BlockPos>): PlacementHit? {
        for (pos in ranked) {
            val hit = trySafetyPlacementAt(pos) ?: continue
            return hit
        }
        return null
    }

    private fun trySafetyPlacementAt(pos: BlockPos): PlacementHit? {
        if (pos == activeAnchorPos) return null
        if (!isValidPlacement(pos)) return null
        if (!hasSupportingFace(pos)) return null
        if (collidesWithPlayer(pos)) return null
        if (hasBlockingEntity(AABB(pos))) return null

        val hit = findPlacementHit(pos, canPlaceLegit) ?: return null
        val eye = player.getEyePosition(partialTick())
        val range = player.blockInteractionRange().toDouble()
        if (eye.distanceToSqr(hit.hitResult.location) > range * range) return null
        return hit
    }

    private fun advanceToChargeStep() {
        anchorStep = AnchorStep.CHARGE
        nextAnchorActionTick = player.tickCount + rollTickDelay(chargeDelay)
    }

    private fun chargeActiveAnchor() {
        val pos = activeAnchorPos ?: return
        val currentCharge = getAnchorCharge(pos)
        if (remainingCharges <= 0 || currentCharge >= MAX_ANCHOR_CHARGES) {
            beginExplodeStepOrFinish()
            return
        }

        val glowstoneSlot = findHotbarSlot(Items.GLOWSTONE) ?: run {
            remainingCharges = 0
            beginExplodeStepOrFinish()
            return
        }

        if (glowstoneSlot.itemStack.item != Items.GLOWSTONE) return

        val hit = getReadyAnchorHit(pos) ?: return
        if (clickBlock(hit, glowstoneSlot)) {
            remainingCharges--
            if (remainingCharges <= 0) {
                anchorStep = AnchorStep.EXPLODE
                nextAnchorActionTick = player.tickCount + rollTickDelay(explodeDelay)
            } else {
                nextAnchorActionTick = player.tickCount + rollTickDelay(chargeDelay)
            }
        }
    }

    private fun beginExplodeStepOrFinish() {
        val pos = activeAnchorPos ?: return
        if (getAnchorCharge(pos) <= 0) {
            finishAnchorSequence()
            return
        }
        anchorStep = AnchorStep.EXPLODE
        nextAnchorActionTick = player.tickCount + rollTickDelay(explodeDelay)
    }

    private fun explodeActiveAnchor() {
        val pos = activeAnchorPos ?: return
        val currentCharge = getAnchorCharge(pos)
        if (currentCharge <= 0) {
            finishAnchorSequence()
            return
        }

        val targetSlot = explodeSlot - 1
        val slot = HotbarItemSlot.mainHandSlots.find { it.hotbarIndex == targetSlot } ?: return
        val stack = slot.itemStack
        if (stack.item == Items.GLOWSTONE && currentCharge < MAX_ANCHOR_CHARGES) {
            finishAnchorSequence()
            return
        }

        val hit = getReadyAnchorHit(pos) ?: return
        if (clickBlock(hit, slot)) {
            placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
            finishAnchorSequence()
        }
    }

    private fun finishAnchorSequence() {
        resetAnchorSequence()
        if (mode == Mode.HOLD && enabled) {
            if (!repeat) {
                holdCycleCompleted = true
            }
            return
        }
        holdCycleCompleted = false
        clickQueued = false
    }

    private fun resetAnchorSequence() {
        anchorStep = null
        activeAnchorPos = null
        remainingCharges = 0
        nextAnchorActionTick = 0
        cachedAnchorAim = null
        renderAnchor = null
    }

    private fun isAnchorSequenceActive() = anchorStep != null && activeAnchorPos != null

    private fun findBestPlacementHit(partialTick: Float): PlacementHit? {
        val eye = player.getEyePosition(partialTick)
        val target = findTarget(range) ?: return null
        val blockRange = player.blockInteractionRange().toDouble()
        val blockRangeSq = blockRange * blockRange

        val targetPos = target.position()
        val targetBox = target.boundingBox
        val targetFeet = Vec3(targetPos.x, targetBox.minY, targetPos.z)

        val floorX = targetFeet.x.toInt()
        val floorY = targetFeet.y.toInt()
        val floorZ = targetFeet.z.toInt()

        var bestHit: PlacementHit? = null
        var bestScore = Double.MAX_VALUE

        for (dx in -2..2) {
            for (dz in -2..2) {
                for (dy in -1..2) {
                    val pos = BlockPos(floorX + dx, floorY + dy, floorZ + dz)
                    if (!isValidPlacement(pos)) continue
                    if (!hasSupportingFace(pos)) continue
                    if (collidesWithPlayer(pos)) continue
                    if (hasBlockingEntity(AABB(pos))) continue

                    val hit = findPlacementHit(pos, canPlaceLegit) ?: continue
                    if (eye.distanceToSqr(hit.hitResult.location) > blockRangeSq) continue

                    val blockCenter = Vec3.atCenterOf(pos)
                    val exposure = getSeenPercent(blockCenter, targetBox, target)
                    val feetDistSq = targetFeet.distanceToSqr(blockCenter)
                    val score = (1.0 - exposure) * 100.0 + feetDistSq * 0.01

                    if (score < bestScore) {
                        bestScore = score
                        bestHit = hit
                    }
                }
            }
        }
        return bestHit
    }

    private fun getReadyAnchorHit(anchorPos: BlockPos): BlockHitResult? {
        if (!isAnchorWithinInteractionRange(anchorPos)) return null

        val aimPoint = getAnchorAimPoint(anchorPos)
        if (!isRotationSettled(aimPoint)) return null

        return BlockHitResult(aimPoint, Direction.UP, anchorPos, false)
    }

    private fun getAnchorAimPoint(anchorPos: BlockPos): Vec3 {
        val cached = cachedAnchorAim
        val eye = player.getEyePosition(partialTick())
        if (cached != null && anchorPos == activeAnchorPos && AnchorAimSearch.canHitAnchor(eye, cached, anchorPos)) {
            return cached
        }
        val fresh = AnchorAimSearch.findClearAimPoint(anchorPos, partialTick())
        return fresh ?: Vec3.atCenterOf(anchorPos)
    }

    private fun isReadyToPlace(placement: PlacementHit, partialTick: Float): Boolean {
        val aimPoint = placement.hitResult.location
        if (!isRotationSettled(aimPoint)) return false
        return raytraceToBlock(placement, partialTick) != null
    }

    private fun isRotationSettled(target: Vec3): Boolean {
        val rotation = RotationManager.serverRotation ?: return false
        val targetRotation = Rotation.lookingAt(point = target, from = player.eyePosition)
        return rotation.angleTo(targetRotation) < ROTATION_SETTLE_THRESHOLD
    }

    private fun raytraceToBlock(placement: PlacementHit, partialTick: Float): BlockHitResult? {
        val rotation = RotationManager.serverRotation ?: return null
        val state = placement.placementPos.getState() ?: return null
        return raytraceBlock(
            range.toDouble().coerceAtLeast(wallsRange.toDouble()),
            rotation,
            placement.placementPos,
            state
        )?.takeIf { it.type == HitResult.Type.BLOCK && it.blockPos == placement.placementPos }
    }

    private fun setRotation(vec: Vec3) {
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = this
        )
        wasAiming = true
    }

    private fun disengageRotations() {
        // Rotation is released automatically when the request expires.
        wasAiming = false
    }

    private fun clickBlock(hit: BlockHitResult, slot: HotbarItemSlot): Boolean {
        val hand = if (slot.isOffHand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
        val prevHotbarSlot = player.inventory.selectedSlot
        val slotIndex = slot.inventorySlot

        if (hand == InteractionHand.MAIN_HAND && slotIndex != prevHotbarSlot) {
            player.inventory.selectedSlot = slotIndex
            player.connection.sendHeldItemChange(slotIndex)
        }

        interaction.startPrediction(world) { sequence ->
            ServerboundUseItemOnPacket(hand, hit, sequence)
        }
        SwingMode.HIDE_BOTH.swing(hand)

        if (hand == InteractionHand.MAIN_HAND && slotIndex != prevHotbarSlot) {
            player.connection.sendHeldItemChange(prevHotbarSlot)
        }
        player.inventory.selectedSlot = prevHotbarSlot
        return true
    }

    private fun findHotbarSlot(item: Item): HotbarItemSlot? =
        Slots.OffhandWithHotbar.findClosestSlot(item)

    private fun findSafetyBlockSlot(): HotbarItemSlot? {
        findHotbarSlot(Items.GLOWSTONE)?.let { return it }
        return Slots.OffhandWithHotbar.findClosestSlot { it.item is BlockItem && it.item != Items.RESPAWN_ANCHOR }
    }

    private fun isRespawnAnchor(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        return state.block is RespawnAnchorBlock
    }

    private fun getAnchorCharge(pos: BlockPos): Int {
        if (!isRespawnAnchor(pos)) return 0
        val state = world.getBlockState(pos)
        return state.getValue(RespawnAnchorBlock.CHARGE)
    }

    private fun isChargedAnchor(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        return (state.block as? RespawnAnchorBlock)?.isCharged(state) ?: false
    }

    private fun isAnchorWithinInteractionRange(pos: BlockPos): Boolean =
        player.isWithinBlockInteractionRange(pos, 1.0)

    private fun calculateDamage(explosionPos: Vec3, target: LivingEntity): Float =
        target.getDamageFromExplosion(explosionPos, power = 5f)

    private fun rollChargeCount(): Int = charges.random().coerceIn(1, MAX_ANCHOR_CHARGES)
    private fun rollTickDelay(range: IntRange): Int = range.random().coerceAtLeast(0)
    private fun partialTick(): Float = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)

    private fun findTarget(range: Float): net.minecraft.world.entity.LivingEntity? {
        val player = player ?: return null
        val eye = player.eyePosition
        return world.getEntities(player, player.boundingBox.inflate(range.toDouble())) { it is net.minecraft.world.entity.LivingEntity && it.shouldBeAttacked() }
            .filterIsInstance<net.minecraft.world.entity.LivingEntity>()
            .filter { eye.distanceToSqr(it.position()) <= (range * range).toDouble() }
            .minByOrNull { eye.distanceToSqr(it.position()) }
    }

    private fun isValidPlacement(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        return state.isAir && world.getBlockState(pos.below()).isSolid
    }

    private fun hasSupportingFace(pos: BlockPos): Boolean =
        world.getBlockState(pos.below()).isSolid

    private fun collidesWithPlayer(pos: BlockPos): Boolean =
        player.boundingBox.intersects(AABB(pos))

    private fun hasBlockingEntity(box: AABB): Boolean {
        val min = BlockPos.containing(box.minX, box.minY, box.minZ)
        val max = BlockPos.containing(box.maxX, box.maxY, box.maxZ)
        return BlockPos.betweenClosed(min, max).any { world.getBlockEntity(it) != null }
    }

    private fun findPlacementHit(pos: BlockPos, legit: Boolean): PlacementHit? {
        val base = pos.below()
        val hit = BlockHitResult(Vec3.atCenterOf(base).add(0.0, 0.5, 0.0), Direction.UP, base, false)
        return PlacementHit(hit, pos)
    }

    private fun getSeenPercent(pos: Vec3, box: AABB, target: LivingEntity): Float {
        return if (hasLineOfSight(pos, target)) 1.0f else 0.0f
    }

    private fun hasLineOfSight(pos: Vec3, from: LivingEntity): Boolean {
        val result = world.clip(
            ClipContext(
                from.eyePosition,
                pos.add(0.0, 0.5, 0.0),
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                from
            )
        )
        return result.type == HitResult.Type.MISS
    }

    private data class PlacementHit(val hitResult: BlockHitResult, val placementPos: BlockPos)
}
