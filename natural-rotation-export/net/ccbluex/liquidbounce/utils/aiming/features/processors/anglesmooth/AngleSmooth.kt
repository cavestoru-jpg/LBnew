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
package net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth

import net.ccbluex.liquidbounce.config.types.group.Mode
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.RotationProcessor

/**
 * An [AngleSmooth]'er, but as choice
 */
abstract class AngleSmooth(
    name: String,
    override val parent: ModeValueGroup<*>,
    aliases: List<String> = emptyList()
) : Mode(name, aliases), RotationProcessor {
    abstract fun calculateTicks(
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Int

    /**
     * Whether this smoother wants a *fanned* (randomized) aim anchor instead of the single
     * deterministic best point. Strong humanizers (Human, Stochastic) move the crosshair so
     * convincingly that a fixed per-click anchor becomes their weakest tell — the click target
     * is identical every time for the same geometry. Returning true makes KillAura pick a random
     * spot from the few closest valid points each click, killing that determinism while keeping
     * misses low (picks stay visible, in-range, near the current rotation).
     */
    open val prefersFannedAimPoint: Boolean get() = false
}
