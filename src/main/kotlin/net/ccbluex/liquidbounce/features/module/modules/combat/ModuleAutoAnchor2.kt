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
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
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
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.client.interaction
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.combat.autoanchor.AnchorAimSearch
import net.ccbluex.liquidbounce.utils.combat.autoanchor.AnchorPlacementHit
import net.ccbluex.liquidbounce.utils.combat.autoanchor.AnchorPlacementUtils as Placement
import net.ccbluex.liquidbounce.utils.combat.autoanchor.RotationConvergenceTracker
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.input.isPressed
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.lwjgl.glfw.GLFW

/**
 * AutoAnchor2 module
 *
 * Faithful port of echo's AutoAnchor: picks an anchor placement near the closest
 * target (exposure-scored), places it, and runs the optional safety-block ->
 * charge -> explode sequence with real slot-swap bookkeeping and Grim
 * DuplicateRotPlace rotation gating.
 *
 * Intentional deviations from echo (documented):
 * - Silent Aim / Aim Speed are replaced by LiquidBounce's standard
 *   [RotationsValueGroup] (`Rotations` tree), which provides speed/silent/
 *   movement-correction semantics natively; aim targets are submitted per tick
 *   on [RotationUpdateEvent] instead of per frame.
 * - Echo cancels vanilla `startUseItem` (EventStartUseItem.Pre) while driving
 *   when ActivateKey == Use key. LiquidBounce has no cancellable hook there, so
 *   we consume `keyUse.clickCount` at tick HEAD instead. Residual risk: in Hold
 *   mode the vanilla held-use branch (`keyUse.isDown` + rightClickDelay == 0)
 *   can still fire an occasional duplicate use while the key is held.
 * - Render preview is recomputed once per tick, not per frame.
 */
@Suppress(
    "MagicNumber", "TooManyFunctions", "CognitiveComplexMethod", "ReturnCount",
    "LoopWithTooManyJumpStatements", "LongMethod", "ComplexCondition"
)
object ModuleAutoAnchor2 : ClientModule("AutoAnchor2", ModuleCategories.COMBAT) {

    private const val VANILLA_PLACE_COOLDOWN_TICKS = 4
    private const val MAX_ANCHOR_CHARGES = 4
    private const val ROTATION_SETTLE_THRESHOLD = 1.7f

    private enum class Mode(override val tag: String) : Tagged {
        HOLD("Hold"),
        CLICK("Click")
    }

    private enum class AnchorStep { PLACE_SAFETY, CHARGE, EXPLODE }

    // -- Settings (echo's set; SilentAim/AimSpeed replaced by the Rotations tree) --

    private val mode by enumChoice("Mode", Mode.CLICK, Mode.entries.toSet())

    /** If this matches the Use key, the sequence can start from a held respawn anchor. */
    private val activateKey by key("ActivateKey")

    /** Hold mode only: keep running cycles while the key is held. */
    private val repeat by boolean("Repeat", true)
    private val autoAim by boolean("AutoAim", true)
    private val rotations = tree(RotationsValueGroup(this))
    private val renderPosition by boolean("RenderPosition", true)
    private val fillColor by color("FillColor", Color4b(255, 120, 0, 96))
    private val outlineColor by color("OutlineColor", Color4b(255, 255, 255, 96))

    /** Only use positions where the placement raycast is legit. */
    private val canPlaceLegit by boolean("CanPlaceLegit", true)

    /** Place a safety block at your feet between you and the anchor before charging. */
    private val safeAnchor by boolean("SafeAnchor", false)

    /** Give up on the safety block after this long and proceed to charging anyway. */
    private val safetyTimeout by int("SafetyTimeout", 200, 0..2000, "ms")

    /** Skip the safety block if the anchor wouldn't deal at least this much damage to you. */
    private val minDamage by float("MinDamage", 6.0f, 0.0f..20.0f)
    private val charges by intRange("Charges", 1..1, 1..MAX_ANCHOR_CHARGES, " charges")
    private val chargeDelay by intRange("ChargeDelay", 1..1, 0..20, " ticks")
    private val explodeSlot by int("ExplodeSlot", 1, 1..9)
    private val explodeDelay by intRange("ExplodeDelay", 1..1, 0..20, " ticks")

    // -- State --

    private var clickQueued = false
    private var keyWasDown = false
    private var holdCycleCompleted = false
    private var placeCooldown = 0
    private var anchorStep: AnchorStep? = null
    private var activeAnchorPos: BlockPos? = null
    private var remainingCharges = 0
    private var nextAnchorActionTick = 0

    /** Aim point picked once per sequence; revalidated so a freshly placed
     *  safety block can force a re-pick onto an unobstructed face. */
    private var cachedAnchorAim: Vec3? = null

    /** Wall-clock at PLACE_SAFETY entry; used by [safetyTimeout]. */
    private var safetyStepStartMillis = 0L

    private val rotationTracker = RotationConvergenceTracker()

    // Slot-swap bookkeeping: echo holds ONE real swap across the whole sequence
    // (SwapStateManager root slot) and restores 1 tick after the sequence ends.
    private var originalSlot = -1
    private var swapBackAt = Int.MIN_VALUE

    /** Per-tick cached best placement position for the render preview. */
    private var renderPos: BlockPos? = null

    // The full placement scan (100 candidate positions, each raycast + exposure-scored) used to
    // run up to three times per tick: render preview, aim pick and the placement itself. Cached
    // per tick; invalidated by a successful interaction, which changes the world mid-tick.
    private var cachedPlacementHit: AnchorPlacementHit? = null
    private var cachedPlacementTick = -1

    private fun bestPlacementHit(partialTick: Float): AnchorPlacementHit? {
        val tick = mc.player?.tickCount ?: return null
        if (cachedPlacementTick != tick) {
            cachedPlacementTick = tick
            cachedPlacementHit = findBestPlacementHit(partialTick)
        }
        return cachedPlacementHit
    }

    // -- Lifecycle --

    override fun onEnabled() {
        clickQueued = false
        keyWasDown = false
        holdCycleCompleted = false
        placeCooldown = 0
        rotationTracker.reset()
        resetAnchorSequence()
        renderPos = null
        originalSlot = -1
        swapBackAt = Int.MIN_VALUE
        super.onEnabled()
    }

    override fun onDisabled() {
        clickQueued = false
        keyWasDown = false
        holdCycleCompleted = false
        placeCooldown = 0
        resetAnchorSequence()
        renderPos = null
        // Echo: SwapStateManager.cancel(this, true) -- restore the root slot immediately.
        if (originalSlot in 0..8 && mc.player != null) {
            player.inventory.selectedSlot = originalSlot
        }
        originalSlot = -1
        swapBackAt = Int.MIN_VALUE
    }

    // -- Tick state machine (echo onTick) --

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        rotationTracker.update()
        if (placeCooldown > 0) placeCooldown--

        updateRenderPreview()

        if (mc.screen != null) {
            clickQueued = false
            resetAnchorSequence()
            handleInactive()
            keyWasDown = false
            return@handler
        }

        val sameUseKey = isSameUseKey()
        val holdMode = mode == Mode.HOLD
        val keyDown = isActivateKeyDown()

        if (sameUseKey) consumeUseKeyClicks(holdMode, keyDown)
        if (holdMode && !keyDown) holdCycleCompleted = false

        if (!holdMode && keyDown && !keyWasDown && (!sameUseKey || isHoldingRespawnAnchor())) {
            clickQueued = true
            if (!isAnchorSequenceActive()) {
                placeCooldown = 0
            }
        }

        val active = if (holdMode) keyDown else clickQueued || isAnchorSequenceActive()
        if (!active) {
            resetAnchorSequence()
            handleInactive()
            keyWasDown = keyDown
            return@handler
        }

        if (holdMode && !repeat && holdCycleCompleted && !isAnchorSequenceActive()) {
            handleInactive()
            keyWasDown = keyDown
            return@handler
        }

        if (sameUseKey && !isAnchorSequenceActive() && !isHoldingRespawnAnchor()) {
            if (!holdMode) clickQueued = false
            if (originalSlot == -1) handleInactive()
            keyWasDown = keyDown
            return@handler
        }

        if (isAnchorSequenceActive()) {
            continueAnchorSequence()
            keyWasDown = keyDown
            return@handler
        }

        // Begin the sequence on an existing anchor under the crosshair. This also
        // covers echo's pendingUseKeyAnchorPos (captured from the cancelled use event).
        val existingAnchor = currentBlockHit()?.blockPos?.takeIf { isRespawnAnchor(it) }
        if (existingAnchor != null) {
            if (!isAnchorWithinInteractionRange(existingAnchor)) {
                if (!holdMode) clickQueued = false
                handleInactive()
                keyWasDown = keyDown
                return@handler
            }
            beginAnchorSequence(existingAnchor, rollChargeCount())
            keyWasDown = keyDown
            return@handler
        }

        keyWasDown = keyDown
        runFreshAnchorPlacement(holdMode, sameUseKey)
    }

    /**
     * Echo cancels EventStartUseItem.Pre while the module drives. Closest LB
     * equivalent: eat the pending use-key clicks at tick HEAD (before
     * handleKeybinds consumes them), so vanilla doesn't duplicate our use packets.
     */
    private fun consumeUseKeyClicks(holdMode: Boolean, keyDown: Boolean) {
        val keyUse = mc.options.keyUse
        if (keyUse.clickCount <= 0) return
        if (holdMode && !keyDown && !isAnchorSequenceActive()) return

        val driving = isAnchorSequenceActive() || originalSlot != -1 ||
            swapBackAt != Int.MIN_VALUE || isHoldingRespawnAnchor()
        if (driving) {
            keyUse.clickCount = 0
        }
    }

    /** Handles the "no active sequence yet, no anchor under cursor" branch -- find a spot, swap, place. */
    private fun runFreshAnchorPlacement(holdMode: Boolean, useHeldAnchorSlot: Boolean) {
        // Same-use-key flow: the user drives placement by looking at a block.
        // Auto-aim is reserved for charging/exploding, so we force the manual
        // path here even when Auto Aim is enabled.
        val useAutoAim = autoAim && !useHeldAnchorSlot
        val partialTick = Placement.partialTick()

        var autoAimHit: AnchorPlacementHit? = null
        var manualHit: BlockHitResult? = null

        if (useAutoAim) {
            autoAimHit = bestPlacementHit(partialTick)
            if (autoAimHit == null) {
                manualHit = currentBlockHit()
                if (manualHit == null) {
                    if (!holdMode) clickQueued = false
                    handleInactive()
                    return
                }
            }
        } else {
            manualHit = currentBlockHit()
            if (manualHit == null) {
                if (!holdMode) clickQueued = false
                handleInactive()
                return
            }
        }

        val anchorSlot = if (useHeldAnchorSlot) {
            player.inventory.selectedSlot
        } else {
            Slots.Hotbar.findSlot(Items.RESPAWN_ANCHOR)?.hotbarIndex ?: run {
                clickQueued = false
                handleInactive()
                return
            }
        }

        if (!useHeldAnchorSlot && !swapToIfNeeded(anchorSlot)) return
        if (placeCooldown > 0) return
        if (player.mainHandItem.item !== Items.RESPAWN_ANCHOR) return

        val hitResult: BlockHitResult
        val placedAnchorPos: BlockPos?
        if (autoAimHit != null) {
            if (!isReadyToPlace(autoAimHit)) return
            hitResult = autoAimHit.hitResult
            placedAnchorPos = autoAimHit.placementPos
        } else {
            hitResult = manualHit!!
            placedAnchorPos = hitResult.blockPos.relative(hitResult.direction)
            if (!isManualAnchorPlacementValid(placedAnchorPos)) {
                if (!holdMode) clickQueued = false
                handleInactive()
                return
            }
        }

        val result = interactWithBlock(hitResult, true)
        placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
        if (result.consumesAction()) rotationTracker.markInteraction()

        if (result.consumesAction() && placedAnchorPos != null) {
            beginAnchorSequence(placedAnchorPos, rollChargeCount())
        } else if (!holdMode) {
            finishAnchorSequence()
        }

        if (holdMode && !result.consumesAction()) {
            placeCooldown = placeCooldown.coerceAtLeast(1)
        }
    }

    // -- Aiming (echo onMouseUpdate; LB submits per tick before RotationManager.update) --

    @Suppress("unused")
    private val rotationUpdateHandler = handler<RotationUpdateEvent> {
        if (!autoAim || mc.screen != null || !isActionActive() ||
            (isSameUseKey() && !isAnchorSequenceActive())
        ) {
            // Not submitting a target lets the rotation plan expire (echo: disengage).
            return@handler
        }

        val aimPoint = findActiveAimPoint() ?: return@handler
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = aimPoint, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = this@ModuleAutoAnchor2
        )
    }

    // -- Sequence state machine --

    private fun beginAnchorSequence(anchorPos: BlockPos, chargeCount: Int) {
        activeAnchorPos = anchorPos
        remainingCharges = (chargeCount - getAnchorCharge(anchorPos)).coerceAtLeast(0)
        anchorStep = if (safeAnchor) AnchorStep.PLACE_SAFETY else AnchorStep.CHARGE
        nextAnchorActionTick = player.tickCount +
            if (anchorStep == AnchorStep.CHARGE) rollTickDelay(chargeDelay) else 0
        cachedAnchorAim = AnchorAimSearch.findClearAimPoint(anchorPos, Placement.partialTick())
        safetyStepStartMillis = System.currentTimeMillis()
    }

    private fun continueAnchorSequence() {
        val anchorPos = activeAnchorPos
        if (anchorPos == null || !isRespawnAnchor(anchorPos) || !isAnchorWithinInteractionRange(anchorPos)) {
            finishAnchorSequence()
            return
        }
        if (player.tickCount < nextAnchorActionTick) return

        when (anchorStep) {
            AnchorStep.PLACE_SAFETY -> placeSafetyBlock()
            AnchorStep.CHARGE -> chargeActiveAnchor()
            AnchorStep.EXPLODE -> explodeActiveAnchor()
            null -> Unit
        }
    }

    private fun finishAnchorSequence() {
        resetAnchorSequence()
        if (mode == Mode.HOLD && isActivateKeyDown()) {
            if (!repeat) {
                holdCycleCompleted = true
                scheduleSwapBack(1)
            } else if (isSameUseKey()) {
                scheduleSwapBack(1)
            }
            return
        }
        holdCycleCompleted = false
        clickQueued = false
        scheduleSwapBack(1)
    }

    private fun resetAnchorSequence() {
        anchorStep = null
        activeAnchorPos = null
        remainingCharges = 0
        nextAnchorActionTick = 0
        cachedAnchorAim = null
    }

    private fun isAnchorSequenceActive() = anchorStep != null && activeAnchorPos != null

    private fun advanceToChargeStep() {
        anchorStep = AnchorStep.CHARGE
        nextAnchorActionTick = player.tickCount + rollTickDelay(chargeDelay)
    }

    private fun beginExplodeStepOrFinish() {
        val anchorPos = activeAnchorPos
        if (anchorPos == null || getAnchorCharge(anchorPos) <= 0) {
            finishAnchorSequence()
            return
        }
        anchorStep = AnchorStep.EXPLODE
        nextAnchorActionTick = player.tickCount + rollTickDelay(explodeDelay)
    }

    // -- Step: PLACE_SAFETY --

    private fun placeSafetyBlock() {
        // Build the safety candidate list ONCE per tick instead of three times.
        val ranked = rankedSafetyCandidates()

        if (!shouldPlaceSafety(ranked)) {
            advanceToChargeStep()
            return
        }

        if (safetyTimeout > 0 && System.currentTimeMillis() - safetyStepStartMillis >= safetyTimeout) {
            advanceToChargeStep()
            return
        }

        val hitResult: BlockHitResult
        if (autoAim) {
            val placementHit = pickSafetyPlacement(ranked) ?: return
            if (!isReadyToPlace(placementHit)) return
            hitResult = placementHit.hitResult
        } else {
            val playerHit = currentBlockHit() ?: return
            val lookedAt = playerHit.blockPos
            if (lookedAt == activeAnchorPos) return

            val placement = lookedAt.relative(playerHit.direction)
            if (placement == activeAnchorPos) return
            if (!Placement.isValidPlacement(placement)) return
            if (Placement.collidesWithPlayer(placement)) return
            if (Placement.hasBlockingEntity(AABB(placement))) return
            hitResult = playerHit
        }

        val safetySlot = findSafetyBlockSlot() ?: run {
            advanceToChargeStep()
            return
        }

        if (!swapToIfNeeded(safetySlot)) return
        if (placeCooldown > 0) return
        if (player.mainHandItem.item !is BlockItem) return

        val result = interactWithBlock(hitResult, true)
        placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
        if (result.consumesAction()) {
            rotationTracker.markInteraction()
            advanceToChargeStep()
        }
    }

    private fun shouldPlaceSafety(ranked: List<BlockPos>): Boolean {
        if (!safeAnchor) return false
        val anchorPos = activeAnchorPos ?: return false

        // Below the damage threshold the explosion isn't worth a glowstone.
        if (minDamage > 0.0f && getAnchorSelfDamage(anchorPos) < minDamage) {
            return false
        }

        // If the closest-to-anchor neighbor is already a solid block, we're already covered.
        val ideal = ranked.firstOrNull()
        return ideal == null || !hasExistingSafetyBlock(ideal)
    }

    /**
     * Echo ExplosionUtils.getAnchorDamageTo: explosion at the anchor center, radius 5,
     * exposure rays ignoring the anchor block itself (vanilla removes it before
     * exploding), with vanilla armor absorption. LB's [getDamageFromExplosion]
     * implements exactly this (vanilla exposure grid + effective damage).
     */
    private fun getAnchorSelfDamage(anchorPos: BlockPos): Float =
        player.getDamageFromExplosion(
            pos = Vec3.atCenterOf(anchorPos),
            power = 5f,
            exclude = listOf(anchorPos)
        )

    /**
     * 8 horizontal neighbors of the player's feet, restricted to the half-plane
     * toward the anchor, sorted by distance to the anchor center -- the spot that
     * sits most directly between us and the anchor comes first.
     */
    private fun rankedSafetyCandidates(): List<BlockPos> {
        val anchorPos = activeAnchorPos ?: return emptyList()

        val feet = BlockPos.containing(player.getPosition(Placement.partialTick()))
        val feetCenter = Vec3.atCenterOf(feet)
        val anchorCenter = Vec3.atCenterOf(anchorPos)
        val toAnchor = anchorCenter.subtract(feetCenter)

        val ordered = ArrayList<BlockPos>(8)
        for (dx in -1..1) {
            for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                val pos = feet.offset(dx, 0, dz)
                val toCand = Vec3.atCenterOf(pos).subtract(feetCenter)
                if (toCand.x * toAnchor.x + toCand.z * toAnchor.z <= 0.0) continue // behind / perpendicular
                ordered.add(pos)
            }
        }
        ordered.sortBy { Vec3.atCenterOf(it).distanceToSqr(anchorCenter) }
        return ordered
    }

    private fun pickSafetyPlacement(ranked: List<BlockPos>): AnchorPlacementHit? {
        for (pos in ranked) {
            return trySafetyPlacementAt(pos) ?: continue
        }
        return null
    }

    private fun trySafetyPlacementAt(pos: BlockPos): AnchorPlacementHit? {
        if (pos == activeAnchorPos) return null
        if (!Placement.isValidPlacement(pos)) return null
        if (!Placement.hasSupportingFace(pos)) return null
        if (Placement.collidesWithPlayer(pos)) return null
        if (Placement.hasBlockingEntity(AABB(pos))) return null

        val hit = Placement.findPlacementHit(pos, canPlaceLegit) ?: return null

        val eye = player.getEyePosition(Placement.partialTick())
        val range = player.blockInteractionRange()
        if (eye.distanceToSqr(hit.hitResult.location) > range * range) return null
        return hit
    }

    private fun hasExistingSafetyBlock(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        return !state.isAir && !state.canBeReplaced()
    }

    private fun findSafetyBlockSlot(): Int? {
        Slots.Hotbar.findSlot(Items.GLOWSTONE)?.hotbarIndex?.let { return it }
        return Slots.Hotbar.findSlot {
            it.item is BlockItem && it.item !== Items.RESPAWN_ANCHOR
        }?.hotbarIndex
    }

    // -- Step: CHARGE --

    private fun chargeActiveAnchor() {
        val anchorPos = activeAnchorPos ?: return
        val currentCharge = getAnchorCharge(anchorPos)
        if (remainingCharges <= 0 || currentCharge >= MAX_ANCHOR_CHARGES) {
            beginExplodeStepOrFinish()
            return
        }

        val glowstoneSlot = Slots.Hotbar.findSlot(Items.GLOWSTONE)?.hotbarIndex
        if (glowstoneSlot == null) {
            remainingCharges = 0
            beginExplodeStepOrFinish()
            return
        }

        if (!swapToIfNeeded(glowstoneSlot)) return
        if (player.mainHandItem.item !== Items.GLOWSTONE) return

        val hitResult = getReadyAnchorHit(anchorPos) ?: return

        val result = interactWithBlock(hitResult, true)
        if (!result.consumesAction()) return

        rotationTracker.markInteraction()
        remainingCharges--
        if (remainingCharges <= 0) {
            anchorStep = AnchorStep.EXPLODE
            nextAnchorActionTick = player.tickCount + rollTickDelay(explodeDelay)
            return
        }
        nextAnchorActionTick = player.tickCount + rollTickDelay(chargeDelay)
    }

    // -- Step: EXPLODE --

    private fun explodeActiveAnchor() {
        val anchorPos = activeAnchorPos ?: return
        val currentCharge = getAnchorCharge(anchorPos)
        if (currentCharge <= 0) {
            finishAnchorSequence()
            return
        }

        val targetSlot = explodeSlot - 1
        if (!swapToIfNeeded(targetSlot)) return

        // Glowstone in the explode slot would just charge again; bail unless the anchor is already maxed.
        val explodeStack = player.inventory.getItem(targetSlot)
        if (explodeStack.item === Items.GLOWSTONE && currentCharge < MAX_ANCHOR_CHARGES) {
            finishAnchorSequence()
            return
        }

        val hitResult = getReadyAnchorHit(anchorPos) ?: return

        val result = interactWithBlock(hitResult, true)
        if (!result.consumesAction()) return

        rotationTracker.markInteraction()
        placeCooldown = VANILLA_PLACE_COOLDOWN_TICKS
        finishAnchorSequence()
    }

    // -- Aim picking --

    private fun findActiveAimPoint(): Vec3? {
        val anchorPos = activeAnchorPos
        if (isAnchorSequenceActive() && anchorPos != null) {
            if (anchorStep == AnchorStep.PLACE_SAFETY) {
                val ranked = rankedSafetyCandidates()
                if (shouldPlaceSafety(ranked)) {
                    pickSafetyPlacement(ranked)?.let { return it.hitResult.location }
                }
            }
            return getAnchorAimPoint(anchorPos)
        }

        val anchorHit = currentBlockHit()
        if (anchorHit != null && isRespawnAnchor(anchorHit.blockPos)) {
            return anchorHit.location
        }

        bestPlacementHit(Placement.partialTick())?.let { return it.hitResult.location }

        return currentBlockHit()?.location
    }

    private fun getAnchorAimPoint(anchorPos: BlockPos): Vec3 {
        val partialTick = Placement.partialTick()

        // Reuse the cached aim if it still raycasts cleanly. A block placed
        // since the sequence started (e.g. our safety glowstone) can occlude
        // the original corner -- in that case re-pick.
        val cached = cachedAnchorAim
        if (cached != null && anchorPos == activeAnchorPos) {
            val eye = player.getEyePosition(partialTick)
            if (AnchorAimSearch.canHitAnchor(eye, cached, anchorPos)) return cached
            return AnchorAimSearch.findClearAimPoint(anchorPos, partialTick).also { cachedAnchorAim = it }
        }
        return AnchorAimSearch.findClearAimPoint(anchorPos, partialTick)
    }

    private fun isReadyToPlace(placementHit: AnchorPlacementHit): Boolean {
        // Grim's DuplicateRotPlace compares the YAW delta of the flying before
        // this place against the one before the previous place (flags only
        // above 2 deg when they repeat within 1e-4) - see the tracker's KDoc.
        if (!rotationTracker.isDuplicateRotPlaceSafe(ROTATION_SETTLE_THRESHOLD)) return false

        val serverRotation = RotationManager.serverRotation
        if (!canPlaceLegit) {
            return Placement.rayIntersectsBlock(serverRotation, placementHit.hitResult.blockPos)
        }

        val raycast = Placement.raycastFromRotation(serverRotation)
        if (raycast.type != HitResult.Type.BLOCK) return false
        if (raycast.blockPos != placementHit.hitResult.blockPos) return false
        return raycast.direction == placementHit.hitResult.direction
    }

    private fun getReadyAnchorHit(anchorPos: BlockPos): BlockHitResult? {
        if (!isAnchorWithinInteractionRange(anchorPos)) return null
        if (!rotationTracker.isDuplicateRotPlaceSafe(ROTATION_SETTLE_THRESHOLD)) return null

        val serverRotation = RotationManager.serverRotation
        if (!canPlaceLegit) {
            if (!Placement.rayIntersectsBlock(serverRotation, anchorPos)) return null
            return BlockHitResult(getAnchorAimPoint(anchorPos), Direction.UP, anchorPos, false)
        }

        val currentHit = currentBlockHit()
        if (currentHit != null && currentHit.blockPos == anchorPos) return currentHit

        val raycast = Placement.raycastFromRotation(serverRotation)
        if (raycast.type != HitResult.Type.BLOCK) return null
        if (raycast.blockPos != anchorPos) return null
        return raycast
    }

    // -- Best-placement search (anchor placement candidate) --

    private fun findBestPlacementHit(partialTick: Float): AnchorPlacementHit? {
        val playerEye = player.getEyePosition(partialTick)
        val target = findClosestTarget(playerEye, partialTick) ?: return null

        val blockRange = player.blockInteractionRange()
        val blockRangeSq = blockRange * blockRange

        val targetPos = target.getPosition(partialTick)
        val targetBox = target.boundingBox.move(targetPos.subtract(target.position()))
        val targetFeet = Vec3(targetPos.x, targetBox.minY, targetPos.z)

        val floorX = Mth.floor(targetFeet.x)
        val floorY = Mth.floor(targetFeet.y)
        val floorZ = Mth.floor(targetFeet.z)

        var bestHit: AnchorPlacementHit? = null
        var bestScore = Double.MAX_VALUE

        for (dx in -2..2) {
            for (dz in -2..2) {
                for (dy in -1..2) {
                    val pos = BlockPos(floorX + dx, floorY + dy, floorZ + dz)

                    if (!Placement.isValidPlacement(pos)) continue
                    if (!Placement.hasSupportingFace(pos)) continue

                    val hit = Placement.findPlacementHit(pos, canPlaceLegit) ?: continue
                    if (Placement.collidesWithPlayer(pos)) continue
                    if (Placement.hasBlockingEntity(AABB(pos))) continue
                    if (playerEye.distanceToSqr(hit.hitResult.location) > blockRangeSq) continue

                    val blockCenter = Vec3.atCenterOf(pos)
                    val exposure = Placement.exposureToTarget(blockCenter, targetBox, target)
                    val feetDistSq = targetFeet.distanceToSqr(blockCenter)
                    // Prefer high-exposure hits; break ties by proximity to feet.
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

    /** Echo TargetUtils.findClosestResolvedTarget: closest allowed living entity. */
    private fun findClosestTarget(origin: Vec3, partialTick: Float): LivingEntity? {
        var best: LivingEntity? = null
        var bestDistSq = Double.MAX_VALUE
        for (entity in world.entitiesForRendering()) {
            if (entity === player || entity !is LivingEntity) continue
            if (!entity.shouldBeAttacked()) continue

            val distSq = origin.distanceToSqr(entity.getPosition(partialTick))
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = entity
            }
        }
        return best
    }

    // -- Interaction --

    /** Echo BlockUtils.interactWithBlock: gameMode.useItemOn + swing on success. */
    private fun interactWithBlock(blockHitResult: BlockHitResult, shouldSwingHand: Boolean): InteractionResult {
        val result = interaction.useItemOn(player, InteractionHand.MAIN_HAND, blockHitResult)
        // Vanilla only swings on a CLIENT swing source; swinging on SERVER too sent an extra
        // animation packet no vanilla client produces.
        if (result.consumesAction() && shouldSwingHand && result is InteractionResult.Success &&
            result.swingSource == InteractionResult.SwingSource.CLIENT
        ) {
            player.swing(InteractionHand.MAIN_HAND)
        }
        if (result.consumesAction()) {
            // World changed — the cached placement scan is stale within this tick.
            cachedPlacementTick = -1
        }
        return result
    }

    // -- Slot-swap bookkeeping (echo SwapStateManager semantics) --

    /**
     * Real hotbar swap held until the sequence ends (no per-interaction swap-around).
     * The first swap records the root slot; [scheduleSwapBack] restores it 1 tick
     * after the sequence finishes. Vanilla `useItemOn` announces the carried item.
     */
    private fun swapToIfNeeded(hotbarSlot: Int?): Boolean {
        if (hotbarSlot == null || hotbarSlot !in 0..8) return false
        // A fresh swap cancels any pending restore (echo swapTo updates the stack entry).
        swapBackAt = Int.MIN_VALUE

        val current = player.inventory.selectedSlot
        if (current == hotbarSlot) return true

        if (originalSlot == -1) originalSlot = current
        player.inventory.selectedSlot = hotbarSlot
        return true
    }

    private fun scheduleSwapBack(delayTicks: Int) {
        if (originalSlot == -1) return
        if (swapBackAt == Int.MIN_VALUE) {
            swapBackAt = player.tickCount + delayTicks
        }
    }

    /** Restore runs at handleKeybinds RETURN, like echo's EventHandleInput restore phases. */
    @Suppress("unused")
    private val inputHandleHandler = handler<InputHandleEvent> {
        if (swapBackAt == Int.MIN_VALUE || player.tickCount < swapBackAt) return@handler

        if (originalSlot in 0..8) {
            player.inventory.selectedSlot = originalSlot
        }
        originalSlot = -1
        swapBackAt = Int.MIN_VALUE
    }

    private fun handleInactive() {
        resetAnchorSequence()
        if (originalSlot != -1 && swapBackAt == Int.MIN_VALUE) {
            scheduleSwapBack(1)
        }
        // Rotations disengage by not submitting further targets.
    }

    // -- Render --

    private fun updateRenderPreview() {
        renderPos = if (renderPosition && (fillColor.a > 0 || outlineColor.a > 0)) {
            bestPlacementHit(Placement.partialTick())?.placementPos
        } else {
            null
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!renderPosition) return@handler
        val pos = renderPos ?: return@handler

        val fill = fillColor.takeIf { it.a > 0 }
        val outline = outlineColor.takeIf { it.a > 0 }
        if (fill == null && outline == null) return@handler

        renderEnvironmentForWorld(event.matrixStack) {
            withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), fill, outline)
            }
        }
    }

    // -- Misc helpers --

    private fun isActionActive(): Boolean = if (mode == Mode.HOLD) {
        isActivateKeyDown() && (repeat || !holdCycleCompleted || isAnchorSequenceActive())
    } else {
        clickQueued || isAnchorSequenceActive()
    }

    /** Echo InputHandler.isBindDown: raw GLFW state polling, supports mouse binds. */
    private fun isActivateKeyDown(): Boolean {
        val key = activateKey
        if (key == InputConstants.UNKNOWN || key.value == GLFW.GLFW_KEY_UNKNOWN) return false

        return if (key.type == InputConstants.Type.MOUSE) {
            GLFW.glfwGetMouseButton(mc.window.handle(), key.value) == GLFW.GLFW_PRESS
        } else {
            key.isPressed
        }
    }

    private fun isSameUseKey(): Boolean {
        val key = activateKey
        return key != InputConstants.UNKNOWN && key == mc.options.keyUse.key
    }

    private fun isHoldingRespawnAnchor(): Boolean =
        mc.player?.mainHandItem?.item === Items.RESPAWN_ANCHOR

    private fun currentBlockHit(): BlockHitResult? {
        val blockHit = mc.hitResult as? BlockHitResult ?: return null
        if (blockHit.type != HitResult.Type.BLOCK) return null
        return blockHit
    }

    private fun isManualAnchorPlacementValid(pos: BlockPos?): Boolean {
        if (pos == null) return false
        if (!Placement.isValidPlacement(pos)) return false
        if (Placement.collidesWithPlayer(pos)) return false
        return !Placement.hasBlockingEntity(AABB(pos))
    }

    private fun isRespawnAnchor(pos: BlockPos): Boolean =
        pos.getState()?.block === Blocks.RESPAWN_ANCHOR

    private fun getAnchorCharge(pos: BlockPos): Int {
        if (!isRespawnAnchor(pos)) return 0
        return world.getBlockState(pos).getValue(RespawnAnchorBlock.CHARGE)
    }

    private fun isAnchorWithinInteractionRange(anchorPos: BlockPos): Boolean =
        mc.player?.isWithinBlockInteractionRange(anchorPos, 1.0) == true

    // Random rolls -- echo RangeSetting.getRandom() equivalents.
    private fun rollChargeCount(): Int = charges.random().coerceIn(1, MAX_ANCHOR_CHARGES)

    private fun rollTickDelay(range: IntRange): Int = range.random().coerceAtLeast(0)
}
