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
 * Mode B: bridge across a gap — place a support block under the destination, then walk onto it.
 * [dest] is a cardinal neighbour at the same Y whose floor ([dest].below) is missing.
 */
class MovementPlace(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.PLACE) {

    private val support: BlockPos = dest.toBlockPos().below()

    override fun cost(ctx: CalculationContext): Double {
        if (!ctx.allowPlace) return Double.POSITIVE_INFINITY
        if (throwawayBlockSlot() == null) return Double.POSITIVE_INFINITY
        // Body must fit at the destination.
        if (!isPassable(dest.toBlockPos())) return Double.POSITIVE_INFINITY
        // Only relevant when there is no existing floor (otherwise Traverse handles it).
        if (canStandOnAt(support)) return Double.POSITIVE_INFINITY
        // We bridge off our current floor — it must be solid to place against.
        if (!canStandOnAt(src.toBlockPos().below())) return Double.POSITIVE_INFINITY
        return MovementCost.WALK + PLACE_TICKS
    }

    override fun blocksToPlace(): List<BlockPos> = listOf(support)

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        // Phase 1: lay the support block while sneaking so we don't walk off the edge.
        if (!support.canStandOn()) {
            exec.setSneak(event)
            exec.placeBlockAt(support)
            return MovementStatus.RUNNING
        }

        // Phase 2: walk onto it.
        val target = dest.toVec3d(0.5, 0.0, 0.5)
        val pos = player.position()
        val dx = target.x - pos.x
        val dz = target.z - pos.z
        if (dx * dx + dz * dz < ARRIVAL_DIST_SQ) return MovementStatus.SUCCESS

        exec.steerToward(target, event)
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        throwawayBlockSlot() != null && isPassable(dest.toBlockPos())
}
