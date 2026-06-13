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

import net.ccbluex.liquidbounce.utils.block.state
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findBestToolToMineBlock
import net.ccbluex.liquidbounce.utils.item.getDestroySpeedWithEnchantment
import net.ccbluex.liquidbounce.utils.item.isFullBlock
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.FallingBlock
import kotlin.math.ceil

/**
 * Mode B (break / place) helpers — resource lookup and cost estimation.
 *
 * Block/world reads happen on the calculation thread, following the same accepted precedent
 * as the rest of [MovementHelper] (results are re-validated on the main thread before commit).
 */

/** Approximate ticks for a single block placement (rotate + click). */
const val PLACE_TICKS = 4.0

/** Cheapest fallback dig time used when we cannot estimate precisely (e.g. creative). */
private const val INSTANT_BREAK_TICKS = 1.0

/** Best mining tool currently in the hotbar for [state], or null (bare hand / none). */
fun bestDigToolSlot(pos: BlockPos): HotbarItemSlot? {
    val state = pos.state ?: return null
    return Slots.Hotbar.findBestToolToMineBlock(state, ignoreDurability = false)
}

/** First hotbar slot holding a full-cube, non-gravity block suitable for bridging/pillaring. */
fun throwawayBlockSlot(): HotbarItemSlot? = Slots.Hotbar.firstOrNull { slot ->
    val stack = slot.itemStack
    if (stack.isEmpty || !stack.isFullBlock()) return@firstOrNull false
    val block = (stack.item as? net.minecraft.world.item.BlockItem)?.block ?: return@firstOrNull false
    // Avoid sand/gravel etc. — they fall and break the structure we build.
    block !is FallingBlock
}

/**
 * True if the block at [pos] can be dug through to traverse it (solid, breakable, not a fluid).
 * Fluids and unbreakable blocks (bedrock, getDestroySpeed < 0) return false.
 */
fun isDiggable(pos: BlockPos): Boolean {
    val state = pos.state ?: return false
    if (state.isAir) return true
    if (!state.fluidState.isEmpty) return false
    if (player.isCreative) return true
    return state.getDestroySpeed(world, pos) >= 0f
}

/**
 * Estimated ticks to break the block at [pos] with the best available hotbar tool.
 * Returns [Double.POSITIVE_INFINITY] if the block is unbreakable.
 * Air returns 0.
 */
fun breakTicks(pos: BlockPos): Double {
    val state = pos.state ?: return Double.POSITIVE_INFINITY
    if (state.isAir) return 0.0
    if (!state.fluidState.isEmpty) return Double.POSITIVE_INFINITY
    if (player.isCreative) return INSTANT_BREAK_TICKS

    val hardness = state.getDestroySpeed(world, pos)
    if (hardness < 0f) return Double.POSITIVE_INFINITY
    if (hardness == 0f) return INSTANT_BREAK_TICKS

    val tool = Slots.Hotbar.findBestToolToMineBlock(state, ignoreDurability = false)
    val speed = (tool?.itemStack?.getDestroySpeedWithEnchantment(state) ?: 1f).coerceAtLeast(1f)
    val correctTool = tool?.itemStack?.isCorrectToolForDrops(state) ?: false
    // Vanilla destroy-progress divisor: 30 with the correct tool, 100 otherwise.
    val divisor = if (correctTool) 30f else 100f

    val damagePerTick = speed / hardness / divisor
    if (damagePerTick <= 0f) return Double.POSITIVE_INFINITY
    return ceil(1.0 / damagePerTick).coerceAtLeast(INSTANT_BREAK_TICKS)
}
