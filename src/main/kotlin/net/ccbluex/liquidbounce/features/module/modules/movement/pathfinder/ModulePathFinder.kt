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

package net.ccbluex.liquidbounce.features.module.modules.movement.pathfinder

import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.PathConfig
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.PathManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup

/**
 * PathFinder module
 *
 * Computes and renders a navigation path to the target, optionally breaking or placing blocks.
 */
object ModulePathFinder : ClientModule("PathFinder", ModuleCategories.MOVEMENT) {

    // Auto strategy: walk if a pure-navigation route exists, otherwise dig/place the shortest route.
    // AllowBreak / AllowPlace are permissions for that fallback, not a forced mode.
    private val allowParkour by boolean("AllowParkour", false)
    private val allowFallDamage by boolean("AllowFallDamage", false)
    private val maxFallBlocks by int("MaxFall", 3, 1..10, "blocks")
    private val sprint by boolean("Sprint", true)
    private val smoothing by boolean("Smoothing", true)
    private val allowBreak by boolean("AllowBreak", true)
    private val allowPlace by boolean("AllowPlace", true)

    // Weighted-A* greediness. Higher = dives toward the goal faster (better beyond render distance
    // and quicker calculation), lower = closer to optimal but slower. 1.0 = plain A*.
    private val greediness by float("Greediness", 1.3f, 1.0f..3.0f)

    val rotations = tree(RotationsValueGroup(this))

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { event ->
        if (event.moduleName == name && !event.enabled) {
            PathManager.stop()
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val path = PathManager.currentPath ?: return@handler
        renderEnvironmentForWorld(event.matrixStack) {
            PathBlockRenderer.render(this, path, event.partialTicks)
        }
    }

    fun buildConfig(): PathConfig = PathConfig(
        allowParkour = allowParkour,
        allowFallDamage = allowFallDamage,
        maxFallBlocks = maxFallBlocks,
        canSprint = sprint,
        allowBreak = allowBreak,
        allowPlace = allowPlace,
        smoothing = smoothing,
        heuristicWeight = greediness.toDouble(),
    )
}
