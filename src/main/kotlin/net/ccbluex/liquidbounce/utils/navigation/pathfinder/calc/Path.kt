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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc

import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.Movement
import net.minecraft.world.phys.Vec3

/**
 * A segment is either:
 * - STRAIGHT_STRAFE: player strafes in a straight line from [from] to [to] (produced by the smoother).
 * - MOVEMENT_BY_MOVEMENT: executor hands control tick-by-tick to movements[movementRange].
 */
enum class SegmentKind { STRAIGHT_STRAFE, MOVEMENT_BY_MOVEMENT }

data class PathSegment(
    val kind: SegmentKind,
    val from: Vec3,
    val to: Vec3,
    val movementRange: IntRange,  // indices into Path.movements
)

/**
 * Immutable result of a path calculation.
 *
 * [nodes] — raw block-level node sequence from A*.
 * [movements] — edge-level movement objects (same count as nodes.size - 1).
 * [segments] — post-smoothed segments for the executor.
 * [totalCost] — total estimated cost in ticks.
 * [reachedGoal] — false means "best-so-far", needs continuation planning.
 */
data class Path(
    val nodes: List<PathNode>,
    val movements: List<Movement>,
    val segments: List<PathSegment>,
    val totalCost: Double,
    val reachedGoal: Boolean,
) {
    val isEmpty: Boolean get() = movements.isEmpty()

    /** World-space positions of all nodes, centered on the block (Y = feet level). */
    fun nodePositions(): List<Vec3> = nodes.map { it.toVec3d(0.5, 0.0, 0.5) }
}
