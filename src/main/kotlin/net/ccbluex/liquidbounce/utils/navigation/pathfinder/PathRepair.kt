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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder

import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathCalculator
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal.GoalBlock
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.Movement

object PathRepair {
    private const val REPAIR_MAX_ITERATIONS = 400
    private const val REPAIR_MAX_COST = 80.0
    private const val REPAIR_LOOK_AHEAD = 10
    private const val REPAIR_START_SKIP = 2

    fun tryRepair(currentPath: Path, currentNodeIdx: Int, config: PathConfig): Path? {
        if (currentPath.isEmpty) return null
        val start = player.blockPosition()
        val lastNodeIdx = currentPath.nodes.lastIndex
        val endIdx = (currentNodeIdx + REPAIR_LOOK_AHEAD).coerceAtMost(lastNodeIdx)
        val startIdx = (currentNodeIdx + REPAIR_START_SKIP).coerceAtMost(lastNodeIdx)
        if (startIdx > endIdx) return null

        val ctx = CalculationContext(
            allowParkour = config.allowParkour,
            allowFallDamage = config.allowFallDamage,
            maxFallBlocks = config.maxFallBlocks,
            canSprint = config.canSprint,
            allowBreak = false,
            allowPlace = false,
            canMutate = false,
            smoothing = false,
        )

        for (reconnectIdx in startIdx..endIdx) {
            val target = currentPath.nodes[reconnectIdx]
            val detour = PathCalculator.calculateSync(
                start = start,
                goal = GoalBlock(target.toBlockPos()),
                ctx = ctx,
                maxIterations = REPAIR_MAX_ITERATIONS,
                maxCost = REPAIR_MAX_COST,
                heuristicWeight = config.heuristicWeight,
            ) ?: continue
            if (!detour.reachedGoal) continue
            return splice(detour, currentPath, reconnectIdx, config)
        }
        return null
    }

    private fun splice(detour: Path, original: Path, reconnectIdx: Int, config: PathConfig): Path {
        val suffixNodes = original.nodes.subList(reconnectIdx + 1, original.nodes.size)
        val suffixMovements = original.movements.subList(reconnectIdx, original.movements.size)
        val nodes = ArrayList<PathNode>(detour.nodes.size + suffixNodes.size)
        nodes.addAll(detour.nodes)
        nodes.addAll(suffixNodes)
        val movements = ArrayList<Movement>(detour.movements.size + suffixMovements.size)
        movements.addAll(detour.movements)
        movements.addAll(suffixMovements)
        val segments = PathCalculator.buildSegments(nodes, movements, config.smoothing)
        val reachedGoal = original.reachedGoal && reconnectIdx == original.nodes.lastIndex
        return Path(
            nodes = nodes,
            movements = movements,
            segments = segments,
            totalCost = estimateCost(detour, original, reconnectIdx),
            reachedGoal = reachedGoal,
        )
    }

    private fun estimateCost(detour: Path, original: Path, reconnectIdx: Int): Double {
        val suffixRatio = if (original.movements.isEmpty()) {
            0.0
        } else {
            (original.movements.size - reconnectIdx).toDouble() / original.movements.size
        }
        return detour.totalCost + original.totalCost * suffixRatio
    }
}
