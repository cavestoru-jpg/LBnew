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
 * Step down −1 block (controlled descent, no fall damage).
 * dest.y = src.y - 1, dest.x/z adjacent.
 */
class MovementDescend(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.DESCEND) {

    override fun cost(ctx: CalculationContext): Double {
        if (!canStandAt(dest)) return Double.POSITIVE_INFINITY
        // No block at dest feet + head
        if (!isPassable(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        return MovementCost.SPRINT + MovementCost.FALL_PER_BLOCK
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dz = target.z - pos.z

        // Landed anywhere over the destination block's footprint → done (don't demand exact centre).
        if (player.onGround() && pos.y <= dest.y + 0.1 && dx * dx + dz * dz < 0.7 * 0.7) {
            return MovementStatus.SUCCESS
        }

        // Have we already passed the target along the travel axis (inertia carried us over)?
        // dot(travelDir, playerToTarget) < 0 means the target is now behind us.
        val dirX = (dest.x - src.x).toDouble()
        val dirZ = (dest.z - src.z).toDouble()
        val passed = dirX * dx + dirZ * dz < 0.0

        if (passed) {
            // Don't steer back to the centre — that's the half-block hop. Let friction settle us
            // onto the block we've already reached.
            exec.releaseInput(event)
        } else {
            exec.steerToward(target, event)
            exec.suppressSprint() // don't sprint off edges for safe descent
        }
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean = canStandAt(dest)
}
