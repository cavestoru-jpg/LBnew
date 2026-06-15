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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement

import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.utils.block.canStandOn
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor
import net.minecraft.core.BlockPos

private const val ARRIVAL_DIST_SQ = 0.4 * 0.4

/**
 * Mode B: cardinal horizontal step where the destination column is blocked by breakable blocks.
 * Digs out the feet/head blocks at [dest], then walks in like [MovementTraverse].
 */
class MovementDig(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.DIG) {

    private val feet: BlockPos = dest.toBlockPos()
    private val head: BlockPos = dest.toBlockPos().above()

    override fun cost(ctx: CalculationContext): Double {
        if (!ctx.allowBreak) return Double.POSITIVE_INFINITY
        // Destination must have solid ground to land on — otherwise this is a place/fall case.
        if (!canStandOnAt(dest.toBlockPos().below())) return Double.POSITIVE_INFINITY

        var total = MovementCost.WALK
        var blockedCount = 0
        for (pos in arrayOf(feet, head)) {
            if (isBlockPassable(pos)) continue
            if (!isDiggable(pos)) return Double.POSITIVE_INFINITY
            val t = breakTicks(pos)
            if (!t.isFinite()) return Double.POSITIVE_INFINITY
            total += t
            blockedCount++
        }
        // Nothing to dig — leave this to MovementTraverse.
        if (blockedCount == 0) return Double.POSITIVE_INFINITY
        return total
    }

    override fun blocksToBreak(): List<BlockPos> = listOf(feet, head)

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        // Phase 1: clear any remaining obstruction.
        for (pos in arrayOf(head, feet)) {
            if (!isBlockPassable(pos)) {
                exec.breakBlock(pos)
                return MovementStatus.RUNNING
            }
        }

        // Phase 2: walk into the now-clear destination.
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dz = target.z - pos.z
        if (dx * dx + dz * dz < ARRIVAL_DIST_SQ) return MovementStatus.SUCCESS

        exec.steerToward(target, event)
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean {
        if (!dest.toBlockPos().below().canStandOn()) return false
        return isDiggable(feet) && isDiggable(head)
    }
}
