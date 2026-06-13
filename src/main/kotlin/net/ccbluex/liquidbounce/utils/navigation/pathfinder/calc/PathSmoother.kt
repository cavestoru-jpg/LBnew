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

import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.Movement
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementKind
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.isBlockPassable
import net.ccbluex.liquidbounce.utils.movement.findEdgeCollision
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * String-pulling path smoother (Mode A only).
 *
 * Collapses consecutive flat-ground traversal/diagonal nodes into straight
 * STRAIGHT_STRAFE segments, producing true hypotenuse paths through open space
 * instead of Baritone-style block-center zig-zags.
 *
 * Hard rules for a straight segment:
 * 1. All movements in the run must be WALK or DIAGONAL (not ascend/fall/climb/swim/etc.).
 * 2. All nodes in the run must be at the same Y level.
 * 3. No edge collision along the straight line: findEdgeCollision returns null.
 * 4. Swept player AABB along the line has no block collision (2-high clearance).
 */
object PathSmoother {

    /** Ground-only movement types eligible for straight-strafe smoothing. */
    private val SMOOTHABLE_KINDS = setOf(MovementKind.WALK, MovementKind.DIAGONAL)

    /**
     * Convert raw node+movement list into a segment list.
     * [nodes].size == [movements].size + 1
     */
    fun smooth(nodes: List<PathNode>, movements: List<Movement>): List<PathSegment> {
        if (movements.isEmpty()) return emptyList()

        val segments = ArrayList<PathSegment>()
        var anchorIdx = 0

        var j = 1
        while (j <= movements.size) {
            val isLast = j == movements.size
            val prevMoveKind = movements[j - 1].kind

            // Check if we can extend the current run to include movements[j-1]
            val runBreaks = prevMoveKind !in SMOOTHABLE_KINDS ||
                nodes[j].y != nodes[anchorIdx].y

            if (runBreaks || isLast) {
                val runEnd = if (runBreaks) j - 1 else j

                // Try to merge nodes[anchorIdx]..nodes[runEnd] into a single straight segment
                if (runEnd > anchorIdx + 1 &&
                    isStraightWalkable(nodes[anchorIdx], nodes[runEnd])
                ) {
                    // Emit one straight-strafe segment for the whole run
                    segments.add(PathSegment(
                        kind = SegmentKind.STRAIGHT_STRAFE,
                        from = nodes[anchorIdx].toVec3d(0.5, 0.0, 0.5),
                        to = nodes[runEnd].toVec3d(0.5, 0.0, 0.5),
                        movementRange = anchorIdx until runEnd,
                    ))
                    anchorIdx = runEnd
                } else if (runEnd > anchorIdx) {
                    // Can't merge the whole run: emit movement-by-movement for the run
                    for (i in anchorIdx until runEnd) {
                        segments.add(PathSegment(
                            kind = SegmentKind.MOVEMENT_BY_MOVEMENT,
                            from = nodes[i].toVec3d(0.5, 0.0, 0.5),
                            to = nodes[i + 1].toVec3d(0.5, 0.0, 0.5),
                            movementRange = i..i,
                        ))
                    }
                    anchorIdx = runEnd
                }

                // Emit the non-smoothable movement that broke the run (if any)
                if (runBreaks && j <= movements.size) {
                    segments.add(PathSegment(
                        kind = SegmentKind.MOVEMENT_BY_MOVEMENT,
                        from = nodes[j - 1].toVec3d(0.5, 0.0, 0.5),
                        to = nodes[j].toVec3d(0.5, 0.0, 0.5),
                        movementRange = (j - 1)..(j - 1),
                    ))
                    anchorIdx = j
                }
            }

            j++
        }

        return segments
    }

    /**
     * Check whether a player can walk in a straight line from [a] to [b].
     *
     * Conditions (all must hold):
     * 1. Same Y level.
     * 2. No ledge/edge drop (findEdgeCollision returns null).
     * 3. Swept 2-high player box along the line has no block collisions.
     */
    private fun isStraightWalkable(a: PathNode, b: PathNode): Boolean {
        if (a.y != b.y) return false

        val from = Vec3(a.x + 0.5, a.y.toDouble(), a.z + 0.5)
        val to = Vec3(b.x + 0.5, b.y.toDouble(), b.z + 0.5)

        // (1) Edge/ledge check
        if (findEdgeCollision(from, to, allowedDropDown = 0.5f) != null) return false

        // (2) 2-high clearance sweep: sample player AABB at several steps along the line
        // Use standard standing dimensions (0.6 wide, 1.8 tall) — these don't change for a normal player
        val dist = from.distanceTo(to)
        if (dist < 0.01) return true
        val steps = maxOf(2, (dist * 2).toInt())

        val halfW = 0.3
        val height = 1.8
        val level = mc.level ?: return false

        for (step in 0..steps) {
            val t = step.toDouble() / steps
            val px = from.x + (to.x - from.x) * t
            val py = from.y
            val pz = from.z + (to.z - from.z) * t
            val box = AABB(px - halfW, py, pz - halfW, px + halfW, py + height, pz + halfW)
            if (level.getBlockCollisions(null, box).any()) return false
        }

        return true
    }
}
