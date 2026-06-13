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
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor
import net.minecraft.core.BlockPos

/**
 * Mode B: rise through a solid ceiling — break the block above the head, then pillar up
 * (place a block underfoot and jump). [dest] = [src] + (0, 1, 0).
 *
 * Requires both breaking (ceiling) and placing (pillar block). When the ceiling is already
 * open, [MovementPillar] handles it instead, so this movement only applies to solid ceilings.
 */
class MovementDigUp(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.DIG) {

    // Block above the head we must clear to rise into the new level.
    private val ceiling: BlockPos = dest.toBlockPos().above()
    // Block placed in the vacated feet space while jumping.
    private val placeAt: BlockPos = src.toBlockPos()

    override fun cost(ctx: CalculationContext): Double {
        if (!ctx.canMutate || !ctx.allowBreak || !ctx.allowPlace) return Double.POSITIVE_INFINITY
        if (throwawayBlockSlot() == null) return Double.POSITIVE_INFINITY
        // Only relevant for a solid ceiling — open ceilings are MovementPillar's job.
        if (isBlockPassable(ceiling)) return Double.POSITIVE_INFINITY
        if (!isDiggable(ceiling)) return Double.POSITIVE_INFINITY
        val t = breakTicks(ceiling)
        if (!t.isFinite()) return Double.POSITIVE_INFINITY
        return t + PLACE_TICKS + MovementCost.JUMP_PENALTY
    }

    override fun blocksToBreak(): List<BlockPos> = listOf(ceiling)

    override fun blocksToPlace(): List<BlockPos> = listOf(placeAt)

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val pos = player.position()

        // Arrived on the freshly placed block at the new level.
        if (pos.y >= dest.y - 0.1 && player.onGround()) {
            return MovementStatus.SUCCESS
        }

        // Phase 1: clear the ceiling above us.
        if (!isBlockPassable(ceiling)) {
            exec.breakBlock(ceiling)
            return MovementStatus.RUNNING
        }

        // Phase 2: pillar up into the cleared space.
        exec.requestRotation(Rotation(player.yRot, 90f))
        if (player.onGround()) {
            exec.setJump(event)
        } else {
            exec.placeBlockAt(placeAt)
        }
        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        throwawayBlockSlot() != null && isDiggable(ceiling)
}
