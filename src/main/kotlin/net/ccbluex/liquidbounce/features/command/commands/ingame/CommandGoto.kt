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
import net.ccbluex.liquidbounce.features.module.modules.movement.pathfinder.ModulePathFinder
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.PathManager
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal.GoalBlock
import net.minecraft.core.BlockPos

/**
 * PathFinder goto command.
 *
 * Usage:
 *   .goto             — navigate to the block under crosshair
 *   .goto <x> <y> <z> — navigate to the given coordinates
 */
object CommandGoto : Command.Factory {

    override fun createCommand(): Command =
        CommandBuilder
            .begin("goto")
            .alias("path")
            .requiresIngame()
            .parameter(
                ParameterBuilder.begin<Int>("x")
                    .verifiedBy(ParameterBuilder.INTEGER_VALIDATOR)
                    .optional()
                    .build()
            )
            .parameter(
                ParameterBuilder.begin<Int>("y")
                    .verifiedBy(ParameterBuilder.INTEGER_VALIDATOR)
                    .optional()
                    .build()
            )
            .parameter(
                ParameterBuilder.begin<Int>("z")
                    .verifiedBy(ParameterBuilder.INTEGER_VALIDATOR)
                    .optional()
                    .build()
            )
            .handler {
                val goal = when {
                    args.size >= 3 -> {
                        val x = args[0] as Int
                        val y = args[1] as Int
                        val z = args[2] as Int
                        GoalBlock(BlockPos(x, y, z))
                    }
                    args.isEmpty() -> {
                        PathManager.crosshairBlockGoal() ?: run {
                            chat(markAsError("No block under crosshair"), command)
                            return@handler
                        }
                    }
                    else -> {
                        chat(markAsError("Usage: .goto [x y z]"), command)
                        return@handler
                    }
                }

                if (!ModulePathFinder.enabled) {
                    ModulePathFinder.enabled = true
                }

                PathManager.goto(
                    goal = goal,
                    config = ModulePathFinder.buildConfig(),
                )
            }
            .build()
}
