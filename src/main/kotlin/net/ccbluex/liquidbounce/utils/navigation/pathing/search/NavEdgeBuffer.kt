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

package net.ccbluex.liquidbounce.utils.navigation.pathing.search

/**
 * Scratch space a planner writes candidate edges into, reused for every expansion.
 *
 * The old engine returned a fresh `ArrayList<WeightedLongEdge>` from its neighbour function and
 * filled it with newly constructed `Movement` objects — dozens of allocations per node, hundreds of
 * thousands per search. A planner writing into this buffer allocates nothing: the move is a byte
 * that the planner alone knows how to interpret, and concrete move objects are built only for the
 * handful of edges that end up on the final path.
 */
class NavEdgeBuffer(capacity: Int = DEFAULT_CAPACITY) {

    /** Packed destination positions. */
    val nodes = LongArray(capacity)

    /** Edge cost in ticks, parallel to [nodes]. */
    val costs = DoubleArray(capacity)

    /** Planner-defined move id, parallel to [nodes]. */
    val moves = ByteArray(capacity)

    /** Number of edges written. */
    var size: Int = 0
        private set

    /** True when [add] had to drop an edge because the buffer was full. */
    var overflowed: Boolean = false
        private set

    val capacity: Int get() = nodes.size

    fun clear() {
        size = 0
        overflowed = false
    }

    /**
     * Records one candidate edge.
     *
     * Edges of infinite or negative cost are rejected outright: infinity is how a planner says
     * "impossible", and a negative cost would break A* outright rather than merely mislead it.
     */
    fun add(node: Long, cost: Double, move: Byte) {
        if (!cost.isFinite() || cost < 0.0) return
        if (size == nodes.size) {
            overflowed = true
            return
        }
        nodes[size] = node
        costs[size] = cost
        moves[size] = move
        size++
    }

    companion object {
        /**
         * Room for every edge a ground node can produce: four cardinals plus four diagonals, each
         * available as walk, ascend, descend and dig, plus falls, climbs, swims, pillar and place.
         * Sized generously — it is one array per planner, allocated once.
         */
        const val DEFAULT_CAPACITY = 64
    }
}
