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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal

import net.ccbluex.liquidbounce.utils.client.world
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.sqrt

private const val WALK_ONE_BLOCK_TICKS = 3.56  // sprint speed ~5.6 m/s

/**
 * Admissible heuristic helper: Euclidean distance in ticks (never overestimates cost-in-ticks).
 */
private fun heuristicTicks(dx: Int, dy: Int, dz: Int): Double {
    val dist = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
    return dist * WALK_ONE_BLOCK_TICKS
}

sealed interface Goal {
    fun isInGoal(x: Int, y: Int, z: Int): Boolean
    fun heuristic(x: Int, y: Int, z: Int): Double

    fun isInGoal(pos: BlockPos) = isInGoal(pos.x, pos.y, pos.z)

    /** True if the target position can change between ticks (items, entities). */
    fun isDynamic(): Boolean = false

    /**
     * For dynamic goals: resolves the current target block pos on the MAIN THREAD.
     * Returns null if target is gone (PathManager will transition to ARRIVED or FAILED).
     */
    fun currentTargetPos(): BlockPos? = null
}

/** Reach an exact block position. */
class GoalBlock(val pos: BlockPos) : Goal {
    override fun isInGoal(x: Int, y: Int, z: Int) = x == pos.x && y == pos.y && z == pos.z
    override fun heuristic(x: Int, y: Int, z: Int) = heuristicTicks(pos.x - x, pos.y - y, pos.z - z)
    override fun toString() = "GoalBlock(${pos.x}, ${pos.y}, ${pos.z})"
}

/** Reach any position with the given X and Z (ignore Y). */
class GoalXZ(val targetX: Int, val targetZ: Int) : Goal {
    override fun isInGoal(x: Int, y: Int, z: Int) = x == targetX && z == targetZ
    override fun heuristic(x: Int, y: Int, z: Int) =
        heuristicTicks(targetX - x, 0, targetZ - z)
    override fun toString() = "GoalXZ($targetX, $targetZ)"
}

/** Reach any position at the given Y level. */
class GoalYLevel(val level: Int) : Goal {
    override fun isInGoal(x: Int, y: Int, z: Int) = y == level
    override fun heuristic(x: Int, y: Int, z: Int) = abs(level - y) * WALK_ONE_BLOCK_TICKS
    override fun toString() = "GoalYLevel($level)"
}

/** Reach within [range] blocks of [pos]. */
class GoalNear(val pos: BlockPos, val range: Double) : Goal {
    private val rangeSq = range * range
    override fun isInGoal(x: Int, y: Int, z: Int): Boolean {
        val dx = (x - pos.x).toDouble()
        val dy = (y - pos.y).toDouble()
        val dz = (z - pos.z).toDouble()
        return dx * dx + dy * dy + dz * dz <= rangeSq
    }
    override fun heuristic(x: Int, y: Int, z: Int): Double {
        val dx = (x - pos.x).toDouble()
        val dy = (y - pos.y).toDouble()
        val dz = (z - pos.z).toDouble()
        val dist = sqrt(dx * dx + dy * dy + dz * dz)
        return maxOf(0.0, dist - range) * WALK_ONE_BLOCK_TICKS
    }
    override fun toString() = "GoalNear(${pos.x},${pos.y},${pos.z}, range=$range)"
}

/**
 * Stand adjacent to or on top of [pos] (for interaction: mining, placing, opening).
 * Reached when within 1 block on any face.
 */
class GoalGetToBlock(val pos: BlockPos) : Goal {
    override fun isInGoal(x: Int, y: Int, z: Int): Boolean {
        val dx = abs(x - pos.x)
        val dy = abs(y - pos.y)
        val dz = abs(z - pos.z)
        return (dx + dz <= 1 && dy == 0) || (dx == 0 && dy == 1 && dz == 0)
    }
    override fun heuristic(x: Int, y: Int, z: Int) =
        heuristicTicks(pos.x - x, pos.y - y, pos.z - z)
    override fun toString() = "GoalGetToBlock(${pos.x},${pos.y},${pos.z})"
}

/**
 * Run away from a set of positions until [minDist] away from all of them.
 * Heuristic is negative (A* maximizes distance from enemies).
 */
class GoalRunAway(
    val from: List<BlockPos>,
    val minDist: Double,
) : Goal {
    private val minDistSq = minDist * minDist
    override fun isInGoal(x: Int, y: Int, z: Int): Boolean {
        for (p in from) {
            val dx = (x - p.x).toDouble(); val dy = (y - p.y).toDouble(); val dz = (z - p.z).toDouble()
            if (dx * dx + dy * dy + dz * dz < minDistSq) return false
        }
        return true
    }
    override fun heuristic(x: Int, y: Int, z: Int): Double {
        val closestSq = from.minOfOrNull { p ->
            val dx = (x - p.x).toDouble(); val dy = (y - p.y).toDouble(); val dz = (z - p.z).toDouble()
            dx * dx + dy * dy + dz * dz
        } ?: return 0.0
        val closest = sqrt(closestSq)
        return maxOf(0.0, minDist - closest) * WALK_ONE_BLOCK_TICKS
    }
    override fun toString() = "GoalRunAway(minDist=$minDist, from=${from.size} positions)"
}

/** Reached when ANY of the given sub-goals is reached. */
class GoalComposite(val goals: List<Goal>) : Goal {
    override fun isInGoal(x: Int, y: Int, z: Int) = goals.any { it.isInGoal(x, y, z) }
    override fun heuristic(x: Int, y: Int, z: Int) = goals.minOf { it.heuristic(x, y, z) }
    override fun isDynamic() = goals.any { it.isDynamic() }
    override fun currentTargetPos() = goals.firstNotNullOfOrNull { it.currentTargetPos() }
    override fun toString() = "GoalComposite(${goals.size} goals)"
}

/**
 * Track and reach a dropped [ItemEntity] on the floor.
 * Used by item-pickup bots. The goal follows the entity's live position.
 *
 * [entityId]    — pin a specific entity by its network id, OR
 * [filter]      — find the nearest item matching this predicate (evaluated on main thread)
 * [pickupRange] — considered reached when within this range (vanilla ~1 block)
 */
class GoalItemEntity(
    val entityId: Int? = null,
    val filter: ((ItemEntity) -> Boolean)? = null,
    val pickupRange: Double = 1.5,
) : Goal {
    private val pickupRangeSq = pickupRange * pickupRange

    @Volatile
    private var cachedPos: BlockPos? = null

    override fun isDynamic() = true

    // Called on the MAIN THREAD by PathManager each tick.
    override fun currentTargetPos(): BlockPos? {
        val e = resolveEntity() ?: return null
        cachedPos = e.blockPosition()
        return cachedPos
    }

    override fun isInGoal(x: Int, y: Int, z: Int): Boolean {
        val e = resolveEntity() ?: return false
        val ep = e.position()
        val dx = x + 0.5 - ep.x
        val dy = y.toDouble() - ep.y
        val dz = z + 0.5 - ep.z
        return dx * dx + dy * dy + dz * dz <= pickupRangeSq
    }

    override fun heuristic(x: Int, y: Int, z: Int): Double {
        val p = cachedPos ?: return Double.MAX_VALUE
        return heuristicTicks(p.x - x, p.y - y, p.z - z)
    }

    private fun resolveEntity(): ItemEntity? {
        val level = world
        if (entityId != null) {
            return level.getEntity(entityId) as? ItemEntity
        }
        if (filter != null) {
            val playerPos = net.ccbluex.liquidbounce.utils.client.player.position()
            return level.entitiesForRendering()
                .filterIsInstance<ItemEntity>()
                .filter { filter.invoke(it) }
                .minByOrNull { it.distanceToSqr(playerPos) }
        }
        return null
    }

    override fun toString() = "GoalItemEntity(entityId=$entityId, pickupRange=$pickupRange)"
}
