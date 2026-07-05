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
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.SegmentKind
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementKind
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementStatus
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.bestDigToolSlot
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.isBlockPassable
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.isWater
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.throwawayBlockSlot
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

private const val SEGMENT_ARRIVAL_THRESHOLD = 0.5  // blocks — when we consider a segment endpoint reached
private const val DRIFT_THRESHOLD_SQ = 4.0         // 2 blocks² — trigger replan if drifted this far
private const val STUCK_TICKS_LIMIT = 40            // ~2s without progress → replan

// --- Physics-aware steering tuning ---
/** Below this dot(velocity, toTarget) with the target close, treat the waypoint as passed (overshoot). */
private const val PASSED_MAX_DIST_SQ = 1.5 * 1.5
/** Minimum horizontal speed² to trust the "passed" overshoot check (avoids jitter false-positives). */
private const val PASSED_MIN_SPEED_SQ = 0.08 * 0.08
/** Don't sprint unless the next waypoint is at least this far and roughly straight ahead. */
private const val SPRINT_MIN_DIST = 2.0
private const val SPRINT_ALIGN_COS = 0.7           // cos(~45°): only sprint when the upcoming turn is gentle
private const val TURN_VERY_SHARP_COS = -0.2       // cos(~100°): a hairpin
private const val BRAKE_DIST_VERY_SHARP = 1.4      // how close to a hairpin we start bleeding momentum
/** Only release forward to brake when actually moving near sprint speed — otherwise we'd just stall. */
private const val BRAKE_MIN_SPEED = 0.17

// --- Dynamic re-route (proactive validity scan) ---
private const val VALIDITY_CHECK_INTERVAL = 8      // ticks between forward validity scans
private const val VALIDITY_LOOKAHEAD = 6           // upcoming movements to re-verify
private const val VALIDITY_FAILS_TO_REPLAN = 2     // consecutive failing scans before we replan (debounce)

// --- Water / air handling ---
/** Surface for air once remaining air drops to this many ticks (max 300 → ~3 s of buffer left). */
private const val AIR_LOW_THRESHOLD = 60
/** How far up to look for a breathable surface before deciding surfacing is worthwhile. */
private const val SURFACE_SCAN_HEIGHT = 16

/**
 * Per-tick driver for path execution. Created fresh for each new [Path].
 *
 * This is the ONLY component that writes to MovementInputEvent/SprintEvent/RotationManager.
 * Calls [onReplan] when stuck or drift is detected; calls [onFinished] when the path is complete.
 */
class PathExecutor(
    private val path: Path,
    private val ctx: CalculationContext,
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
    private var validityCheckCooldown = VALIDITY_CHECK_INTERVAL
    private var invalidScans = 0

    /** True while we're interrupting the path to surface for air. */
    private var breathing = false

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

        // Don't drown: if air is running low underwater, suspend the path and surface for a breath.
        if (maybeBreathe(event)) {
            stuckTicks = 0
            lastPos = player.position()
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

        // Arrive normally, or when momentum has carried us past the waypoint (don't turn back for it).
        if (distSq < SEGMENT_ARRIVAL_THRESHOLD * SEGMENT_ARRIVAL_THRESHOLD || hasPassed(relative, distSq)) {
            advance()
            return
        }

        applySteering(event, target, upcomingTarget())
    }

    private fun stepMovement(event: MovementInputEvent) {
        // Anti-backtrack: if inertia already carried us past one or more flat waypoints, skip them
        // instead of steering back. Only safe for ground walk/diagonal (not jumps/digs/places).
        while (movementIndex < path.movements.size) {
            val mv = path.movements[movementIndex]
            if (mv.kind != MovementKind.WALK && mv.kind != MovementKind.DIAGONAL) break
            val center = mv.dest.toVec3d(0.5, 0.0, 0.5)
            val rel = center.subtract(player.position())
            val distSq = rel.x * rel.x + rel.z * rel.z
            if (distSq < SEGMENT_ARRIVAL_THRESHOLD * SEGMENT_ARRIVAL_THRESHOLD || hasPassed(rel, distSq)) {
                advanceMovement()
                // If skipping crossed into the next segment (or finished the path), hand control back.
                val seg = path.segments.getOrNull(segmentIndex)
                if (seg == null || seg.kind != SegmentKind.MOVEMENT_BY_MOVEMENT) return
            } else {
                break
            }
        }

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
                return
            }
        } else {
            stuckTicks = 0
        }
        lastPos = currentPos

        // Drift check: are we too far from the expected line?
        val seg = path.segments.getOrNull(segmentIndex)
        if (seg != null && seg.kind == SegmentKind.STRAIGHT_STRAFE) {
            val diff = currentPos.subtract(seg.to)
            if (diff.x * diff.x + diff.z * diff.z > DRIFT_THRESHOLD_SQ) {
                onReplan()
                return
            }
        }

        runValidityScan()
    }

    /**
     * Dynamic re-route: periodically re-verify the *upcoming* movements are still walkable.
     * The world changes under us (blocks, gravity, other players) — replan early instead of
     * blindly steering into a movement that just became impossible. Debounced over a couple of
     * scans so a transient (mid-jump/fall) read doesn't churn replans and stall us.
     */
    private fun runValidityScan() {
        if (validityCheckCooldown > 0) {
            validityCheckCooldown--
            return
        }
        validityCheckCooldown = VALIDITY_CHECK_INTERVAL
        if (upcomingMovementsValid()) {
            invalidScans = 0
            return
        }
        invalidScans++
        if (invalidScans >= VALIDITY_FAILS_TO_REPLAN) {
            invalidScans = 0
            onReplan()
        }
    }

    /**
     * Re-check movements strictly *ahead* of the current one. The current movement is mid-execution
     * (jumping, falling, mining) and can read as momentarily invalid, which must not trigger a replan.
     */
    private fun upcomingMovementsValid(): Boolean {
        val start = movementIndex + 1
        val end = minOf(start + VALIDITY_LOOKAHEAD, path.movements.size)
        for (i in start until end) {
            if (!path.movements[i].isStillValid(ctx)) return false
        }
        return true
    }

    // ---- Physics-aware steering core ----

    /**
     * Drive input + rotation toward [target], easing off before a sharp turn at [nextTarget] so
     * momentum doesn't overshoot the corner. Sprint is only enabled on long, roughly-straight runs.
     */
    private fun applySteering(event: MovementInputEvent, target: Vec3, nextTarget: Vec3?) {
        val pos = player.position()
        val rel = target.subtract(pos)
        val dist = sqrt(rel.x * rel.x + rel.z * rel.z)

        val degrees = getDegreesRelativeToView(rel, player.yRot)
        var input = getDirectionalInputForDegrees(event.directionalInput, degrees, deadAngle = 15.0f)

        val turnCos = turnAlignment(rel, target, nextTarget)

        // Only fully release forward for a genuine hairpin taken at speed — otherwise we'd stall.
        // Gentle/medium turns are handled purely by dropping sprint (below), which keeps us moving.
        val vel = player.deltaMovement
        val speedSq = vel.x * vel.x + vel.z * vel.z
        val hairpin = turnCos < TURN_VERY_SHARP_COS
        if (hairpin && dist < BRAKE_DIST_VERY_SHARP && speedSq > BRAKE_MIN_SPEED * BRAKE_MIN_SPEED) {
            input = DirectionalInput.NONE
        }
        event.directionalInput = input

        val yaw = Math.toDegrees(Math.atan2(-rel.x, rel.z)).toFloat()
        requestRotation(Rotation(yaw, 0f))

        wantSprint = canSprint && dist > SPRINT_MIN_DIST && turnCos > SPRINT_ALIGN_COS
    }

    /** Cosine of the turn angle at [target] (between the leg into it and the leg out to [next]). 1 = straight. */
    private fun turnAlignment(rel: Vec3, target: Vec3, next: Vec3?): Double {
        if (next == null) return 1.0
        val outX = next.x - target.x
        val outZ = next.z - target.z
        val inMag = sqrt(rel.x * rel.x + rel.z * rel.z)
        val outMag = sqrt(outX * outX + outZ * outZ)
        if (inMag < 1e-3 || outMag < 1e-3) return 1.0
        return (rel.x * outX + rel.z * outZ) / (inMag * outMag)
    }

    /** True if our velocity has already carried us past [target] (overshoot) while staying near it. */
    private fun hasPassed(rel: Vec3, distSq: Double): Boolean {
        if (distSq > PASSED_MAX_DIST_SQ) return false
        val vel = player.deltaMovement
        val speedSq = vel.x * vel.x + vel.z * vel.z
        if (speedSq < PASSED_MIN_SPEED_SQ) return false
        // Target is behind the direction we're actually moving.
        return rel.x * vel.x + rel.z * vel.z < 0.0
    }

    /** The waypoint after the current segment endpoint, used to anticipate the next turn. */
    private fun upcomingTarget(): Vec3? {
        val seg = path.segments.getOrNull(segmentIndex) ?: return null
        return when (seg.kind) {
            SegmentKind.STRAIGHT_STRAFE -> path.segments.getOrNull(segmentIndex + 1)?.to
            SegmentKind.MOVEMENT_BY_MOVEMENT ->
                path.movements.getOrNull(movementIndex + 1)?.dest?.toVec3d(0.5, 0.0, 0.5)
                    ?: path.segments.getOrNull(segmentIndex + 1)?.to
        }
    }

    // ---- Water: air management + fast swimming ----

    /**
     * Returns true if we're (or just started) surfacing for air, in which case the caller skips the
     * normal path step this tick. We only bother when a breathable surface is actually reachable
     * above us — in fully enclosed water there's nothing to do, so we let the path continue.
     */
    private fun maybeBreathe(event: MovementInputEvent): Boolean {
        val underwater = player.isUnderWater
        if (!breathing) {
            if (underwater && player.airSupply <= AIR_LOW_THRESHOLD && hasReachableSurface()) {
                breathing = true
            } else {
                return false
            }
        }
        // Resume the path once our head is out of the water (air refills instantly there).
        if (!underwater || player.airSupply >= player.maxAirSupply - 1) {
            breathing = false
            return false
        }
        surfaceForAir(event)
        return true
    }

    /** Swim straight up to the surface as fast as possible. */
    private fun surfaceForAir(event: MovementInputEvent) {
        requestRotation(Rotation(player.yRot, -90f))  // look straight up
        event.directionalInput = DirectionalInput(forwards = true, backwards = false, left = false, right = false)
        event.jump = true
        wantSprint = canSprint
        workingThisTick = true  // legitimately not making horizontal progress — don't count as stuck
    }

    /** Is there open air (a breathable surface) within [SURFACE_SCAN_HEIGHT] blocks above us? */
    private fun hasReachableSurface(): Boolean {
        val base = player.blockPosition()
        var y = base.y + 1
        repeat(SURFACE_SCAN_HEIGHT) {
            val p = BlockPos(base.x, y, base.z)
            if (!isWater(p)) {
                // First non-water column block: a surface only helps if we can put our head there.
                return isBlockPassable(p)
            }
            y++
        }
        return false
    }

    /**
     * Fast 1.13+ swimming: look along the travel vector (incl. vertical) and sprint so the client
     * enters the swimming pose and we move quickly toward [target] in 3D.
     */
    fun swimToward(target: Vec3, event: MovementInputEvent) {
        val rel = target.subtract(player.position())
        val horiz = sqrt(rel.x * rel.x + rel.z * rel.z)
        val yaw = Math.toDegrees(Math.atan2(-rel.x, rel.z)).toFloat()
        val pitch = (-Math.toDegrees(Math.atan2(rel.y, horiz))).toFloat().coerceIn(-90f, 90f)
        requestRotation(Rotation(yaw, pitch))

        val degrees = getDegreesRelativeToView(rel, player.yRot)
        event.directionalInput = getDirectionalInputForDegrees(event.directionalInput, degrees, deadAngle = 20.0f)
        wantSprint = canSprint  // sprint → swimming pose → fast swim along the look vector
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

    /** Steer toward [target], modifying [event] input and requesting rotation (physics-aware). */
    fun steerToward(target: Vec3, event: MovementInputEvent) {
        applySteering(event, target, upcomingTarget())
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

    /** Release all directional input this tick (e.g. after overshooting, let friction settle us). */
    fun releaseInput(event: MovementInputEvent) {
        event.directionalInput = DirectionalInput.NONE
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
