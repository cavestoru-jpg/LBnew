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

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.utils.block.WeightedEdge
import net.ccbluex.liquidbounce.utils.block.aStarBestEffort
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal.Goal
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.*
import net.minecraft.core.BlockPos

private val pathCalcDispatcher = Dispatchers.Default + CoroutineName("PathFinder-Calc")

/** ~one block of travel cost (ticks); how much "closeness" we'll trade to end a segment on the frontier. */
private const val FRONTIER_TOLERANCE = 4.0

private val CARDINAL_DIRS = arrayOf(
    intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
)
private val DIAGONAL_DIRS = arrayOf(
    intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1),
)

/**
 * Async A*-based path calculator. Runs off the main thread via [Dispatchers.Default].
 *
 * Uses the existing [aStarShortestPath] core from GraphSearch.kt.
 * The neighbor function builds concrete [Movement] objects and records the chosen
 * incoming movement per node, so we can reconstruct the full movement list after search.
 */
object PathCalculator {

    suspend fun calculate(
        start: BlockPos,
        goal: Goal,
        ctx: CalculationContext,
        maxIterations: Int = 6000,
        maxCost: Double = Double.POSITIVE_INFINITY,
        heuristicWeight: Double = 1.0,
    ): Path? = withContext(pathCalcDispatcher) { PathWorld.runCached {
        val startNode = PathNode(start)
        // Edge table: the cheapest Movement per (src, dest) edge, for exact reconstruction.
        val edges = EdgeTable()

        val result = aStarBestEffort(
            start = startNode,
            isGoal = { node -> goal.isInGoal(node.x, node.y, node.z) },
            neighbors = { node -> buildNeighbors(node, ctx, edges) },
            heuristic = { node -> goal.heuristic(node.x, node.y, node.z) },
            maxIterations = maxIterations,
            maxCost = maxCost,
            heuristicWeight = heuristicWeight.coerceAtLeast(1.0),
            isFrontier = ::isNodeOnFrontier,
            frontierTolerance = FRONTIER_TOLERANCE,
        ) ?: return@withContext null

        val nodes = result.nodes
        if (nodes.size < 2) return@withContext null

        // Reconstruct movements along the exact node chain A* chose.
        val movements = ArrayList<Movement>(nodes.size - 1)
        for (i in 1 until nodes.size) {
            val move = edges.get(nodes[i - 1], nodes[i]) ?: return@withContext null
            movements.add(move)
        }

        // Smooth only when this is a complete pure-navigation path.
        val segments = if (ctx.smoothingEnabled && result.reachedGoal) {
            PathSmoother.smooth(nodes, movements)
        } else {
            buildDefaultSegments(movements)
        }

        Path(
            nodes = nodes,
            movements = movements,
            segments = segments,
            totalCost = result.totalCost,
            reachedGoal = result.reachedGoal,
        )
    } }

    private fun buildNeighbors(
        node: PathNode,
        ctx: CalculationContext,
        edges: EdgeTable,
    ): Iterable<WeightedEdge<PathNode>> {
        val result = ArrayList<WeightedEdge<PathNode>>(22)
        val allowed = ctx.allowedKinds()

        // Cardinal traverse
        if (MovementKind.WALK in allowed) {
            for (dir in CARDINAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y, node.z + dir[1])
                val move = MovementTraverse(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        // Diagonal traverse
        if (MovementKind.DIAGONAL in allowed) {
            for (dir in DIAGONAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y, node.z + dir[1])
                val move = MovementDiagonal(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        // Ascend (+1)
        if (MovementKind.ASCEND in allowed) {
            for (dir in CARDINAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y + 1, node.z + dir[1])
                val move = MovementAscend(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        // Descend (-1)
        if (MovementKind.DESCEND in allowed) {
            for (dir in CARDINAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y - 1, node.z + dir[1])
                val move = MovementDescend(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        // Fall 2..maxFall straight down
        if (MovementKind.FALL in allowed) {
            for (fallDist in 2..ctx.maxFallBlocks) {
                val dest = PathNode(node.x, node.y - fallDist, node.z)
                // Check column is clear
                var columnClear = true
                for (dy in 1 until fallDist) {
                    if (!isBlockPassable(BlockPos(node.x, node.y - dy, node.z))) {
                        columnClear = false; break
                    }
                }
                if (!columnClear) break
                val move = MovementFall(node, dest, fallDist)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        // Climb up/down (ladders/vines)
        if (MovementKind.CLIMB in allowed) {
            if (isClimbable(node.toBlockPos())) {
                // Up
                val up = PathNode(node.x, node.y + 1, node.z)
                val moveUp = MovementClimb(node, up, goingUp = true)
                val costUp = moveUp.cost(ctx)
                if (costUp.isFinite()) {
                    result.add(WeightedEdge(up, costUp))
                    edges.record(node, up, moveUp, costUp)
                }
                // Down
                val down = PathNode(node.x, node.y - 1, node.z)
                val moveDown = MovementClimb(node, down, goingUp = false)
                val costDown = moveDown.cost(ctx)
                if (costDown.isFinite()) {
                    result.add(WeightedEdge(down, costDown))
                    edges.record(node, down, moveDown, costDown)
                }
            }
        }

        // Swim (horizontal in water)
        if (MovementKind.SWIM in allowed) {
            if (isWater(node.toBlockPos())) {
                for (dir in CARDINAL_DIRS) {
                    if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                    val dest = PathNode(node.x + dir[0], node.y, node.z + dir[1])
                    val move = MovementSwim(node, dest)
                    val cost = move.cost(ctx)
                    if (cost.isFinite()) {
                        result.add(WeightedEdge(dest, cost))
                        edges.record(node, dest, move, cost)
                    }
                }
                // Swim up
                val up = PathNode(node.x, node.y + 1, node.z)
                val moveUp = MovementSwim(node, up)
                val costUp = moveUp.cost(ctx)
                if (costUp.isFinite()) {
                    result.add(WeightedEdge(up, costUp))
                    edges.record(node, up, moveUp, costUp)
                }
            }
        }

        // Dig — cardinal traverse through breakable blocks (Mode B)
        if (MovementKind.DIG in allowed) {
            for (dir in CARDINAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y, node.z + dir[1])
                val move = MovementDig(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }

            // Dig straight down — mine the floor and drop one level (reach underground goals)
            val down = PathNode(node.x, node.y - 1, node.z)
            val moveDown = MovementDigDown(node, down)
            val costDown = moveDown.cost(ctx)
            if (costDown.isFinite()) {
                result.add(WeightedEdge(down, costDown))
                edges.record(node, down, moveDown, costDown)
            }
        }

        // Pillar — place a block underfoot and rise (Mode B)
        if (MovementKind.PILLAR in allowed) {
            val up = PathNode(node.x, node.y + 1, node.z)
            val move = MovementPillar(node, up)
            val cost = move.cost(ctx)
            if (cost.isFinite()) {
                result.add(WeightedEdge(up, cost))
                edges.record(node, up, move, cost)
            }
        }

        // Dig up — break the ceiling and pillar through it (needs both break + place)
        if (MovementKind.DIG in allowed && MovementKind.PILLAR in allowed) {
            val up = PathNode(node.x, node.y + 1, node.z)
            val move = MovementDigUp(node, up)
            val cost = move.cost(ctx)
            if (cost.isFinite()) {
                result.add(WeightedEdge(up, cost))
                edges.record(node, up, move, cost)
            }
        }

        // Place — bridge a support block under a cardinal neighbour (Mode B)
        if (MovementKind.PLACE in allowed) {
            for (dir in CARDINAL_DIRS) {
                if (!isChunkLoaded(node.x + dir[0], node.z + dir[1])) continue
                val dest = PathNode(node.x + dir[0], node.y, node.z + dir[1])
                val move = MovementPlace(node, dest)
                val cost = move.cost(ctx)
                if (cost.isFinite()) {
                    result.add(WeightedEdge(dest, cost))
                    edges.record(node, dest, move, cost)
                }
            }
        }

        return result
    }

    /**
     * A node is "on the frontier" if any cardinal neighbour lies in a chunk that hasn't been
     * received yet — i.e. it sits on the edge of the explorable world. Ending a best-effort
     * segment here means the next chunks stream in as we walk, enabling navigation past render.
     */
    private fun isNodeOnFrontier(node: PathNode): Boolean =
        !isChunkLoaded(node.x + 1, node.z) ||
            !isChunkLoaded(node.x - 1, node.z) ||
            !isChunkLoaded(node.x, node.z + 1) ||
            !isChunkLoaded(node.x, node.z - 1)

    /** Build one MOVEMENT_BY_MOVEMENT segment per movement (no smoothing). */
    private fun buildDefaultSegments(movements: List<Movement>): List<PathSegment> {
        if (movements.isEmpty()) return emptyList()
        return movements.mapIndexed { i, mv ->
            PathSegment(
                kind = SegmentKind.MOVEMENT_BY_MOVEMENT,
                from = mv.src.toVec3d(0.5, 0.0, 0.5),
                to = mv.dest.toVec3d(0.5, 0.0, 0.5),
                movementRange = i..i,
            )
        }
    }

}

/**
 * Records the cheapest [Movement] for each directed edge (src → dest) seen during search.
 * Keyed by src then dest (packed block longs) so reconstruction picks the exact movement A*
 * used — even when several movement kinds can reach the same destination node.
 */
private class EdgeTable {
    private val bySrc = Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<MoveCost>>()

    fun record(src: PathNode, dest: PathNode, move: Movement, cost: Double) {
        var inner = bySrc.get(src.packed)
        if (inner == null) {
            inner = Long2ObjectOpenHashMap()
            bySrc.put(src.packed, inner)
        }
        val known = inner.get(dest.packed)
        if (known == null || cost < known.cost) {
            inner.put(dest.packed, MoveCost(move, cost))
        }
    }

    fun get(src: PathNode, dest: PathNode): Movement? = bySrc.get(src.packed)?.get(dest.packed)?.move

    private class MoveCost(val move: Movement, val cost: Double)
}
