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

import net.ccbluex.liquidbounce.utils.navigation.pathing.cost.NavCaps
import net.ccbluex.liquidbounce.utils.navigation.pathing.goal.GoalAdjacentTo
import net.ccbluex.liquidbounce.utils.navigation.pathing.goal.GoalBlock
import net.ccbluex.liquidbounce.utils.navigation.pathing.goal.NavGoal
import net.ccbluex.liquidbounce.utils.navigation.pathing.move.NavMove
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearch
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchLimits
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchOutcome
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchResult
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchWorkspace
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavBlockClass
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The planner, the search and the goals working together on synthetic terrain.
 *
 * These are the tests that check the engine's central design claim: with honest costs a single
 * search decides for itself whether to walk around an obstacle or dig through it. The previous
 * engine needed two passes and a comparison precisely because its costs could not be trusted to
 * make that call.
 */
class GroundSearchTest {

    private val floorY = 8

    /** A corridor: floor at [floorY], walls of unloaded space at the box edges. */
    private fun corridor(sizeX: Int = 40, sizeZ: Int = 7): NavTestTerrain =
        NavTestTerrain(sizeX, 24, sizeZ).apply { floor(floorY) }

    private fun search(
        terrain: NavTestTerrain,
        caps: NavCaps,
        from: BlockPos,
        goal: NavGoal,
    ): NavSearchResult = NavSearch.search(
        start = BlockPos.asLong(from.x, from.y, from.z),
        goal = goal,
        neighbors = GroundPlanner(terrain, caps),
        workspace = NavSearchWorkspace(),
        limits = NavSearchLimits(maxIterations = 200_000, heuristicWeight = 1.0),
    )

    private fun kindCounts(result: NavSearchResult): Map<Int, Int> =
        result.moves.groupBy { NavMove.kindOf(it) }.mapValues { it.value.size }

    /** Fast pickaxe: makes digging a genuine competitor to walking rather than a last resort. */
    private fun diggingCaps() = NavCaps(allowBreak = true, breakTicksPerHardness = 10.0)

    // -----------------------------------------------------------------------
    //  Plain walking
    // -----------------------------------------------------------------------

    @Test
    fun `open ground produces a direct route with no world changes`() {
        val terrain = corridor()

        val result = search(
            terrain, NavCaps.SAFE,
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome)
        assertTrue(
            result.moves.none { NavMove.mutatesWorld(NavMove.kindOf(it)) },
            "walking across open ground should not need to touch a single block",
        )
    }

    // -----------------------------------------------------------------------
    //  Walk versus dig, decided by cost alone
    // -----------------------------------------------------------------------

    @Test
    fun `a wall with a nearby gap is walked around even though digging is allowed`() {
        val terrain = corridor()
        // Full-height wall across the corridor, with a doorway one block off the direct line.
        terrain.box(20, floorY + 1, 0, 20, floorY + 3, 6, NavBlockClass.SOLID_FULL)
        terrain.box(20, floorY + 1, 4, 20, floorY + 2, 4, NavBlockClass.AIR)

        val result = search(
            terrain, diggingCaps(),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome)
        assertEquals(
            0,
            kindCounts(result)[NavMove.DIG] ?: 0,
            "a doorway one block away is cheaper than mining, so nothing should be dug",
        )
    }

    @Test
    fun `a wall with no way around is dug through`() {
        val terrain = corridor()
        terrain.box(20, floorY + 1, 0, 20, floorY + 3, 6, NavBlockClass.SOLID_FULL)

        val result = search(
            terrain, diggingCaps(),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome)
        assertTrue((kindCounts(result)[NavMove.DIG] ?: 0) > 0, "the only way through is to mine")
    }

    @Test
    fun `the same wall is impassable when breaking is forbidden`() {
        // The honest answer for a consumer that must not touch the world, rather than a route it
        // cannot actually walk.
        val terrain = corridor()
        terrain.box(20, floorY + 1, 0, 20, floorY + 3, 6, NavBlockClass.SOLID_FULL)

        val result = search(
            terrain, NavCaps(allowBreak = false),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertNotEquals(NavSearchOutcome.GOAL, result.outcome)
        assertTrue(
            result.path.all { BlockPos.getX(it) < 20 },
            "no part of the route may cross a wall it is not allowed to break",
        )
    }

    @Test
    fun `bedrock is not dug through even with breaking allowed`() {
        val terrain = corridor()
        terrain.box(
            20, floorY + 1, 0, 20, floorY + 3, 6,
            NavBlockClass.SOLID_FULL, NavBlockClass.DIG_UNBREAKABLE,
        )

        val result = search(
            terrain, diggingCaps(),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertNotEquals(NavSearchOutcome.GOAL, result.outcome)
    }

    @Test
    fun `a slow tool tips the decision back toward walking around`() {
        // Same terrain, same permissions - only the tool differs. The route changes because the
        // cost model actually reflects how long mining will take.
        val terrain = corridor(sizeX = 40, sizeZ = 7)
        terrain.box(20, floorY + 1, 0, 20, floorY + 3, 5, NavBlockClass.SOLID_FULL)
        terrain.box(20, floorY + 1, 6, 20, floorY + 2, 6, NavBlockClass.AIR)

        val withFastTool = search(
            terrain, NavCaps(allowBreak = true, breakTicksPerHardness = 1.0),
            BlockPos(1, floorY + 1, 0),
            GoalBlock(BlockPos(38, floorY + 1, 0)),
        )
        val withSlowTool = search(
            terrain, NavCaps(allowBreak = true, breakTicksPerHardness = 400.0),
            BlockPos(1, floorY + 1, 0),
            GoalBlock(BlockPos(38, floorY + 1, 0)),
        )

        assertEquals(NavSearchOutcome.GOAL, withFastTool.outcome)
        assertEquals(NavSearchOutcome.GOAL, withSlowTool.outcome)
        assertTrue(
            (kindCounts(withFastTool)[NavMove.DIG] ?: 0) > 0,
            "with an instant tool, mining straight through should win",
        )
        assertEquals(
            0,
            kindCounts(withSlowTool)[NavMove.DIG] ?: 0,
            "with a hopeless tool, the detour should win",
        )
    }

    @Test
    fun `a goal buried in solid rock is tunnelled to within a sane budget`() {
        // Underground goals are the case where the heuristic is least useful: it prices remaining
        // distance at walking speed while every actual move costs a mining swing, so the search is
        // tempted to exhaust every cheap detour first. If this needs an implausible iteration budget
        // then digging routes do not work in practice, whatever the edges say.
        val size = 48
        val terrain = NavTestTerrain(size, 24, size, fill = NavBlockClass.SOLID_FULL)
        // A small pocket of air to stand in.
        terrain.box(1, floorY + 1, 1, 3, floorY + 2, 3, NavBlockClass.AIR)

        val goal = BlockPos(40, floorY + 1, 40)
        terrain.box(goal.x, goal.y, goal.z, goal.x, goal.y + 1, goal.z, NavBlockClass.AIR)

        val result = search(
            terrain,
            NavCaps(allowBreak = true, breakTicksPerHardness = 100.0),
            BlockPos(2, floorY + 1, 2),
            GoalBlock(goal),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome, "failed to tunnel to a buried goal")
        assertTrue((kindCounts(result)[NavMove.DIG] ?: 0) > 0, "reaching it requires mining")
        assertTrue(
            result.expansions < 50_000,
            "tunnelling took ${result.expansions} expansions, past the service's budget",
        )
    }

    // -----------------------------------------------------------------------
    //  Building
    // -----------------------------------------------------------------------

    @Test
    fun `a gap in the floor is bridged when placing is allowed`() {
        val terrain = corridor()
        for (z in 0 until 7) {
            for (x in 18..21) {
                terrain.set(x, floorY, z, NavBlockClass.AIR)
            }
        }

        val result = search(
            terrain, NavCaps(allowPlace = true, placeableBlocks = 64, allowParkour = false),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome)
        assertTrue((kindCounts(result)[NavMove.PLACE] ?: 0) > 0, "the gap has to be bridged")
    }

    @Test
    fun `placement count is reported so a route can be checked against what is carried`() {
        // The capability flag only says placing is permitted; how much a whole route adds up to is
        // what decides whether the player can actually finish it.
        val terrain = corridor()
        for (z in 0 until 7) {
            for (x in 18..21) {
                terrain.set(x, floorY, z, NavBlockClass.AIR)
            }
        }

        val result = search(
            terrain, NavCaps(allowPlace = true, placeableBlocks = 64, allowParkour = false),
            BlockPos(1, floorY + 1, 3),
            GoalBlock(BlockPos(38, floorY + 1, 3)),
        )

        val counted = NavMove.placementsIn(result.moves)
        assertTrue(counted > 0)
        assertEquals(
            counted,
            result.moves.count { NavMove.consumesBlock(NavMove.kindOf(it)) },
            "the helper the service budgets with must agree with the moves on the route",
        )
    }

    // -----------------------------------------------------------------------
    //  Goals used by mining consumers
    // -----------------------------------------------------------------------

    @Test
    fun `GoalAdjacentTo stops within reach instead of on top of the target`() {
        // What a mining consumer wants: get close enough to interact, do not try to occupy the
        // block itself, which is impossible for anything solid.
        val terrain = corridor()
        val ore = BlockPos(30, floorY + 1, 3)
        terrain.set(ore.x, ore.y, ore.z, NavBlockClass.SOLID_FULL)

        val result = search(
            terrain, NavCaps.SAFE,
            BlockPos(1, floorY + 1, 3),
            GoalAdjacentTo(ore),
        )

        assertEquals(NavSearchOutcome.GOAL, result.outcome)
        val end = result.destination()
        assertNotEquals(
            BlockPos.asLong(ore.x, ore.y, ore.z),
            end,
            "the route must not end inside the block it is meant to reach",
        )

        val dx = BlockPos.getX(end) - ore.x
        val dy = BlockPos.getY(end) - ore.y
        val dz = BlockPos.getZ(end) - ore.z
        val distance = Math.sqrt((dx * dx + dy * dy + dz * dz).toDouble())
        assertTrue(distance <= GoalAdjacentTo.DEFAULT_REACH, "ended $distance away, out of reach")
    }
}
