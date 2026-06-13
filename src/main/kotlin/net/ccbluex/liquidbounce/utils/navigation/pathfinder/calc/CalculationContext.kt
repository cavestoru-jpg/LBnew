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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc

import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementKind

/**
 * Immutable snapshot of settings and world context passed into the off-thread path calculator.
 *
 * Block/world reads happen on the Minecraft world during A*, following the same pattern as
 * AStarMode.kt in this codebase (accepted precedent). Results are re-validated on the main
 * thread by PathExecutor before each movement is committed.
 *
 * [canMutate] drives the two-pass auto strategy: pass 1 runs with `canMutate = false` (pure
 * navigation), and only if that finds no path do we run pass 2 with `canMutate = true`, which
 * unlocks dig/pillar/place (subject to [allowBreak]/[allowPlace]).
 */
data class CalculationContext(
    // Movement capabilities
    val allowParkour: Boolean = false,
    val allowFallDamage: Boolean = false,
    val maxFallBlocks: Int = 3,
    val canSprint: Boolean = true,

    // World-mutating capabilities (only used when canMutate = true)
    val allowBreak: Boolean = false,
    val allowPlace: Boolean = false,
    val canMutate: Boolean = false,

    // Path smoothing — applied post-calculation, pure-navigation paths only
    val smoothing: Boolean = true,
) {
    fun allowedKinds(): Set<MovementKind> = buildSet {
        add(MovementKind.WALK)
        add(MovementKind.DIAGONAL)
        add(MovementKind.ASCEND)
        add(MovementKind.DESCEND)
        add(MovementKind.FALL)
        add(MovementKind.CLIMB)
        add(MovementKind.SWIM)
        if (allowParkour) add(MovementKind.PARKOUR)
        if (canMutate) {
            if (allowBreak) add(MovementKind.DIG)
            if (allowPlace) {
                add(MovementKind.PILLAR)
                add(MovementKind.PLACE)
            }
        }
    }

    /** Smooth only pure-navigation paths; dig/place paths run movement-by-movement. */
    val smoothingEnabled: Boolean get() = smoothing && !canMutate
}
