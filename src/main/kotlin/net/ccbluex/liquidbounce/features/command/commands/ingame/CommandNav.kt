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

package net.ccbluex.liquidbounce.features.command.commands.ingame

import net.ccbluex.liquidbounce.features.command.Command
import net.ccbluex.liquidbounce.features.command.builder.CommandBuilder
import net.ccbluex.liquidbounce.features.command.builder.ParameterBuilder
import net.ccbluex.liquidbounce.features.module.modules.movement.nav.ModuleNav
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavBlockClass
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavWorld
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.navigation.pathing.NavService
import net.ccbluex.liquidbounce.utils.navigation.pathing.NavStatus
import net.ccbluex.liquidbounce.utils.navigation.pathing.goal.GoalBlock
import net.minecraft.core.BlockPos

/**
 * Drives the `pathing` engine from chat.
 *
 * ```
 * .nav goto            walk to the block under the crosshair
 * .nav goto <x> <y> <z>
 * .nav stop
 * .nav info            status and search statistics
 * ```
 */
object CommandNav : Command.Factory {

    override fun createCommand(): Command = CommandBuilder
        .begin("nav")
        .requiresIngame()
        .hub()
        .subcommand(gotoSubcommand())
        .subcommand(stopSubcommand())
        .subcommand(infoSubcommand())
        .subcommand(probeSubcommand())
        .build()

    /**
     * Reports what the planner sees at a position, and whether a body fits there.
     *
     * An unreachable goal and a goal that is merely not standable produce the same outcome from a
     * search — it has to exhaust everything reachable either way — so this asks the question
     * directly rather than leaving it to be guessed from expansion counts.
     */
    private fun probeSubcommand() = CommandBuilder
        .begin("probe")
        .parameter(coordinate("x"))
        .parameter(coordinate("y"))
        .parameter(coordinate("z"))
        .handler {
            val pos = when {
                args.size >= 3 -> BlockPos(args[0] as Int, args[1] as Int, args[2] as Int)
                else -> NavService.crosshairBlock() ?: run {
                    chat(markAsError("Usage: .nav probe [x y z], or look at a block"), command)
                    return@handler
                }
            }

            chat("§b[Nav] §7probe §f${pos.x} ${pos.y} ${pos.z}")
            chat("§b[Nav] §7  chunk §f${if (NavWorld.isLoaded(pos.x, pos.z)) "§aloaded" else "§cnot loaded"}")
            for (offset in 1 downTo -1) {
                val at = pos.above(offset)
                val label = when (offset) {
                    1 -> "head"
                    0 -> "feet"
                    else -> "below"
                }
                val packed = NavWorld.packedAt(at.x, at.y, at.z)
                chat(
                    "§b[Nav] §7  $label §f${NavBlockClass.nameOf(NavBlockClass.navClassOf(packed))}" +
                        "§7 (dig ${NavBlockClass.digBucketOf(packed)})",
                )
            }

            val verdict = NavService.describeOccupancy(pos)
            chat(
                if (verdict == "standable") "§b[Nav] §7  verdict §astandable"
                else "§b[Nav] §7  verdict §c$verdict",
            )
        }
        .build()

    private fun gotoSubcommand() = CommandBuilder
        .begin("goto")
        .alias("to")
        .parameter(coordinate("x"))
        .parameter(coordinate("y"))
        .parameter(coordinate("z"))
        .handler {
            val aimed = when {
                args.size >= 3 -> BlockPos(args[0] as Int, args[1] as Int, args[2] as Int)
                args.isEmpty() -> NavService.crosshairBlock() ?: run {
                    chat(markAsError("No block under the crosshair"), command)
                    return@handler
                }
                else -> {
                    chat(markAsError("Usage: .nav goto [x y z]"), command)
                    return@handler
                }
            }
            val target = standingSpotFor(aimed)

            // The module owns the settings a route is planned under, so it has to be on.
            if (!ModuleNav.enabled) ModuleNav.enabled = true

            NavService.request(
                owner = ModuleNav,
                goal = GoalBlock(target),
                caps = ModuleNav.buildCaps(),
                rotations = ModuleNav.rotations,
                priority = Priority.NORMAL,
                heuristicWeight = ModuleNav.heuristicWeight(),
                onArrive = { chat("§b[Nav] §aArrived.") },
                onFailed = { status ->
                    if (status == NavStatus.UNREACHABLE) {
                        // Say which of the two it was, rather than making it look like one thing.
                        val verdict = NavService.describeOccupancy(target)
                        if (verdict == "standable") {
                            chat("§b[Nav] §cNo route to §f${target.x} ${target.y} ${target.z}§c — it is walled off.")
                        } else {
                            chat("§b[Nav] §cCannot stand at §f${target.x} ${target.y} ${target.z}§c: $verdict")
                        }
                    } else {
                        chat("§b[Nav] §cNavigation failed.")
                    }
                },
            )
            chat("§b[Nav] §7Heading to §f${target.x} ${target.y} ${target.z}§7.")
        }
        .build()

    private fun stopSubcommand() = CommandBuilder
        .begin("stop")
        .handler {
            NavService.stop()
            chat("§b[Nav] §7Stopped.")
        }
        .build()

    private fun infoSubcommand() = CommandBuilder
        .begin("info")
        .alias("debug")
        .handler {
            chat("§b[Nav] §7status §f${NavService.status}")
            NavService.currentGoal?.let { chat("§b[Nav] §7goal §f${it.describe()}") }

            // A cold or half-filled cache looks identical to "unreachable" from the outside, so it
            // is worth being able to tell them apart at a glance.
            val here = player.blockPosition()
            chat(
                "§b[Nav] §7cache §f${NavWorld.loadedChunkCount}§7 chunks, " +
                    "§f%.1f§7 MB, here: %s".format(
                        NavWorld.denseBytes() / (1024.0 * 1024.0),
                        if (NavWorld.isLoaded(here.x, here.z)) "§aloaded" else "§cmissing",
                    ),
            )

            val path = NavService.currentPath
            if (path == null) {
                chat("§b[Nav] §7no active route")
            } else {
                chat(
                    "§b[Nav] §7route §f${path.size}§7 nodes, cost §f%.0f§7 ticks, %s"
                        .format(path.totalCost, if (path.reachedGoal) "§areaches the goal" else "§epartial"),
                )
                chat("§b[Nav] §7moves §f${path.describeComposition()}")
            }

            NavService.lastSearch?.let { search ->
                chat(
                    "§b[Nav] §7search §f${search.expansions}§7 expanded, §f${search.discovered}§7 seen, " +
                        "peak open §f${search.peakOpen}§7, §f%.2f§7 ms (§f${search.outcome}§7)"
                        .format(search.elapsedNanos / 1_000_000.0),
                )
            }
        }
        .build()

    /**
     * Turns a block the player pointed at into the block they should stand in.
     *
     * Aiming at the ground gives the solid block itself, and nobody can stand *inside* it — asking
     * for that always comes back unreachable. It shows up most confusingly with grass and other
     * plants: they have no collision, so the crosshair ray passes straight through them and reports
     * the dirt underneath, which looks for all the world like the pathfinder refusing to walk on
     * grass.
     *
     * Climbs at most a couple of blocks, so pointing at the base of a wall does not silently
     * retarget somewhere far above.
     */
    private fun standingSpotFor(aimed: BlockPos): BlockPos {
        var candidate = aimed
        repeat(MAX_STAND_LIFT) {
            // Asks the planner rather than the world: the two can disagree, and a goal the planner
            // will not accept is one the search can only reject after exhausting everything.
            if (NavService.isOccupiable(candidate)) return candidate
            candidate = candidate.above()
        }
        return aimed
    }

    private fun coordinate(name: String) = ParameterBuilder
        .begin<Int>(name)
        .verifiedBy(ParameterBuilder.INTEGER_VALIDATOR)
        .optional()
        .build()

    /** How far up to look for headroom before giving up and using the position as given. */
    private const val MAX_STAND_LIFT = 3
}
