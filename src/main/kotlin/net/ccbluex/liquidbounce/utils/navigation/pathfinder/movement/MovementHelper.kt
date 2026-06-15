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

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.ccbluex.liquidbounce.utils.block.canStandOn
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.math.allEmpty
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.minecraft.core.BlockPos
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.block.state.BlockState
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
private const val PLAYER_HEIGHT = 1.8

// ---------------------------------------------------------------------------
//  Per-calculation world cache
// ---------------------------------------------------------------------------

/**
 * Single-thread, per-calculation snapshot cache for the pathfinder.
 *
 * A* re-reads the same block positions many times — a given block is the "below", "feet" and
 * "head" of several neighbour evaluations, and neighbouring nodes share most of their checks.
 * Each raw read hits getBlockState / getBlockCollisions, which dominates calculation time.
 * This memoises block states and the derived boolean predicates per packed BlockPos (and chunk
 * load state per chunk) for the lifetime of a single calculation.
 *
 * It is installed as a thread-local for the duration of [PathWorld.runCached], which the path
 * calculator runs synchronously on a single Dispatchers.Default thread. When no cache is
 * installed (e.g. the executor's main-thread re-validation) the helpers fall back to direct reads.
 */
class PathWorldCache {
    private val states = Long2ObjectOpenHashMap<BlockState?>()
    private val passColumn = Long2ByteOpenHashMap().apply { defaultReturnValue(UNSET) }
    private val passSingle = Long2ByteOpenHashMap().apply { defaultReturnValue(UNSET) }
    private val standOn = Long2ByteOpenHashMap().apply { defaultReturnValue(UNSET) }
    private val loadedChunks = Long2ByteOpenHashMap().apply { defaultReturnValue(UNSET) }

    fun state(bp: BlockPos): BlockState? {
        val key = BlockPos.asLong(bp.x, bp.y, bp.z)
        if (states.containsKey(key)) return states.get(key)
        val s = computeState(bp)
        states.put(key, s)
        return s
    }

    fun isPassable(bp: BlockPos): Boolean =
        cachedBool(passColumn, BlockPos.asLong(bp.x, bp.y, bp.z)) { computeIsPassable(bp) }
    fun isBlockPassable(bp: BlockPos): Boolean =
        cachedBool(passSingle, BlockPos.asLong(bp.x, bp.y, bp.z)) { computeIsBlockPassable(bp) }
    fun canStandOn(bp: BlockPos): Boolean =
        cachedBool(standOn, BlockPos.asLong(bp.x, bp.y, bp.z)) { computeCanStandOn(bp) }

    fun isChunkLoaded(x: Int, z: Int): Boolean {
        // Pack (chunkX, chunkZ) into a long; mask the low half so negative coords don't collide.
        val key = ((x shr 4).toLong() shl 32) or ((z shr 4).toLong() and 0xFFFFFFFFL)
        val cached = loadedChunks.get(key)
        if (cached != UNSET) return cached == TRUE
        val v = computeChunkLoaded(x, z)
        loadedChunks.put(key, if (v) TRUE else FALSE)
        return v
    }

    private inline fun cachedBool(map: Long2ByteOpenHashMap, key: Long, compute: () -> Boolean): Boolean {
        val cached = map.get(key)
        if (cached != UNSET) return cached == TRUE
        val v = compute()
        map.put(key, if (v) TRUE else FALSE)
        return v
    }

    companion object {
        const val UNSET: Byte = -1
        const val FALSE: Byte = 0
        const val TRUE: Byte = 1
    }
}

/** Thread-local holder for the active [PathWorldCache]. */
object PathWorld {
    private val active = ThreadLocal<PathWorldCache?>()

    val cache: PathWorldCache? get() = active.get()

    /**
     * Installs a fresh cache for the duration of [block]. Must wrap a synchronous, single-thread
     * computation (the A* search) — the cache is not safe to share across threads.
     */
    inline fun <T> runCached(block: () -> T): T {
        install()
        try {
            return block()
        } finally {
            clear()
        }
    }

    @PublishedApi
    internal fun install() {
        active.set(PathWorldCache())
    }

    @PublishedApi
    internal fun clear() {
        active.remove()
    }
}

// ---------------------------------------------------------------------------
//  Public predicates — cache-aware, fall back to direct world reads
// ---------------------------------------------------------------------------

/** Cached block-state read (mirrors BlockPos.state but goes through the active cache). */
fun cachedState(bp: BlockPos): BlockState? = PathWorld.cache?.state(bp) ?: computeState(bp)

private fun computeState(bp: BlockPos): BlockState? = mc.level?.getBlockState(bp)

/**
 * Returns true if a 2-block-tall player can stand at [pos]:
 * - solid ground below (at pos.down)
 * - air/passable at pos (feet)
 * - air/passable at pos.above (head)
 */
fun canStandAt(pos: PathNode): Boolean {
    val bp = pos.toBlockPos()
    return canStandOnAt(bp.below()) && isPassable(bp) && isPassable(bp.above())
}

fun canStandAt(x: Int, y: Int, z: Int): Boolean = canStandAt(PathNode(x, y, z))

/** Cache-aware version of [canStandOn]. */
fun canStandOnAt(bp: BlockPos): Boolean = PathWorld.cache?.canStandOn(bp) ?: computeCanStandOn(bp)

private fun computeCanStandOn(bp: BlockPos): Boolean = bp.canStandOn()

/**
 * Returns true if a 2-block-tall player can occupy the column at [bp]:
 * feet block and head block must both be passable.
 */
fun isPassable(bp: BlockPos): Boolean = PathWorld.cache?.isPassable(bp) ?: computeIsPassable(bp)

private fun computeIsPassable(bp: BlockPos): Boolean {
    val box = AABB(
        bp.x.toDouble(), bp.y.toDouble(), bp.z.toDouble(),
        bp.x + 1.0, bp.y + PLAYER_HEIGHT, bp.z + 1.0
    )
    return world.getBlockCollisions(player, box).allEmpty()
}

/** Can the player walk through this single block position (no collision)? */
fun isBlockPassable(bp: BlockPos): Boolean = PathWorld.cache?.isBlockPassable(bp) ?: computeIsBlockPassable(bp)

private fun computeIsBlockPassable(bp: BlockPos): Boolean {
    val box = AABB(
        bp.x.toDouble(), bp.y.toDouble(), bp.z.toDouble(),
        bp.x + 1.0, bp.y + 1.0, bp.z + 1.0
    )
    return world.getBlockCollisions(player, box).allEmpty()
}

/**
 * Whether the chunk containing the column ([x], [z]) is loaded.
 *
 * Used by the calculator to stop A* from expanding into unloaded chunks — instead of treating
 * unknown blocks as air, the search halts at the loaded boundary and the player walks to the
 * frontier, letting new chunks stream in before re-planning. This is what makes navigation past
 * the render distance behave correctly.
 */
fun isChunkLoaded(x: Int, z: Int): Boolean = PathWorld.cache?.isChunkLoaded(x, z) ?: computeChunkLoaded(x, z)

private fun computeChunkLoaded(x: Int, z: Int): Boolean =
    mc.level?.hasChunkAt(x, z) ?: false

/** Is this block a fluid (water/lava)? */
fun isFluid(bp: BlockPos): Boolean {
    val state = cachedState(bp) ?: return false
    return !state.fluidState.isEmpty
}

fun isWater(bp: BlockPos): Boolean {
    val state = cachedState(bp) ?: return false
    return state.fluidState.`is`(FluidTags.WATER)
}

/** Is this a climbable block (ladder/vine/etc.)? */
fun isClimbable(bp: BlockPos): Boolean {
    val state = cachedState(bp) ?: return false
    return state.`is`(BlockTags.CLIMBABLE)
}

/**
 * Returns true if the block at [bp] prevents fall damage (water, cobweb, powder snow, etc.).
 */
fun isFallDamageBlocking(bp: BlockPos): Boolean {
    val state = cachedState(bp) ?: return false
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
    return canStandOnAt(BlockPos(src.x + dx, src.y - 1, src.z + dz)) ||
        isFluid(BlockPos(src.x + dx, src.y, src.z + dz))
}
