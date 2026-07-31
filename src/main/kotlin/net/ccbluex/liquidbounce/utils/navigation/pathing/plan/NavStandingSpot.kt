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

package net.ccbluex.liquidbounce.utils.navigation.pathing.plan

import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavBlockClass
import net.minecraft.core.BlockPos

/**
 * Whether a player can hold a given block position, and where to put them if not.
 *
 * The single answer to "can I stand here", shared by the planner's inner loop and by everything that
 * has to turn a position a user pointed at into one a route can actually end on. Keeping the two in
 * separate copies is how a goal ends up being something the search can never satisfy: the caller
 * thinks the spot is fine, the planner disagrees, and the search can only report that by exhausting
 * everything reachable first.
 */
object NavStandingSpot {

    /** Does a two-block-tall body fit in this column, ignoring what holds it up? */
    fun bodyFits(source: NavBlockSource, x: Int, y: Int, z: Int): Boolean =
        NavBlockClass.isPassable(source.navClass(x, y, z)) &&
            NavBlockClass.isPassable(source.navClass(x, y + 1, z))

    /** Can the player hold this position, whether by standing, floating or hanging on? */
    fun canOccupy(source: NavBlockSource, x: Int, y: Int, z: Int, allowSwim: Boolean): Boolean {
        if (!bodyFits(source, x, y, z)) return false
        val feet = source.navClass(x, y, z)
        if (feet == NavBlockClass.CLIMBABLE) return true
        if (allowSwim && feet == NavBlockClass.WATER) return true
        return NavBlockClass.isStandable(source.navClass(x, y - 1, z))
    }

    /**
     * Moves a requested position to somewhere a player can actually be.
     *
     * Two different failures need opposite corrections, so they are handled separately rather than
     * by searching blindly in both directions:
     *
     * - **No room for the body.** The position is inside something solid, which is what pointing at
     *   the ground gives you — plants have no collision, so the crosshair ray reports the dirt
     *   underneath. Climbing finds the space just above it.
     * - **Nothing underfoot.** The position is in mid-air. Falling down the column finds whatever
     *   is actually holding weight, which is where a player who walked there would end up anyway.
     *
     * Returns the original position when neither correction finds anything, leaving the caller to
     * report an honest failure rather than silently walking somewhere else.
     */
    fun resolve(
        source: NavBlockSource,
        target: BlockPos,
        allowSwim: Boolean = true,
        maxLift: Int = DEFAULT_MAX_LIFT,
        maxDrop: Int = DEFAULT_MAX_DROP,
    ): BlockPos {
        if (canOccupy(source, target.x, target.y, target.z, allowSwim)) return target

        if (bodyFits(source, target.x, target.y, target.z)) {
            for (drop in 1..maxDrop) {
                val y = target.y - drop
                if (canOccupy(source, target.x, y, target.z, allowSwim)) return BlockPos(target.x, y, target.z)
                // Stop at the first thing that blocks the body: anything past it is inside terrain
                // and belongs to a different surface entirely.
                if (!bodyFits(source, target.x, y, target.z)) break
            }
            return target
        }

        for (lift in 1..maxLift) {
            val y = target.y + lift
            if (canOccupy(source, target.x, y, target.z, allowSwim)) return BlockPos(target.x, y, target.z)
        }
        return target
    }

    /** Why [canOccupy] would refuse, phrased for a human. Returns [STANDABLE] when it would not. */
    fun describe(source: NavBlockSource, x: Int, y: Int, z: Int, allowSwim: Boolean): String {
        val below = source.navClass(x, y - 1, z)
        val feet = source.navClass(x, y, z)
        val head = source.navClass(x, y + 1, z)

        val reasons = buildList {
            if (!NavBlockClass.isPassable(feet)) add("feet blocked by ${NavBlockClass.nameOf(feet)}")
            if (!NavBlockClass.isPassable(head)) add("head blocked by ${NavBlockClass.nameOf(head)}")
            val supported = NavBlockClass.isStandable(below) ||
                feet == NavBlockClass.CLIMBABLE ||
                (allowSwim && feet == NavBlockClass.WATER)
            if (!supported) add("nothing to stand on (${NavBlockClass.nameOf(below)} below)")
        }

        return if (reasons.isEmpty()) STANDABLE else reasons.joinToString("; ")
    }

    /** What [describe] returns when the position is fine. */
    const val STANDABLE = "standable"

    /** Enough to step out of a floor, a slab and a carpet stacked together. */
    const val DEFAULT_MAX_LIFT = 3

    /** Enough to fall from build height to bedrock, so a mid-air target always finds ground. */
    const val DEFAULT_MAX_DROP = 384
}
