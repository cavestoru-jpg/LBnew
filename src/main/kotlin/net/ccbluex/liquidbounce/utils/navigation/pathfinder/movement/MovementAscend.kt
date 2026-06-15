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

/**
 * Step up +1 block: jump onto a block one level higher.
 * dest.y = src.y + 1, dest.x/z adjacent.
 */
class MovementAscend(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.ASCEND) {

    override fun cost(ctx: CalculationContext): Double {
        // Head clearance: need 2 air blocks above dest
        if (!isPassable(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        if (!isPassable(dest.toBlockPos().above())) return Double.POSITIVE_INFINITY
        // Dest must be standable
        if (!canStandOnAt(dest.toBlockPos().below())) return Double.POSITIVE_INFINITY
        // Need headroom above src too (3 blocks total for jump)
        val srcAbove2 = src.toBlockPos().above(2)
        if (!isBlockPassable(srcAbove2)) return Double.POSITIVE_INFINITY
        return MovementCost.ASCEND
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dz = target.z - pos.z

        // Arrived when within range at target Y
        if (dx * dx + dz * dz < 0.5 * 0.5 && pos.y >= dest.y - 0.1) {
            return MovementStatus.SUCCESS
        }

        exec.steerToward(target, event)

        // Jump if we're at the src level and adjacent (within ~1.5 blocks)
        if (player.onGround() && pos.y < dest.y) {
            exec.setJump(event)
        }

        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean {
        return isPassable(dest.toBlockPos()) && dest.toBlockPos().below().canStandOn()
    }
}
