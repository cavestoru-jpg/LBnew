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
 * Mode B: pillar straight up by one block — jump and place a block in the vacated feet space.
 * [dest] = [src] + (0, 1, 0).
 */
class MovementPillar(src: PathNode, dest: PathNode) : Movement(src, dest, MovementKind.PILLAR) {

    private val placeAt: BlockPos = src.toBlockPos()

    override fun cost(ctx: CalculationContext): Double {
        if (!ctx.allowPlace) return Double.POSITIVE_INFINITY
        if (throwawayBlockSlot() == null) return Double.POSITIVE_INFINITY
        // Need head clearance at the new standing level.
        if (!isBlockPassable(dest.toBlockPos().above())) return Double.POSITIVE_INFINITY
        return PLACE_TICKS + MovementCost.JUMP_PENALTY
    }

    override fun blocksToPlace(): List<BlockPos> = listOf(placeAt)

    override fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus {
        val pos = player.position()

        // Arrived: standing on the freshly placed block at the new level.
        if (pos.y >= dest.y - 0.1 && player.onGround()) {
            return MovementStatus.SUCCESS
        }

        // Look straight down at the block we are pillaring on.
        exec.requestRotation(Rotation(player.yRot, 90f))

        if (player.onGround()) {
            // On the ground — jump to clear the feet block so we can place under us.
            exec.setJump(event)
        } else {
            // Airborne — keep trying to place; it only succeeds near the apex when our
            // hitbox no longer overlaps the target cell.
            exec.placeBlockAt(placeAt)
        }

        return MovementStatus.RUNNING
    }

    override fun isStillValid(ctx: CalculationContext): Boolean =
        isBlockPassable(dest.toBlockPos().above()) && throwawayBlockSlot() != null
}
