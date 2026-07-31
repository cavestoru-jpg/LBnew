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

package net.ccbluex.liquidbounce.features.module.modules.movement.nav

import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathing.NavService
import net.ccbluex.liquidbounce.utils.navigation.pathing.cost.NavCaps
import net.ccbluex.liquidbounce.utils.navigation.pathing.exec.NavHotbar
import net.ccbluex.liquidbounce.utils.navigation.pathing.route.NavMount
import net.ccbluex.liquidbounce.utils.navigation.pathing.route.NavMountSteering
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavWorld
import net.minecraft.world.level.block.Blocks

/**
 * Navigation module: the in-game face of the `pathing` engine.
 *
 * Holds the settings a route is planned under and renders whatever is currently being walked. The
 * engine itself lives in [NavService] and does not depend on this module — other consumers
 * (AutoMine, autofarms, combat following) pass their own capabilities and rotation settings, which
 * is the mistake the previous engine made and could not undo.
 */
object ModuleNav : ClientModule("Nav", ModuleCategories.MOVEMENT) {

    private val sprint by boolean("Sprint", true)
    private val allowParkour by boolean("Parkour", true)
    private val maxParkourGap by int("MaxParkourGap", 3, 1..4, "blocks")

    private val allowBreak by boolean("AllowBreak", false)
    private val allowPlace by boolean("AllowPlace", false)

    private val allowFallDamage by boolean("AllowFallDamage", false)
    private val maxFall by int("MaxFall", 3, 1..20, "blocks")

    private val allowSwim by boolean("Swim", true)

    /**
     * Plan around whatever the player is already riding.
     *
     * Only affects a mount they are on: walking over to find one is the router's job and does not
     * exist yet.
     */
    private val useMounts by boolean("UseMounts", true)

    /**
     * Steer a ridden animal without moving the camera.
     *
     * Vanilla takes a mount's direction from the rider's real head yaw, so the alternative is
     * dragging the player's view around for the whole journey. Off falls back to exactly that.
     */
    private val silentMountSteering by boolean("SilentMountSteering", true).onChanged {
        NavMountSteering.enabled = it && enabled
    }

    /** How much detour is worth taking to avoid one hazardous block, in ticks. */
    private val hazardAversion by int("HazardAversion", 60, 0..400, "ticks")

    /**
     * Weighted-A* multiplier. Higher dives at the goal with far fewer expansions, at the cost of a
     * route up to this factor longer. Anything above 1 is a deliberate trade.
     */
    private val greediness by float("Greediness", 1.3f, 1.0f..3.0f)

    private val renderPath by boolean("RenderPath", true)

    val rotations = tree(RotationsValueGroup(this))

    /**
     * Snapshots the current settings and inventory into capabilities the planner can use off-thread.
     *
     * Must be called on the main thread — it counts real items and measures the real tool.
     */
    fun buildCaps(): NavCaps {
        // Riding changes almost everything: speed, how much height a step clears, and whether
        // touching the world is even possible. Read once here rather than anywhere near the search.
        val mount = if (useMounts) NavMount.of(player.vehicle) else null
        val riding = mount != null

        return NavCaps(
            canSprint = sprint,
            allowParkour = allowParkour && !riding,
            maxParkourGap = maxParkourGap,
            allowBreak = allowBreak && !riding,
            allowPlace = allowPlace && !riding,
            placeableBlocks = if (allowPlace && !riding) NavHotbar.buildingBlockCount() else 0,
            breakTicksPerHardness = NavHotbar.breakTicksPerHardness(Blocks.STONE.defaultBlockState()),
            allowFallDamage = allowFallDamage,
            maxFallBlocks = maxFall,
            health = player.health.toDouble(),
            allowSwim = allowSwim,
            hazardAversion = hazardAversion.toDouble(),
            travelTicksPerBlock = mount?.ticksPerBlock,
            maxStepUp = mount?.maxStepUp ?: 1,
            bodyWidth = mount?.bodyWidth ?: NavCaps.PLAYER_WIDTH,
            bodyHeight = mount?.bodyHeight ?: NavCaps.PLAYER_HEIGHT,
        )
    }

    /** What the player is currently riding, if the module is set to make use of it. */
    fun currentMount(): NavMount? = if (useMounts) NavMount.of(player.vehicle) else null

    /** Weighted-A* multiplier for requests made through this module. */
    fun heuristicWeight(): Double = greediness.toDouble()

    /** Whether this module is currently holding the navigation cache open. */
    private var holdingWorld = false

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { event ->
        if (event.moduleName != name) return@handler

        NavMountSteering.enabled = event.enabled && silentMountSteering

        if (event.enabled) {
            // Keep the block cache warm for as long as the module is on. It fills asynchronously
            // after subscribing, and a route planned against a half-filled cache sees unloaded
            // space everywhere and concludes the player is walled in.
            if (!holdingWorld) {
                NavWorld.acquire()
                holdingWorld = true
            }
        } else {
            // Turning the module off has to abandon the route, or the player keeps walking with no
            // way to stop it.
            NavService.stop()
            if (holdingWorld) {
                NavWorld.release()
                holdingWorld = false
            }
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!renderPath) return@handler
        val path = NavService.currentPath ?: return@handler
        renderEnvironmentForWorld(event.matrixStack) {
            NavPathRenderer.render(this, path)
        }
    }
}
