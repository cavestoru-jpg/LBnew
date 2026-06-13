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
 * Free-fall descent of 2..maxFall blocks.
 * Validates that landing block prevents or dampens fall damage.
 */
class MovementFall(
    src: PathNode,
    dest: PathNode,
    private val fallBlocks: Int,
) : Movement(src, dest, MovementKind.FALL) {

    override fun cost(ctx: CalculationContext): Double {
        if (fallBlocks > ctx.maxFallBlocks) return Double.POSITIVE_INFINITY

        val landingBlock = dest.toBlockPos()
        if (!canStandAt(dest)) return Double.POSITIVE_INFINITY

        // Check if fall is fatal and disallowed
        val fallDamageBlocking = isFallDamageBlocking(landingBlock) ||
            isFallDamageBlocking(landingBlock.below())
        if (!fallDamageBlocking && fallBlocks > 3 && !ctx.allowFallDamage) {
            return Double.POSITIVE_INFINITY
        }

        return MovementCost.SPRINT + fallBlocks * MovementCost.FALL_PER_BLOCK + freeFallTicks(fallBlocks)
    }

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()

        // Success: on ground at dest
        if (player.onGround() && Math.abs(pos.y - dest.y) < 0.5) {
            val dx = target.x - pos.x
            val dz = target.z - pos.z
            if (dx * dx + dz * dz < 1.0) return MovementStatus.SUCCESS
        }

        exec.steerToward(target, event)
        exec.suppressSprint()
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        fallBlocks <= ctx.maxFallBlocks && canStandAt(dest)
}
