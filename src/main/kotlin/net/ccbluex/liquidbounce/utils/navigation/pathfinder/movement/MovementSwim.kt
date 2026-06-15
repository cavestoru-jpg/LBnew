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

private const val ARRIVAL_DIST_SQ = 0.6 * 0.6

/**
 * Swim through or in water (horizontal, vertical, or surface).
 */
class MovementSwim(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.SWIM) {

    override fun cost(ctx: CalculationContext): Double {
        // At least one of src/dest must be in water
        if (!isWater(src.toBlockPos()) && !isWater(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        return MovementCost.SWIM
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        // Aim at the block's mid-height so the swim look-vector has the right vertical component.
        val target = dest.toVec3d(0.5, 0.5, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dy = target.y - pos.y
        val dz = target.z - pos.z

        if (dx * dx + dz * dz < ARRIVAL_DIST_SQ && Math.abs(dy) < 1.0) {
            return MovementStatus.SUCCESS
        }

        // Fast 1.13+ swimming: sprint along the look vector toward the target.
        exec.swimToward(target, event)
        // Near the surface the swim pose can break — a jump assists the final climb up.
        if (dy > 0.3) {
            exec.setJump(event)
        }
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        isWater(src.toBlockPos()) || isWater(dest.toBlockPos())
}
