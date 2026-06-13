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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.block.doBreak
import net.ccbluex.liquidbounce.utils.block.doPlacement
import net.ccbluex.liquidbounce.utils.block.state
import net.ccbluex.liquidbounce.utils.block.targetfinding.BlockOffsetOptions
import net.ccbluex.liquidbounce.utils.block.targetfinding.BlockPlacementTargetFindingOptions
import net.ccbluex.liquidbounce.utils.block.targetfinding.CenterTargetPositionFactory
import net.ccbluex.liquidbounce.utils.block.targetfinding.FaceHandlingOptions
import net.ccbluex.liquidbounce.utils.block.targetfinding.PlayerLocationOnPlacement
import net.ccbluex.liquidbounce.utils.block.targetfinding.findBestBlockPlacementTarget
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.movement.getDegreesRelativeToView
import net.ccbluex.liquidbounce.utils.movement.getDirectionalInputForDegrees
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.SegmentKind
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementStatus
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.bestDigToolSlot
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.isBlockPassable
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.throwawayBlockSlot
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

private const val SEGMENT_ARRIVAL_THRESHOLD = 0.5  // blocks — when we consider a segment endpoint reached
private const val DRIFT_THRESHOLD_SQ = 4.0         // 2 blocks² — trigger replan if drifted this far
private const val STUCK_TICKS_LIMIT = 40            // ~2s without progress → replan

/**
 * Per-tick driver for path execution. Created fresh for each new [Path].
 *
 * This is the ONLY component that writes to MovementInputEvent/SprintEvent/RotationManager.
 * Calls [onReplan] when stuck or drift is detected; calls [onFinished] when the path is complete.
 */
class PathExecutor(
    private val path: Path,
    private val owner: ClientModule,
    private val rotations: RotationsValueGroup,
    private val canSprint: Boolean,
    private val onReplan: () -> Unit,
    private val onFinished: () -> Unit,
) {
    private var segmentIndex = 0
    private var movementIndex = 0
    private var state = PathExecutorState.SEGMENT_FOLLOW

    private var stuckTicks = 0
    private var lastPos: Vec3 = player.position()
    private var wantSprint = false

    /** Set by [breakBlock]/[placeBlockAt] while actively mining or building — pauses stuck/drift replan. */
    private var workingThisTick = false

    /** Called each tick from MovementInputEvent handler (main thread). */
    fun onMovementInput(event: MovementInputEvent) {
        wantSprint = false  // reset each tick; movements/steer set it back if needed
        workingThisTick = false
        if (path.isEmpty || segmentIndex >= path.segments.size) {
            onFinished()
            return
        }

        val segment = path.segments[segmentIndex]
        when (segment.kind) {
            SegmentKind.STRAIGHT_STRAFE -> steerStraight(event, segment.to)
            SegmentKind.MOVEMENT_BY_MOVEMENT -> stepMovement(event)
        }

        updateStuckDetection()
    }

    /** Called each tick from SprintEvent handler. */
    fun onSprint(event: SprintEvent) {
        if (wantSprint && event.directionalInput.isMoving) {
            if (event.source == SprintEvent.Source.MOVEMENT_TICK ||
                event.source == SprintEvent.Source.INPUT) {
                event.sprint = true
            }
        }
    }

    private fun steerStraight(event: MovementInputEvent, target: Vec3) {
        val playerPos = player.position()
        val relative = target.subtract(playerPos)
        val distSq = relative.x * relative.x + relative.z * relative.z

        if (distSq < SEGMENT_ARRIVAL_THRESHOLD * SEGMENT_ARRIVAL_THRESHOLD) {
            advance()
            return
        }

        val degrees = getDegreesRelativeToView(relative, player.yRot)
        event.directionalInput = getDirectionalInputForDegrees(event.directionalInput, degrees, deadAngle = 15.0f)

        // Request rotation toward movement direction
        val yaw = Math.toDegrees(Math.atan2(-relative.x, relative.z)).toFloat()
        requestRotation(Rotation(yaw, 0f))

        wantSprint = canSprint && distSq > 1.5 * 1.5
    }

    private fun stepMovement(event: MovementInputEvent) {
        if (movementIndex >= path.movements.size) {
            onFinished()
            return
        }

        val movement = path.movements[movementIndex]
        when (movement.execute(this, event)) {
            MovementStatus.RUNNING -> {}
            MovementStatus.SUCCESS -> advanceMovement()
            MovementStatus.FAILED, MovementStatus.UNREACHABLE -> onReplan()
        }
    }

    private fun advance() {
        segmentIndex++
        if (segmentIndex >= path.segments.size) {
            onFinished()
            return
        }
        // Sync movementIndex to the new segment
        val newSeg = path.segments[segmentIndex]
        movementIndex = newSeg.movementRange.first
        state = when (newSeg.kind) {
            SegmentKind.STRAIGHT_STRAFE -> PathExecutorState.SEGMENT_FOLLOW
            SegmentKind.MOVEMENT_BY_MOVEMENT -> PathExecutorState.MOVEMENT_STEP
        }
    }

    private fun advanceMovement() {
        movementIndex++
        val seg = path.segments.getOrNull(segmentIndex) ?: run { onFinished(); return }
        if (movementIndex > seg.movementRange.last) {
            advance()
        }
    }

    private fun updateStuckDetection() {
        // While mining/building we legitimately stand still — don't count it as stuck.
        if (workingThisTick) {
            stuckTicks = 0
            lastPos = player.position()
            return
        }

        val currentPos = player.position()
        val moved = currentPos.distanceToSqr(lastPos)
        if (moved < 0.01) {
            stuckTicks++
            if (stuckTicks >= STUCK_TICKS_LIMIT) {
                stuckTicks = 0
                onReplan()
            }
        } else {
            stuckTicks = 0
        }
        lastPos = currentPos

        // Drift check: are we too far from the expected line?
        val seg = path.segments.getOrNull(segmentIndex) ?: return
        if (seg.kind == SegmentKind.STRAIGHT_STRAFE) {
            val diff = currentPos.subtract(seg.to)
            if (diff.x * diff.x + diff.z * diff.z > DRIFT_THRESHOLD_SQ) {
                onReplan()
            }
        }
    }

    fun requestRotation(rotation: Rotation) {
        RotationManager.setRotationTarget(
            rotations.toRotationTarget(rotation, considerInventory = false),
            Priority.IMPORTANT_FOR_USAGE_1,
            owner,
        )
    }

    /** Current position in the movement list (used by individual Movement.execute). */
    val currentMovementIndex get() = movementIndex

    // ---- Helpers for individual Movement.execute() implementations ----

    /** Steer toward [target], modifying [event] input and requesting rotation. */
    fun steerToward(target: Vec3, event: MovementInputEvent) {
        val relative = target.subtract(player.position())
        val degrees = getDegreesRelativeToView(relative, player.yRot)
        event.directionalInput = getDirectionalInputForDegrees(
            event.directionalInput,
            degrees,
            deadAngle = 15.0f
        )
        val yaw = Math.toDegrees(Math.atan2(-relative.x, relative.z)).toFloat()
        requestRotation(Rotation(yaw, 0f))
        wantSprint = canSprint
    }

    fun setJump(event: MovementInputEvent) {
        event.jump = true
    }

    fun setSneak(event: MovementInputEvent) {
        event.sneak = true
    }

    /** Disable sprint for this tick (e.g. for controlled descents). */
    fun suppressSprint() {
        wantSprint = false
    }

    // ---- Mode B: break / place helpers (driven once per tick by Dig/Pillar/Place movements) ----

    private val slotResetDelay = 4

    /**
     * Mines the block at [pos]. Selects the best hotbar tool silently and keeps applying
     * destroy progress each tick. Returns true once the block is gone (passable).
     */
    fun breakBlock(pos: BlockPos): Boolean {
        if (isBlockPassable(pos)) return true

        workingThisTick = true
        bestDigToolSlot(pos)?.let { slot ->
            SilentHotbar.selectSlotSilently(owner, slot, slotResetDelay)
        }

        val center = Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        val eye = player.eyePosition
        val face = nearestFace(center, eye)
        requestRotation(Rotation.lookingAt(center, eye))

        doBreak(BlockHitResult(center, face, pos, false), swingMode = SwingMode.DO_NOT_HIDE)
        return isBlockPassable(pos)
    }

    /**
     * Places a throwaway block at [pos] using face-targeting against a neighbouring block.
     * Returns true once a solid block occupies [pos]; false while still working or if impossible.
     */
    fun placeBlockAt(pos: BlockPos): Boolean {
        val existing = pos.state
        if (existing != null && !existing.isAir && !existing.canBeReplaced()) return true

        val slot = throwawayBlockSlot() ?: return false
        workingThisTick = true
        SilentHotbar.selectSlotSilently(owner, slot, slotResetDelay)

        val options = BlockPlacementTargetFindingOptions(
            BlockOffsetOptions.Default,
            FaceHandlingOptions(CenterTargetPositionFactory),
            stackToPlaceWith = slot.itemStack,
            PlayerLocationOnPlacement(position = player.position()),
        )
        val target = findBestBlockPlacementTarget(pos, options) ?: return false

        requestRotation(target.rotation)
        doPlacement(target.blockHitResult, hand = slot.useHand, swingMode = SwingMode.DO_NOT_HIDE)

        val after = pos.state
        return after != null && !after.isAir && !after.canBeReplaced()
    }

    /** Block face nearest to the eye, used to build a plausible break hit result. */
    private fun nearestFace(center: Vec3, eye: Vec3): Direction {
        val dx = eye.x - center.x
        val dy = eye.y - center.y
        val dz = eye.z - center.z
        val ax = kotlin.math.abs(dx)
        val ay = kotlin.math.abs(dy)
        val az = kotlin.math.abs(dz)
        return when {
            ax >= ay && ax >= az -> if (dx >= 0) Direction.EAST else Direction.WEST
            ay >= ax && ay >= az -> if (dy >= 0) Direction.UP else Direction.DOWN
            else -> if (dz >= 0) Direction.SOUTH else Direction.NORTH
        }
    }
}
