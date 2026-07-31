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

package net.ccbluex.liquidbounce.utils.navigation.pathing.exec

import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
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
import net.ccbluex.liquidbounce.utils.navigation.pathing.cost.NavCaps
import net.ccbluex.liquidbounce.utils.navigation.pathing.move.NavMove
import net.ccbluex.liquidbounce.utils.navigation.pathing.route.NavMountSteering
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavBlockClass
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavWorld
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** How following a path ended, or that it has not yet. */
enum class NavExecStatus {
    /** Still walking. */
    RUNNING,

    /** The end of the route was reached. */
    FINISHED,

    /** Something went wrong and the route should be recalculated. */
    NEEDS_REPLAN,
}

/**
 * Drives the player along a [NavPath], one tick at a time.
 *
 * This is the only component in the engine that writes movement input or requests rotations, and it
 * does so strictly through [MovementInputEvent], [SprintEvent] and [RotationManager] — the player's
 * velocity is never written directly and no movement packets are forged. Everything here is
 * something a person could do with a keyboard.
 *
 * The steering is deliberately physics-aware rather than a naive "face the waypoint and hold W":
 * momentum carries a sprinting player well past a block boundary, so the executor skips waypoints
 * inertia already took it past, eases off before hairpins, and only sprints down runs that are
 * actually straight. Getting this wrong looks like a bot bouncing off corners.
 */
@Suppress("TooManyFunctions")
class GroundExecutor(
    private val path: NavPath,
    private val caps: NavCaps,
    private val owner: ClientModule,
    private val rotations: RotationsValueGroup,
) {

    /** Index of the move currently being executed. */
    var moveIndex: Int = 0
        private set

    private var wantSprint = false
    private var stuckTicks = 0
    private var lastPosition: Vec3 = player.position()

    /** Set while mining or building, when standing still is the correct thing to be doing. */
    private var working = false

    /** Cursor into the navigation cache, used by the line-of-sight checks that smooth the route. */
    private val reader = NavWorld.reader()

    /**
     * The entity whose physics actually govern travel.
     *
     * While riding, that is the animal: a passenger's own `onGround` is never updated and its
     * velocity stays near zero, so reading them off the player makes a mounted route look
     * permanently airborne and motionless. Landing would never be detected and every waypoint
     * would look like it had been overshot.
     */
    private val mover: Entity get() = player.vehicle ?: player

    private fun isOnGround(): Boolean = mover.onGround()

    private fun velocity(): Vec3 = mover.deltaMovement

    /** True while surfacing for air, which suspends the route. */
    private var breathing = false

    /**
     * Whether the boat is under way rather than coming about.
     *
     * Kept across ticks so the decision has hysteresis: without it the boat stutters in and out of
     * thrust whenever its heading error sits near the threshold.
     */
    private var boatCruising = false

    /** How far along the route we are, 0..1, for the debug overlay. */
    val progress: Float
        get() = if (path.moveCount == 0) 1f else moveIndex.toFloat() / path.moveCount

    /** The position currently being steered toward, if any. */
    fun currentTarget(): Vec3? =
        if (moveIndex < path.moveCount) path.centerAt(moveIndex + 1) else null

    // -----------------------------------------------------------------------
    //  Tick entry points
    // -----------------------------------------------------------------------

    fun tick(event: MovementInputEvent): NavExecStatus {
        wantSprint = false
        working = false
        // Chunks can be swapped out under a long-lived cursor; a tick is a cheap enough granularity.
        reader.invalidate()

        if (moveIndex >= path.moveCount) return NavExecStatus.FINISHED

        // Drowning beats any route. Suspend and come up for air.
        if (maybeSurfaceForAir(event)) {
            resetStuck()
            return NavExecStatus.RUNNING
        }

        skipWaypointsAlreadyPassed()
        if (moveIndex >= path.moveCount) return NavExecStatus.FINISHED

        val status = driveCurrentMove(event)
        if (status != NavExecStatus.RUNNING) return status

        return updateStuckDetection()
    }

    fun onSprint(event: SprintEvent) {
        // Sprinting is the rider's own state and does nothing for the animal underneath.
        if (player.isPassenger) return
        if (!wantSprint || !event.directionalInput.isMoving) return
        if (event.source == SprintEvent.Source.MOVEMENT_TICK || event.source == SprintEvent.Source.INPUT) {
            event.sprint = true
        }
    }

    // -----------------------------------------------------------------------
    //  Move dispatch
    // -----------------------------------------------------------------------

    private fun driveCurrentMove(event: MovementInputEvent): NavExecStatus {
        val target = path.centerAt(moveIndex + 1)

        // A boat overrides the move kind entirely. It cannot jump, climb, dig or build, and on water
        // the planner emits swim moves — which are driven from the player's own yaw and so would
        // never reach the hull-relative steering below. Every kind reduces to the same thing: point
        // the hull at the next waypoint and go.
        val boat = player.vehicle as? AbstractBoat
        if (boat != null) {
            // A boat turns far too slowly to be handed one block-centre waypoint at a time: the
            // route's ninety-degree corners are shapes it cannot trace. Aiming at the furthest
            // waypoint still in open water turns the lattice into the long straights it actually
            // sails well.
            val through = furthestOpenWaterWaypoint()
            steerBoat(event, boat, path.centerAt(through + 1))

            if (!hasArrivedAt(path.centerAt(through + 1)) && !hasOvershot(path.centerAt(through + 1))) {
                return NavExecStatus.RUNNING
            }
            moveIndex = through + 1
            resetStuck()
            return if (moveIndex >= path.moveCount) NavExecStatus.FINISHED else NavExecStatus.RUNNING
        }

        return when (path.kindAt(moveIndex)) {
            NavMove.WALK, NavMove.DIAGONAL -> driveFlatRun(event)

            NavMove.DESCEND, NavMove.FALL -> driveDrop(event, target)

            NavMove.ASCEND -> {
                steer(event, target)
                // Jump only once we are close enough that the hitbox will clear the step.
                if (horizontalDistanceTo(target) < ASCEND_JUMP_DISTANCE && isOnGround()) {
                    event.jump = true
                }
                advanceIfArrived(target)
            }

            NavMove.PARKOUR -> drivePakour(event, target)

            NavMove.CLIMB -> {
                steer(event, target)
                if (target.y > player.y) event.jump = true
                advanceIfArrived(target)
            }

            NavMove.SWIM -> {
                swimToward(event, target)
                advanceIfArrived(target)
            }

            NavMove.DIG -> driveDig(event, target)
            NavMove.DIG_DOWN -> driveDigDown(event, target)
            NavMove.DIG_UP -> driveDigUp(event, target)
            NavMove.PILLAR -> drivePillar(event, target)
            NavMove.PLACE -> drivePlace(event, target)

            else -> steerAndAdvance(event, target)
        }
    }

    private fun steerAndAdvance(event: MovementInputEvent, target: Vec3): NavExecStatus {
        steer(event, target)
        return advanceIfArrived(target)
    }

    /**
     * Walks a run of level steps by heading for the furthest one still in clear line of sight.
     *
     * A route is a chain of block centres, and steering at each in turn makes the player trace the
     * staircase the grid produced — a visible zigzag with a turn at every block, which is both slow
     * and unmistakably robotic. Aiming at the far end of a straight run instead cuts the corners,
     * so an open diagonal is walked as one smooth line.
     *
     * It also removes the stutter after a drop: rather than turning back for a waypoint momentum
     * carried us past, we simply pick the next one that is genuinely ahead.
     */
    private fun driveFlatRun(event: MovementInputEvent): NavExecStatus {
        val through = furthestReachableInRun()
        val target = path.centerAt(through + 1)

        // The turn that matters is the one at the far end of the smoothed segment, not at the
        // waypoints we are cutting across.
        steer(event, target, path.centerAtOrNull(through + 2))

        if (!hasArrivedAt(target) && !hasOvershot(target)) return NavExecStatus.RUNNING

        moveIndex = through + 1
        resetStuck()
        return if (moveIndex >= path.moveCount) NavExecStatus.FINISHED else NavExecStatus.RUNNING
    }

    /**
     * Walks off a ledge and rides the drop out.
     *
     * Stepping off at speed always carries the player past the landing column — that is just
     * momentum, not an error. Steering at the target regardless makes the character spin around in
     * mid-air to chase a point behind it, then walk back, throwing away about a second every ledge.
     * So once the target is behind us we stop steering at it and simply let the fall finish.
     *
     * Landing is judged by height and footing rather than by horizontal distance, because where we
     * land horizontally is exactly what momentum is allowed to change. Overshooting onto the next
     * waypoint is fine: the level-run skip picks that up on the following tick.
     */
    private fun driveDrop(event: MovementInputEvent, target: Vec3): NavExecStatus {
        if (isTargetBehind(target)) {
            releaseInput(event)
        } else {
            steer(event, target, path.centerAtOrNull(moveIndex + 2))
        }

        if (!hasLandedAt(target)) return NavExecStatus.RUNNING

        moveIndex++
        resetStuck()
        return if (moveIndex >= path.moveCount) NavExecStatus.FINISHED else NavExecStatus.RUNNING
    }

    /** Have we come to rest at the height this drop was aiming for? */
    private fun hasLandedAt(target: Vec3): Boolean {
        val position = player.position()
        if (position.y > target.y + DROP_LANDED_TOLERANCE) return false
        if (!isOnGround()) return false
        // Beyond this the drop went somewhere the route did not intend, and drift detection should
        // ask for a new one rather than us pretending it worked.
        return horizontalDistanceSq(position, target) < DROP_LANDING_RADIUS * DROP_LANDING_RADIUS
    }

    /**
     * Index of the last move in the current level run whose destination we can walk to in a
     * straight line, starting from [moveIndex].
     */
    private fun furthestReachableInRun(): Int {
        val runY = path.yAt(moveIndex + 1)
        val from = player.position()
        var best = moveIndex

        var probe = moveIndex + 1
        while (probe < path.moveCount && probe - moveIndex < MAX_LOOKAHEAD) {
            val kind = path.kindAt(probe)
            if (kind != NavMove.WALK && kind != NavMove.DIAGONAL) break
            if (path.yAt(probe + 1) != runY) break
            if (!isStraightWalkable(from, path.centerAt(probe + 1), runY)) break
            best = probe
            probe++
        }
        return best
    }

    /**
     * Can the player walk the straight line between two points without clipping anything?
     *
     * Samples the segment and checks the four block columns the 0.6-wide hitbox can touch at each
     * sample: feet clear, head clear, something to stand on. Reads come from the navigation cache,
     * so this is a handful of array accesses rather than collision queries.
     */
    private fun isStraightWalkable(from: Vec3, to: Vec3, runY: Int): Boolean {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val distance = sqrt(dx * dx + dz * dz)
        if (distance < 1.0E-3) return true

        val steps = (distance / SMOOTHING_SAMPLE_STEP).toInt() + 1
        for (step in 1..steps) {
            val t = step.toDouble() / steps
            val sampleX = from.x + dx * t
            val sampleZ = from.z + dz * t

            for (cornerX in CORNER_OFFSETS) {
                for (cornerZ in CORNER_OFFSETS) {
                    val blockX = Math.floor(sampleX + cornerX).toInt()
                    val blockZ = Math.floor(sampleZ + cornerZ).toInt()
                    if (!isColumnWalkable(blockX, runY, blockZ)) return false
                }
            }
        }
        return true
    }

    private fun isColumnWalkable(x: Int, y: Int, z: Int): Boolean =
        NavBlockClass.isPassable(reader.navClass(x, y, z)) &&
            NavBlockClass.isPassable(reader.navClass(x, y + 1, z)) &&
            NavBlockClass.isStandable(reader.navClass(x, y - 1, z))

    private fun drivePakour(event: MovementInputEvent, target: Vec3): NavExecStatus {
        steer(event, target)
        // Sprint is what makes the jump reach; take off from the last solid block.
        wantSprint = caps.canSprint
        if (isOnGround() && horizontalDistanceTo(target) > PARKOUR_MIN_JUMP_DISTANCE) {
            event.jump = true
        }
        return advanceIfArrived(target)
    }

    // -----------------------------------------------------------------------
    //  Mining and building
    // -----------------------------------------------------------------------

    private fun driveDig(event: MovementInputEvent, target: Vec3): NavExecStatus {
        val destination = path.blockAt(moveIndex + 1)
        // Clear the head block first: standing under an overhang and mining the floor block leaves
        // us unable to step in.
        if (!clearBlock(destination.above())) return NavExecStatus.RUNNING
        if (!clearBlock(destination)) return NavExecStatus.RUNNING

        return steerAndAdvance(event, target)
    }

    private fun driveDigDown(event: MovementInputEvent, target: Vec3): NavExecStatus {
        releaseInput(event)
        if (!clearBlock(path.blockAt(moveIndex + 1))) return NavExecStatus.RUNNING
        return advanceIfArrived(target)
    }

    private fun driveDigUp(event: MovementInputEvent, target: Vec3): NavExecStatus {
        releaseInput(event)
        val ceiling = path.blockAt(moveIndex).above().above()
        if (!clearBlock(ceiling)) return NavExecStatus.RUNNING
        return drivePillar(event, target)
    }

    private fun drivePillar(event: MovementInputEvent, target: Vec3): NavExecStatus {
        releaseInput(event)
        working = true

        // Jump first, then place into the gap underneath at the top of the arc.
        if (isOnGround()) {
            event.jump = true
            return NavExecStatus.RUNNING
        }
        if (velocity().y > 0.0) return NavExecStatus.RUNNING

        val support = path.blockAt(moveIndex + 1).below()
        if (!placeBlock(support)) return NavExecStatus.RUNNING

        return advanceIfArrived(target)
    }

    private fun drivePlace(event: MovementInputEvent, target: Vec3): NavExecStatus {
        val support = path.blockAt(moveIndex + 1).below()
        if (!placeBlock(support)) {
            working = true
            return NavExecStatus.RUNNING
        }
        return steerAndAdvance(event, target)
    }

    /**
     * Mines [pos] until it is gone. Returns true once the way is clear.
     *
     * Returns false while still working, or when the block simply cannot be broken — in which case
     * the route is wrong and the stuck detector will call for a replan.
     */
    private fun clearBlock(pos: BlockPos): Boolean {
        val state = pos.state ?: return false
        if (state.isAir) return true
        if (!caps.allowBreak) return false

        working = true

        // Only one dig may be active across the client at a time; starting a second one is the
        // cross-module conflict SpeedMine's arbitration exists to prevent. Standing still until it
        // finishes costs a moment, whereas two competing digs cost the block.
        if (isSomeoneElseDigging(pos)) return false
        NavHotbar.bestDigTool(state)?.let { slot ->
            SilentHotbar.selectSlotSilently(owner, slot, SLOT_RESET_TICKS)
        }

        val center = Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        val eye = player.eyePosition
        requestRotation(Rotation.lookingAt(center, eye))
        doBreak(BlockHitResult(center, faceToward(center, eye), pos, false), swingMode = SwingMode.DO_NOT_HIDE)

        return pos.state?.isAir == true
    }

    /**
     * Is another module already mining something other than [pos]?
     *
     * SpeedMine reacts to what the player clicks, so the realistic clash is it working on one block
     * while the route wants another. Both digs would then be live at once, which is exactly the
     * state its arbitration with AutoCrystal is built to avoid.
     */
    private fun isSomeoneElseDigging(pos: BlockPos): Boolean {
        if (!ModuleSpeedMine.running) return false
        val other = ModuleSpeedMine.activeDigPos ?: return false
        return other != pos
    }

    /** Places a building block at [pos]. Returns true once something solid is there. */
    private fun placeBlock(pos: BlockPos): Boolean {
        val existing = pos.state
        if (existing != null && !existing.isAir && !existing.canBeReplaced()) return true
        if (!caps.allowPlace) return false

        val slot = NavHotbar.buildingBlock() ?: return false
        working = true
        SilentHotbar.selectSlotSilently(owner, slot, SLOT_RESET_TICKS)

        val target = findBestBlockPlacementTarget(
            pos,
            BlockPlacementTargetFindingOptions(
                BlockOffsetOptions.Default,
                FaceHandlingOptions(CenterTargetPositionFactory),
                stackToPlaceWith = slot.itemStack,
                PlayerLocationOnPlacement(position = player.position()),
            ),
        ) ?: return false

        requestRotation(target.rotation)
        doPlacement(target.blockHitResult, hand = slot.useHand, swingMode = SwingMode.DO_NOT_HIDE)

        val after = pos.state
        return after != null && !after.isAir && !after.canBeReplaced()
    }

    /** Block face closest to the eye, so the break packet carries a plausible hit result. */
    private fun faceToward(center: Vec3, eye: Vec3): Direction {
        val dx = eye.x - center.x
        val dy = eye.y - center.y
        val dz = eye.z - center.z
        val ax = abs(dx)
        val ay = abs(dy)
        val az = abs(dz)
        return when {
            ax >= ay && ax >= az -> if (dx >= 0) Direction.EAST else Direction.WEST
            ay >= az -> if (dy >= 0) Direction.UP else Direction.DOWN
            else -> if (dz >= 0) Direction.SOUTH else Direction.NORTH
        }
    }

    // -----------------------------------------------------------------------
    //  Steering
    // -----------------------------------------------------------------------

    /**
     * Points the player at [target] and sets the input that gets them there.
     *
     * Sprint is withheld on anything but a long, roughly straight run, and forward is released
     * entirely only for a genuine hairpin taken at speed — braking on gentle turns just stalls.
     */
    private fun steer(
        event: MovementInputEvent,
        target: Vec3,
        nextTarget: Vec3? = path.centerAtOrNull(moveIndex + 2),
    ) {
        val position = player.position()
        val relative = target.subtract(position)
        val distance = sqrt(relative.x * relative.x + relative.z * relative.z)

        val degrees = getDegreesRelativeToView(relative, player.yRot)
        var input = getDirectionalInputForDegrees(event.directionalInput, degrees, deadAngle = STEER_DEAD_ANGLE)

        val turn = turnAlignment(relative, target, nextTarget)
        val velocity = velocity()
        val speedSq = velocity.x * velocity.x + velocity.z * velocity.z

        if (turn < HAIRPIN_COS && distance < HAIRPIN_BRAKE_DISTANCE && speedSq > BRAKE_MIN_SPEED * BRAKE_MIN_SPEED) {
            input = DirectionalInput.NONE
        }
        event.directionalInput = input

        requestRotation(Rotation(yawToward(relative), 0f))
        wantSprint = caps.canSprint && distance > SPRINT_MIN_DISTANCE && turn > SPRINT_ALIGN_COS
    }

    /**
     * Steers a boat, which is nothing like steering a body.
     *
     * A boat ignores where its passenger is looking entirely. It turns by the left and right keys,
     * which feed its own rotation, and it thrusts along its own hull rather than along the camera.
     * Deriving input from the player's yaw — the right answer for a walking body and for a horse —
     * therefore drives a boat wherever the camera happens to point, which is exactly the symptom.
     *
     * Turning is separated from thrust: a boat pivots far more readily while it is not already
     * charging forwards, so it lines up first and only then accelerates.
     */
    private fun steerBoat(event: MovementInputEvent, boat: AbstractBoat, target: Vec3) {
        val relative = target.subtract(player.position())
        val offBy = Mth.wrapDegrees(yawToward(relative) - boat.yRot)

        // The turn keys accelerate the boat's rotation rather than setting it, and that rotation
        // bleeds off only slowly - about a tenth per tick, so releasing the key still leaves roughly
        // nine times the current rate left to turn through. Steering on the present error alone
        // therefore always overshoots and then corrects back, which is the weaving. Aim at where the
        // heading will actually come to rest instead.
        val turnRate = Mth.wrapDegrees(boat.yRot - boat.yRotO)
        val settlingError = offBy - turnRate * BOAT_TURN_SETTLE

        // Yaw grows clockwise and the right key is what increases the boat's, so a positive error
        // is corrected by steering right.
        val turnRight = settlingError > BOAT_ALIGNED_DEGREES
        val turnLeft = settlingError < -BOAT_ALIGNED_DEGREES

        // Turn on the spot, then travel. Thrusting mid-turn drags the boat through a wide arc it
        // never settles out of; stopping to come about is both faster and far steadier. The two
        // thresholds give it hysteresis so it does not stutter between the two at the boundary.
        val absError = abs(offBy)
        boatCruising = if (boatCruising) {
            absError < BOAT_KEEP_THRUST_DEGREES
        } else {
            absError < BOAT_START_THRUST_DEGREES
        }

        event.directionalInput = DirectionalInput(
            forwards = boatCruising && !shouldCoastIntoTurn(boat, target),
            backwards = false,
            left = turnLeft,
            right = turnRight,
        )
        wantSprint = false

        // The camera does not steer a boat, but pointing it along the route keeps the view sensible
        // and the server-side rotation consistent with where we are going.
        requestRotation(Rotation(yawToward(relative), 0f))
    }

    /**
     * Should thrust be released so the boat arrives at a turn already slowing?
     *
     * A boat glides a long way after the key is let go — its speed decays about as slowly as its
     * rotation does. Arriving at a corner still under power means sailing straight past it and then
     * fighting back, so the throttle comes off early whenever a real turn is waiting at the
     * waypoint ahead.
     */
    private fun shouldCoastIntoTurn(boat: AbstractBoat, target: Vec3): Boolean {
        val next = path.centerAtOrNull(moveIndex + 2) ?: return false

        val turn = abs(
            Mth.wrapDegrees(
                yawToward(next.subtract(target)) - yawToward(target.subtract(player.position())),
            ),
        )
        if (turn < BOAT_COAST_TURN_DEGREES) return false

        // Distance the hull will still cover on momentum alone, from the same geometric decay the
        // rotation uses.
        val speed = sqrt(boat.deltaMovement.x * boat.deltaMovement.x + boat.deltaMovement.z * boat.deltaMovement.z)
        val glide = speed * BOAT_GLIDE_TICKS
        return horizontalDistanceTo(target) < glide
    }

    /**
     * Index of the furthest waypoint reachable in a straight line over open water.
     *
     * The water equivalent of the level-run smoothing walking uses, and for a stronger reason: a
     * body can afford to trace corners, a boat cannot turn tightly enough to.
     */
    private fun furthestOpenWaterWaypoint(): Int {
        val from = player.position()
        var best = moveIndex

        var probe = moveIndex + 1
        while (probe < path.moveCount && probe - moveIndex < BOAT_LOOKAHEAD) {
            if (!isOpenWaterLine(from, path.centerAt(probe + 1), path.yAt(probe + 1))) break
            best = probe
            probe++
        }
        return best
    }

    /** Is the straight line between two points clear water the whole way across the hull's width? */
    private fun isOpenWaterLine(from: Vec3, to: Vec3, y: Int): Boolean {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val distance = sqrt(dx * dx + dz * dz)
        if (distance < 1.0E-3) return true

        val radius = caps.bodyColumnRadius
        val steps = (distance / SMOOTHING_SAMPLE_STEP).toInt() + 1
        for (step in 1..steps) {
            val t = step.toDouble() / steps
            val sampleX = Math.floor(from.x + dx * t).toInt()
            val sampleZ = Math.floor(from.z + dz * t).toInt()

            for (offsetX in -radius..radius) {
                for (offsetZ in -radius..radius) {
                    // A hull needs a clear surface, not something to stand on, so the test is
                    // passability rather than the walkable-column check the ground planner uses.
                    if (!NavBlockClass.isPassable(reader.navClass(sampleX + offsetX, y, sampleZ + offsetZ))) {
                        return false
                    }
                }
            }
        }
        return true
    }

    /** Swims toward [target] in three dimensions, which needs pitch as well as yaw. */
    private fun swimToward(event: MovementInputEvent, target: Vec3) {
        val relative = target.subtract(player.position())
        val horizontal = sqrt(relative.x * relative.x + relative.z * relative.z)
        val pitch = (-Math.toDegrees(atan2(relative.y, horizontal))).toFloat().coerceIn(-90f, 90f)
        requestRotation(Rotation(yawToward(relative), pitch))

        val degrees = getDegreesRelativeToView(relative, player.yRot)
        event.directionalInput = getDirectionalInputForDegrees(event.directionalInput, degrees, deadAngle = 20f)
        // Sprinting underwater is what puts the player into the swimming pose, which is much faster.
        wantSprint = caps.canSprint
        if (relative.y > SWIM_RISE_THRESHOLD) event.jump = true
    }

    private fun yawToward(relative: Vec3): Float =
        Math.toDegrees(atan2(-relative.x, relative.z)).toFloat()

    /**
     * Cosine of the angle between the leg into [target] and the leg out of it. One means straight
     * on, negative means doubling back.
     */
    private fun turnAlignment(relative: Vec3, target: Vec3, next: Vec3?): Double {
        if (next == null) return 1.0
        val outX = next.x - target.x
        val outZ = next.z - target.z
        val inMagnitude = sqrt(relative.x * relative.x + relative.z * relative.z)
        val outMagnitude = sqrt(outX * outX + outZ * outZ)
        if (inMagnitude < 1.0E-3 || outMagnitude < 1.0E-3) return 1.0
        return (relative.x * outX + relative.z * outZ) / (inMagnitude * outMagnitude)
    }

    private fun releaseInput(event: MovementInputEvent) {
        event.directionalInput = DirectionalInput.NONE
        wantSprint = false
    }

    private fun requestRotation(rotation: Rotation) {
        val target = rotations.toRotationTarget(rotation, considerInventory = false)

        // Silent correction does not only hide the rotation, it also rewrites movement input to
        // compensate for the gap between camera and target. That is right for a body, whose input is
        // read relative to where it looks - but a boat's left and right are a rudder, not a
        // sidestep, so any rewriting of them corrupts the steering outright. Strict keeps the
        // rotation hidden without touching input, which is what a boat needs.
        if (player.vehicle is AbstractBoat) {
            RotationManager.setRotationTarget(
                withCorrection(target, MovementCorrection.STRICT),
                Priority.IMPORTANT_FOR_USAGE_1,
                owner,
            )
            return
        }

        // A ridden animal is steered by the rider's real head yaw, so a silent rotation - which only
        // changes what the server is told - leaves it following the untouched camera. The mixin on
        // the mount's own steering fixes that without disturbing the view; only when it is switched
        // off does the camera itself have to turn.
        val needsVisibleCamera = player.isPassenger &&
            !NavMountSteering.enabled &&
            !target.movementCorrection.usesVisibleCamera()

        val effective = if (needsVisibleCamera) {
            withCorrection(target, MovementCorrection.CHANGE_LOOK)
        } else {
            target
        }

        RotationManager.setRotationTarget(effective, Priority.IMPORTANT_FOR_USAGE_1, owner)
    }

    /**
     * The same target under a different movement correction.
     *
     * Rebuilt field by field rather than by adding an override to [RotationsValueGroup], because
     * that method is overridden elsewhere and widening its signature would break those callers for
     * the sake of one consumer.
     */
    private fun withCorrection(target: RotationTarget, correction: MovementCorrection) = RotationTarget(
        target.rotation,
        target.entity,
        target.processors,
        target.ticksUntilReset,
        target.resetThreshold,
        target.considerInventory,
        correction,
        target.whenReached,
    )

    // -----------------------------------------------------------------------
    //  Arrival and overshoot
    // -----------------------------------------------------------------------

    /**
     * Advances once the waypoint is either reached or already behind us.
     *
     * A boat carries far more momentum than a body and cannot stop on a block centre, so requiring
     * arrival alone would leave it circling a waypoint it has already sailed past.
     */
    private fun advanceIfReached(target: Vec3): NavExecStatus {
        if (!hasArrivedAt(target) && !hasOvershot(target)) return NavExecStatus.RUNNING
        moveIndex++
        resetStuck()
        return if (moveIndex >= path.moveCount) NavExecStatus.FINISHED else NavExecStatus.RUNNING
    }

    private fun advanceIfArrived(target: Vec3): NavExecStatus {
        if (!hasArrivedAt(target)) return NavExecStatus.RUNNING
        moveIndex++
        resetStuck()
        return if (moveIndex >= path.moveCount) NavExecStatus.FINISHED else NavExecStatus.RUNNING
    }

    private fun hasArrivedAt(target: Vec3): Boolean {
        val position = player.position()
        val dx = target.x - position.x
        val dz = target.z - position.z
        if (dx * dx + dz * dz > ARRIVAL_DISTANCE * ARRIVAL_DISTANCE) return false
        // Vertical tolerance keeps a mid-fall tick from counting as arrival at the block below.
        return abs(target.y - position.y) < ARRIVAL_HEIGHT
    }

    /**
     * Drops waypoints that momentum already carried the player past.
     *
     * Steering back to a block centre that is now behind us produces the stutter that makes a bot
     * obvious — most visibly right after a drop, where the landing throws us a block or so beyond
     * the waypoint we were aiming at. Besides the overshoot test, a waypoint is abandoned whenever
     * the one after it is already closer, which is the general "we are past this" condition.
     *
     * Only level walking steps are skipped: jumps, drops and anything that changes the world have to
     * be executed in order.
     */
    private fun skipWaypointsAlreadyPassed() {
        while (moveIndex < path.moveCount) {
            val kind = path.kindAt(moveIndex)
            if (kind != NavMove.WALK && kind != NavMove.DIAGONAL) return

            val target = path.centerAt(moveIndex + 1)
            val passed = hasArrivedAt(target) || hasOvershot(target) || isNextWaypointCloser()
            if (!passed) return
            moveIndex++
            resetStuck()
        }
    }

    /** True when the waypoint after the current one is already the nearer of the two. */
    private fun isNextWaypointCloser(): Boolean {
        if (moveIndex + 2 >= path.size) return false
        // Only meaningful while the run stays level; across a drop the comparison is misleading.
        if (path.kindAt(moveIndex + 1) != NavMove.WALK && path.kindAt(moveIndex + 1) != NavMove.DIAGONAL) {
            return false
        }

        val position = player.position()
        return horizontalDistanceSq(position, path.centerAt(moveIndex + 2)) <
            horizontalDistanceSq(position, path.centerAt(moveIndex + 1))
    }

    private fun horizontalDistanceSq(from: Vec3, to: Vec3): Double {
        val dx = to.x - from.x
        val dz = to.z - from.z
        return dx * dx + dz * dz
    }

    /**
     * Is this waypoint behind us, and near enough that skipping it is safe?
     *
     * The distance cap matters here: without it, a waypoint far off to one side would count as
     * "behind" the moment we turned, and the whole route would unravel.
     */
    private fun hasOvershot(target: Vec3): Boolean {
        val position = player.position()
        val dx = target.x - position.x
        val dz = target.z - position.z
        if (dx * dx + dz * dz > OVERSHOOT_MAX_DISTANCE * OVERSHOOT_MAX_DISTANCE) return false
        return isTargetBehind(target)
    }

    /** Is the target behind the direction we are actually travelling, at any distance? */
    private fun isTargetBehind(target: Vec3): Boolean {
        val position = player.position()
        val velocity = velocity()
        val speedSq = velocity.x * velocity.x + velocity.z * velocity.z
        if (speedSq < OVERSHOOT_MIN_SPEED * OVERSHOOT_MIN_SPEED) return false

        val dx = target.x - position.x
        val dz = target.z - position.z
        return dx * velocity.x + dz * velocity.z < 0.0
    }

    private fun horizontalDistanceTo(target: Vec3): Double {
        val position = player.position()
        val dx = target.x - position.x
        val dz = target.z - position.z
        return sqrt(dx * dx + dz * dz)
    }

    // -----------------------------------------------------------------------
    //  Failure detection
    // -----------------------------------------------------------------------

    private fun updateStuckDetection(): NavExecStatus {
        val position = player.position()

        // Mining and building legitimately stand still; that is not being stuck.
        if (working) {
            resetStuck()
            return NavExecStatus.RUNNING
        }

        if (position.distanceToSqr(lastPosition) < STUCK_MOVEMENT_EPSILON) {
            stuckTicks++
            if (stuckTicks >= STUCK_TICKS_LIMIT) {
                resetStuck()
                return NavExecStatus.NEEDS_REPLAN
            }
        } else {
            stuckTicks = 0
        }
        lastPosition = position

        // Drifting far off the route means the world moved under us, or a jump missed.
        val target = path.centerAt(moveIndex + 1)
        val dx = target.x - position.x
        val dz = target.z - position.z
        if (dx * dx + dz * dz > DRIFT_LIMIT * DRIFT_LIMIT) return NavExecStatus.NEEDS_REPLAN

        return NavExecStatus.RUNNING
    }

    private fun resetStuck() {
        stuckTicks = 0
        lastPosition = player.position()
    }

    // -----------------------------------------------------------------------
    //  Air
    // -----------------------------------------------------------------------

    /** Returns true while the route is suspended to come up for air. */
    private fun maybeSurfaceForAir(event: MovementInputEvent): Boolean {
        val underwater = player.isUnderWater
        if (!breathing) {
            if (!underwater || player.airSupply > AIR_LOW_THRESHOLD) return false
            breathing = true
        }
        if (!underwater || player.airSupply >= player.maxAirSupply - 1) {
            breathing = false
            return false
        }

        requestRotation(Rotation(player.yRot, -90f))
        event.directionalInput = DirectionalInput(forwards = true, backwards = false, left = false, right = false)
        event.jump = true
        wantSprint = caps.canSprint
        working = true
        return true
    }

    private companion object {
        /** Horizontal distance at which a waypoint counts as reached. */
        const val ARRIVAL_DISTANCE = 0.55

        /** Vertical tolerance for arrival, so a fall in progress is not mistaken for landing. */
        const val ARRIVAL_HEIGHT = 1.2

        /** Beyond this from the route, something went wrong enough to replan. */
        const val DRIFT_LIMIT = 2.5

        /** Roughly two seconds of no movement. */
        const val STUCK_TICKS_LIMIT = 40
        const val STUCK_MOVEMENT_EPSILON = 0.01

        /** Only skip a waypoint we are still near; otherwise we would skip the whole route. */
        const val OVERSHOOT_MAX_DISTANCE = 2.0

        /** How close to the target height counts as having finished a drop. */
        const val DROP_LANDED_TOLERANCE = 0.35

        /** Momentum may carry us this far past a landing column before the drop counts as botched. */
        const val DROP_LANDING_RADIUS = 2.2

        /** Waypoints of a level run to consider merging into one straight line. */
        const val MAX_LOOKAHEAD = 12

        /** Spacing of line-of-sight samples along a smoothed segment, in blocks. */
        const val SMOOTHING_SAMPLE_STEP = 0.4

        /** Half-width of the player hitbox, so smoothing checks the corners it can clip. */
        val CORNER_OFFSETS = doubleArrayOf(-0.31, 0.31)

        /** Below this speed the velocity direction is noise, not travel. */
        const val OVERSHOOT_MIN_SPEED = 0.08

        const val SPRINT_MIN_DISTANCE = 2.0

        /** cos(45 degrees): sprint only into gentle turns. */
        const val SPRINT_ALIGN_COS = 0.7

        /** cos(100 degrees): a genuine doubling-back. */
        const val HAIRPIN_COS = -0.2
        const val HAIRPIN_BRAKE_DISTANCE = 1.4

        /** Releasing forward below sprint speed stalls rather than brakes. */
        const val BRAKE_MIN_SPEED = 0.17

        const val STEER_DEAD_ANGLE = 15.0f

        /** Jump this close to the step so the hitbox clears it. */
        const val ASCEND_JUMP_DISTANCE = 1.2

        /** Take off while there is still gap left to clear. */
        const val PARKOUR_MIN_JUMP_DISTANCE = 1.0

        /** Rise threshold before adding jump while swimming upward. */
        const val SWIM_RISE_THRESHOLD = 0.3

        /** Close enough to the heading that steering further would just weave. */
        const val BOAT_ALIGNED_DEGREES = 3.0f

        /**
         * How much further a boat turns after the key is released, as a multiple of its current
         * turn rate.
         *
         * Its rotation decays by about a tenth each tick, so the tail sums to roughly nine times
         * whatever it is turning at now. Ignoring that is what makes bang-bang steering weave.
         */
        const val BOAT_TURN_SETTLE = 9.0f

        /** Come about first: only start moving once the heading is genuinely lined up. */
        const val BOAT_START_THRUST_DEGREES = 10.0f

        /** Keep going through this much error before stopping to turn again, so it does not stutter. */
        const val BOAT_KEEP_THRUST_DEGREES = 30.0f

        /** Waypoints of open water to merge into one straight leg. */
        const val BOAT_LOOKAHEAD = 24

        /** A corner sharper than this is worth arriving at slowly. */
        const val BOAT_COAST_TURN_DEGREES = 25.0

        /**
         * Ticks of glide left in a boat once thrust is released.
         *
         * Its speed bleeds off at much the same rate as its rotation, so a boat under way covers a
         * surprising distance after the key is let go — far enough to sail straight through a
         * corner it was supposed to take.
         */
        const val BOAT_GLIDE_TICKS = 9.0

        /** Surface once under three seconds of air remain. */
        const val AIR_LOW_THRESHOLD = 60

        const val SLOT_RESET_TICKS = 4
    }
}
