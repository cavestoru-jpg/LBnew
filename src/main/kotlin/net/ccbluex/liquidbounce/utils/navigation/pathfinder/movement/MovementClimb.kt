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
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor

/**
 * Climb a ladder, vine, or other CLIMBABLE block up or down.
 * [goingUp] = dest.y > src.y.
 */
class MovementClimb(
    src: PathNode,
    dest: PathNode,
    private val goingUp: Boolean,
) : Movement(src, dest, MovementKind.CLIMB) {

    override fun cost(ctx: CalculationContext): Double {
        // At least one of src or dest must be climbable
        if (!isClimbable(src.toBlockPos()) && !isClimbable(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        // Dest must be passable
        if (!isBlockPassable(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        return if (goingUp) MovementCost.CLIMB_UP else MovementCost.CLIMB_DOWN
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val pos = player.position()
        val targetY = dest.y.toDouble()

        if (Math.abs(pos.y - targetY) < 0.5 && player.horizontalCollision.not()) {
            return MovementStatus.SUCCESS
        }

        // Hold forward (into the ladder) and jump for upward climbing
        event.directionalInput = DirectionalInput(forwards = true, backwards = false, left = false, right = false)
        if (goingUp) {
            exec.setJump(event)
        }
        exec.suppressSprint()
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        isClimbable(src.toBlockPos()) || isClimbable(dest.toBlockPos())
}
