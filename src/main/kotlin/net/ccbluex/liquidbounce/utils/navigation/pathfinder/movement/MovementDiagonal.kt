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
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor

private const val ARRIVAL_DIST_SQ = 0.5 * 0.5

/**
 * 45° diagonal step (dx=±1, dz=±1) at the same Y.
 * Both orthogonal corner blocks must be passable (anti-corner-cut rule).
 * True hypotenuse traversal is handled by PathSmoother; this produces block-level diagonal A* edges.
 */
class MovementDiagonal(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.DIAGONAL) {

    override fun cost(ctx: CalculationContext): Double {
        val dx = dest.x - src.x
        val dz = dest.z - src.z
        if (!isDiagonalPassable(src, dx, dz)) return Double.POSITIVE_INFINITY
        if (!canStandAt(dest)) return Double.POSITIVE_INFINITY
        return if (ctx.canSprint) MovementCost.DIAGONAL else MovementCost.DIAGONAL * (MovementCost.WALK / MovementCost.SPRINT)
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dz = target.z - pos.z
        if (dx * dx + dz * dz < ARRIVAL_DIST_SQ) return MovementStatus.SUCCESS

        exec.steerToward(target, event)
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean {
        val dx = dest.x - src.x
        val dz = dest.z - src.z
        return isDiagonalPassable(src, dx, dz) && canStandAt(dest)
    }
}
