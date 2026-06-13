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

import net.ccbluex.liquidbounce.utils.block.canStandOn
import net.ccbluex.liquidbounce.utils.block.state
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.math.allEmpty
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.minecraft.core.BlockPos
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.phys.AABB
import kotlin.math.sqrt

/**
 * Movement cost constants in ticks.
 * Based on vanilla sprint speed ~5.612 m/s (~0.2806 m/tick).
 */
object MovementCost {
    const val WALK = 4.63        // ~4.317 m/s, 1 block
    const val SPRINT = 3.56      // ~5.612 m/s, 1 block — used for heuristic
    const val DIAGONAL = 5.04    // SPRINT * sqrt(2)
    const val JUMP_PENALTY = 3.0
    const val FALL_PER_BLOCK = 1.0
    const val CLIMB_UP = 8.0     // ladders/vines are slow
    const val CLIMB_DOWN = 4.0
    const val SWIM = 9.0         // swimming is slow
    const val ASCEND = SPRINT + JUMP_PENALTY
    // Flat surface movement (standing water level) penalty
    const val WATER_SURFACE = SWIM * 0.7
}

/**
 * Player AABB dimensions for collision checks (standing pose).
 * Width: 0.6, Height: 1.8 → we check 1x2 above feet.
 */
private val PLAYER_WIDTH = 0.6
private val PLAYER_HEIGHT = 1.8

/**
 * Returns true if a 2-block-tall player can stand at [pos]:
 * - solid ground below (at pos.down)
 * - air/passable at pos (feet)
 * - air/passable at pos.above (head)
 */
fun canStandAt(pos: PathNode): Boolean {
    val bp = pos.toBlockPos()
    return bp.below().canStandOn() && isPassable(bp) && isPassable(bp.above())
}

fun canStandAt(x: Int, y: Int, z: Int): Boolean = canStandAt(PathNode(x, y, z))

/**
 * Returns true if a 2-block-tall player can occupy the column at [bp]:
 * feet block and head block must both be passable.
 */
fun isPassable(bp: BlockPos): Boolean {
    val box = AABB(
        bp.x.toDouble(), bp.y.toDouble(), bp.z.toDouble(),
        bp.x + 1.0, bp.y + PLAYER_HEIGHT, bp.z + 1.0
    )
    return world.getBlockCollisions(player, box).allEmpty()
}

/** Can the player walk through this single block position (no collision)? */
fun isBlockPassable(bp: BlockPos): Boolean {
    val box = AABB(
        bp.x.toDouble(), bp.y.toDouble(), bp.z.toDouble(),
        bp.x + 1.0, bp.y + 1.0, bp.z + 1.0
    )
    return world.getBlockCollisions(player, box).allEmpty()
}

/** Is this block a fluid (water/lava)? */
fun isFluid(bp: BlockPos): Boolean {
    val state = bp.state ?: return false
    return !state.fluidState.isEmpty
}

fun isWater(bp: BlockPos): Boolean {
    val state = bp.state ?: return false
    return state.fluidState.`is`(FluidTags.WATER)
}

/** Is this a climbable block (ladder/vine/etc.)? */
fun isClimbable(bp: BlockPos): Boolean {
    val state = bp.state ?: return false
    return state.`is`(BlockTags.CLIMBABLE)
}

/**
 * Returns true if the block at [bp] prevents fall damage (water, cobweb, powder snow, etc.).
 */
fun isFallDamageBlocking(bp: BlockPos): Boolean {
    val state = bp.state ?: return false
    val block = state.block
    return !state.fluidState.isEmpty ||
        state.`is`(net.minecraft.world.level.block.Blocks.COBWEB) ||
        state.`is`(net.minecraft.world.level.block.Blocks.POWDER_SNOW)
}

/**
 * Estimate ticks to fall [blocks] blocks in free fall.
 * Using simplified: time ≈ sqrt(2*blocks/9.8) * 20 ticks/s
 */
fun freeFallTicks(blocks: Int): Double {
    if (blocks <= 0) return 0.0
    return sqrt(2.0 * blocks / 9.8) * 20.0
}

/**
 * True if a player can diagonal-step from [src] to [src+(dx,0,dz)]:
 * both orthogonal intermediate blocks must also be passable.
 * (Standard MC diagonal anti-corner-cut rule.)
 */
fun isDiagonalPassable(src: PathNode, dx: Int, dz: Int): Boolean {
    if (!isPassable(BlockPos(src.x + dx, src.y, src.z)) ||
        !isPassable(BlockPos(src.x, src.y, src.z + dz)) ||
        !isPassable(BlockPos(src.x + dx, src.y, src.z + dz)) ||
        // head clearance at orthogonal corners too
        !isBlockPassable(BlockPos(src.x + dx, src.y + 1, src.z)) ||
        !isBlockPassable(BlockPos(src.x, src.y + 1, src.z + dz)) ||
        !isBlockPassable(BlockPos(src.x + dx, src.y + 1, src.z + dz))
    ) return false
    // Ground continuity: destination must be standable
    return BlockPos(src.x + dx, src.y - 1, src.z + dz).canStandOn() ||
        isFluid(BlockPos(src.x + dx, src.y, src.z + dz))
}
