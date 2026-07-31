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
        .build()

    private fun gotoSubcommand() = CommandBuilder
        .begin("goto")
        .alias("to")
        .parameter(coordinate("x"))
        .parameter(coordinate("y"))
        .parameter(coordinate("z"))
        .handler {
            val target = when {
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
                    chat(
                        when (status) {
                            NavStatus.UNREACHABLE -> "§b[Nav] §cNo route to the goal."
                            else -> "§b[Nav] §cNavigation failed."
                        },
                    )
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

    private fun coordinate(name: String) = ParameterBuilder
        .begin<Int>(name)
        .verifiedBy(ParameterBuilder.INTEGER_VALIDATOR)
        .optional()
        .build()
}
