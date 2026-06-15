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
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.canStandOn
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor
import net.minecraft.core.BlockPos

/**
 * Mode B: mine the block directly underfoot and drop into the hole (descend by digging).
 * [dest] = [src] − (0, 1, 0). This is what lets the pathfinder reach underground goals.
 */
class MovementDigDown(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.DIG) {

    // The floor block under the player — break it to fall one level.
    private val breakPos: BlockPos = dest.toBlockPos()

    override fun cost(ctx: CalculationContext): Double {
        if (!ctx.canMutate || !ctx.allowBreak) return Double.POSITIVE_INFINITY
        if (!isDiggable(breakPos)) return Double.POSITIVE_INFINITY
        // Must land on solid ground one level below — otherwise this is a fall, not a dig-down.
        if (!canStandOnAt(dest.toBlockPos().below())) return Double.POSITIVE_INFINITY
        val t = breakTicks(breakPos)
        if (!t.isFinite()) return Double.POSITIVE_INFINITY
        return MovementCost.FALL_PER_BLOCK + t
    }

    override fun blocksToBreak(): List<BlockPos> = listOf(breakPos)

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val pos = player.position()

        // Dropped into the hole and settled on the block below.
        if (pos.y <= dest.y + 0.2 && player.onGround()) {
            return MovementStatus.SUCCESS
        }

        // Look straight down and mine the floor; gravity drops us in once it's gone.
        exec.requestRotation(Rotation(player.yRot, 90f))
        if (!isBlockPassable(breakPos)) {
            exec.breakBlock(breakPos)
        }
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        isDiggable(breakPos) && dest.toBlockPos().below().canStandOn()
}
