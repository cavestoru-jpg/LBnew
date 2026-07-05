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
import net.ccbluex.liquidbounce.utils.block.WeightedLongEdge
import net.ccbluex.liquidbounce.utils.block.aStarBestEffortLong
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
    ): Path? = withContext(pathCalcDispatcher) {
        calculateSync(start, goal, ctx, maxIterations, maxCost, heuristicWeight)
    }

    /**
     * Synchronous, single-threaded path calculation (no dispatcher switch). Used by [calculate]
     * off-thread and by the fast local repair path on the main thread.
     */
    fun calculateSync(
        start: BlockPos,
        goal: Goal,
        ctx: CalculationContext,
        maxIterations: Int = 6000,
        maxCost: Double = Double.POSITIVE_INFINITY,
        heuristicWeight: Double = 1.0,
    ): Path? = PathWorld.runCached {
        val startPacked = BlockPos.asLong(start.x, start.y, start.z)
        val edges = EdgeTable()

        val result = aStarBestEffortLong(
            start = startPacked,
            isGoal = { node ->
                goal.isInGoal(
                    BlockPos.getX(node),
                    BlockPos.getY(node),
                    BlockPos.getZ(node),
                )
            },
            neighbors = { node -> buildNeighbors(node, ctx, edges) },
            heuristic = { node -> goal.heuristic(BlockPos.getX(node), BlockPos.getY(node), BlockPos.getZ(node)) },
            maxIterations = maxIterations,
            maxCost = maxCost,
            heuristicWeight = heuristicWeight.coerceAtLeast(1.0),
            isFrontier = ::isNodeOnFrontier,
            frontierTolerance = FRONTIER_TOLERANCE,
        ) ?: return@runCached null

        val nodes = result.nodes.map { PathNode(it) }
        if (nodes.size < 2) return@runCached null

        val movements = ArrayList<Movement>(nodes.size - 1)
        for (i in 1 until nodes.size) {
            val move = edges.get(nodes[i - 1], nodes[i]) ?: return@runCached null
            movements.add(move)
        }

        val segments = buildSegments(nodes, movements, ctx.smoothingEnabled)

        Path(
            nodes = nodes,
            movements = movements,
            segments = segments,
            totalCost = result.totalCost,
            reachedGoal = result.reachedGoal,
        )
    }

    private fun buildNeighbors(
        node: Long,
        ctx: CalculationContext,
        edges: EdgeTable,
    ): Iterable<WeightedLongEdge> {
        val result = ArrayList<WeightedLongEdge>(22)
        val allowed = ctx.allowedKinds()
        val src = PathNode(node)
        val x = src.x
        val y = src.y
        val z = src.z

        if (MovementKind.WALK in allowed) {
            addCardinalMoves(x, y, z, y, ctx, edges, result, ::MovementTraverse)
        }
        if (MovementKind.DIAGONAL in allowed) {
            addDiagonalMoves(x, y, z, y, ctx, edges, result, ::MovementDiagonal)
        }
        if (MovementKind.ASCEND in allowed) {
            addCardinalMoves(x, y, z, y + 1, ctx, edges, result, ::MovementAscend)
        }
        if (MovementKind.DESCEND in allowed) {
            addCardinalMoves(x, y, z, y - 1, ctx, edges, result, ::MovementDescend)
        }
        if (MovementKind.FALL in allowed) addFallMoves(src, x, y, z, ctx, edges, result)
        if (MovementKind.CLIMB in allowed) addClimbMoves(src, x, y, z, ctx, edges, result)
        if (MovementKind.SWIM in allowed) addSwimMoves(src, x, y, z, ctx, edges, result)
        if (MovementKind.DIG in allowed) {
            addCardinalMoves(x, y, z, y, ctx, edges, result, ::MovementDig)
            addDigDownMove(src, x, y, z, ctx, edges, result)
        }
        if (MovementKind.PILLAR in allowed) addPillarMove(src, x, y, z, ctx, edges, result)
        if (MovementKind.DIG in allowed && MovementKind.PILLAR in allowed) {
            addDigUpMove(src, x, y, z, ctx, edges, result)
        }
        if (MovementKind.PLACE in allowed) {
            addCardinalMoves(x, y, z, y, ctx, edges, result, ::MovementPlace)
        }

        return result
    }

    /**
     * A node is "on the frontier" if any cardinal neighbour lies in a chunk that hasn't been
     * received yet — i.e. it sits on the edge of the explorable world. Ending a best-effort
     * segment here means the next chunks stream in as we walk, enabling navigation past render.
     */
    private fun isNodeOnFrontier(node: Long): Boolean {
        val x = BlockPos.getX(node)
        val z = BlockPos.getZ(node)
        return !isChunkLoaded(x + 1, z) ||
            !isChunkLoaded(x - 1, z) ||
            !isChunkLoaded(x, z + 1) ||
            !isChunkLoaded(x, z - 1)
    }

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

    /**
     * Rebuild segment list from nodes/movements. Public so the fast repair path can splice a local
     * detour onto an existing route without recalculating the whole path.
     */
    fun buildSegments(nodes: List<PathNode>, movements: List<Movement>, smoothing: Boolean): List<PathSegment> =
        if (smoothing) PathSmoother.smooth(nodes, movements) else buildDefaultSegments(movements)

}

private inline fun addCardinalMoves(
    x: Int, srcY: Int, z: Int, destY: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
    factory: (PathNode, PathNode) -> Movement,
) {
    val src = PathNode(x, srcY, z)
    for (dir in CARDINAL_DIRS) {
        val dx = x + dir[0]
        val dz = z + dir[1]
        if (!isChunkLoaded(dx, dz)) continue
        val dest = PathNode(dx, destY, dz)
        addIfValid(factory(src, dest), ctx, edges, result)
    }
}

private inline fun addDiagonalMoves(
    x: Int, srcY: Int, z: Int, destY: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
    factory: (PathNode, PathNode) -> Movement,
) {
    val src = PathNode(x, srcY, z)
    for (dir in DIAGONAL_DIRS) {
        val dx = x + dir[0]
        val dz = z + dir[1]
        if (!isChunkLoaded(dx, dz)) continue
        val dest = PathNode(dx, destY, dz)
        addIfValid(factory(src, dest), ctx, edges, result)
    }
}

private fun addIfValid(
    move: Movement,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    val cost = move.cost(ctx)
    if (cost.isFinite()) {
        result.add(WeightedLongEdge(move.dest.packed, cost))
        edges.record(move.src, move.dest, move, cost)
    }
}

private fun addFallMoves(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    for (fallDist in 2..ctx.maxFallBlocks) {
        var columnClear = true
        for (dy in 1 until fallDist) {
            if (!isBlockPassable(BlockPos(x, y - dy, z))) {
                columnClear = false
                break
            }
        }
        if (!columnClear) break
        val dest = PathNode(x, y - fallDist, z)
        addIfValid(MovementFall(src, dest, fallDist), ctx, edges, result)
    }
}

private fun addClimbMoves(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    if (!isClimbable(src.toBlockPos())) return
    addIfValid(MovementClimb(src, PathNode(x, y + 1, z), goingUp = true), ctx, edges, result)
    addIfValid(MovementClimb(src, PathNode(x, y - 1, z), goingUp = false), ctx, edges, result)
}

private fun addSwimMoves(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    if (!isWater(src.toBlockPos())) return
    addCardinalMoves(x, y, z, y, ctx, edges, result, ::MovementSwim)
    addIfValid(MovementSwim(src, PathNode(x, y + 1, z)), ctx, edges, result)
}

private fun addDigDownMove(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    val dest = PathNode(x, y - 1, z)
    addIfValid(MovementDigDown(src, dest), ctx, edges, result)
}

private fun addPillarMove(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    val dest = PathNode(x, y + 1, z)
    addIfValid(MovementPillar(src, dest), ctx, edges, result)
}

private fun addDigUpMove(
    src: PathNode,
    x: Int,
    y: Int,
    z: Int,
    ctx: CalculationContext,
    edges: EdgeTable,
    result: ArrayList<WeightedLongEdge>,
) {
    val dest = PathNode(x, y + 1, z)
    addIfValid(MovementDigUp(src, dest), ctx, edges, result)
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
