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
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor

enum class MovementKind(val color: Color4b) {
    WALK(Color4b(240, 240, 240, 200)),
    DIAGONAL(Color4b(220, 220, 255, 200)),
    ASCEND(Color4b(100, 200, 255, 220)),
    DESCEND(Color4b(255, 180, 80, 220)),
    FALL(Color4b(255, 120, 30, 220)),
    PARKOUR(Color4b(80, 255, 220, 230)),
    CLIMB(Color4b(80, 220, 180, 220)),
    SWIM(Color4b(60, 120, 255, 200)),
    // Phase 2
    DIG(Color4b(220, 60, 60, 230)),
    PILLAR(Color4b(60, 200, 80, 230)),
    PLACE(Color4b(80, 220, 100, 220)),
}

enum class MovementStatus {
    RUNNING,
    SUCCESS,
    FAILED,
    UNREACHABLE,
}

/**
 * A single edge in the navigation graph: a transition from [src] to [dest].
 *
 * [cost] is evaluated during pathfinding (possibly off-thread, block-geometry only).
 * [execute] is called on the main thread once per tick while this movement is active.
 * [isStillValid] is the cheap re-check for the replanner.
 */
sealed class Movement(
    val src: PathNode,
    val dest: PathNode,
    val kind: MovementKind,
) {
    /** Cost in ticks. Returns Double.POSITIVE_INFINITY if this edge is impossible. */
    abstract fun cost(ctx: CalculationContext): Double

    /** Drive player input/rotation for one tick. Returns current execution status. */
    abstract fun execute(exec: PathExecutor, event: MovementInputEvent): MovementStatus

    /** Cheap world-state re-check. False → replan immediately. */
    abstract fun isStillValid(ctx: CalculationContext): Boolean

    val color: Color4b get() = kind.color

    /** Blocks this movement needs to dig (Phase 2). */
    open fun blocksToBreak(): List<net.minecraft.core.BlockPos> = emptyList()

    /** Blocks this movement needs to place (Phase 2). */
    open fun blocksToPlace(): List<net.minecraft.core.BlockPos> = emptyList()
}
