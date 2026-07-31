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

import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.addBoxFaces
import net.ccbluex.liquidbounce.render.addBoxOutlines
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.navigation.pathing.exec.NavPath
import net.ccbluex.liquidbounce.utils.navigation.pathing.move.NavMove
import net.minecraft.util.ARGB
import net.minecraft.world.phys.AABB
import kotlin.math.ceil
import kotlin.math.max

/**
 * Draws the active route as translucent blocks, tinted by the move that leads into each one.
 *
 * Colour carries real information here: a glance shows where the route intends to jump, drop, dig or
 * bridge, which is the fastest way to tell a good plan from a bad one while tuning costs. Everything
 * batches into two draw calls, and very long best-effort segments are strided down so a
 * thousand-block route stays cheap to render.
 */
object NavPathRenderer {

    fun render(env: WorldRenderEnvironment, path: NavPath) {
        if (path.isEmpty) return

        val count = path.size
        val stride = max(1, ceil(count.toDouble() / MAX_BOXES).toInt())

        env.withPositionRelativeToCamera {
            drawCustomMesh(ClientRenderPipelines.Quads) { pose ->
                val matrix = pose.pose()
                var index = 0
                while (index < count) {
                    addBoxFaces(matrix, boxAt(path, index), colorAt(path, index, FACE_ALPHA))
                    index += stride
                }
            }
            drawCustomMesh(ClientRenderPipelines.Lines) { pose ->
                val matrix = pose.pose()
                var index = 0
                while (index < count) {
                    addBoxOutlines(matrix, boxAt(path, index), colorAt(path, index, OUTLINE_ALPHA))
                    index += stride
                }
            }
        }
    }

    private fun boxAt(path: NavPath, index: Int): AABB {
        val x = path.xAt(index).toDouble()
        val y = path.yAt(index).toDouble()
        val z = path.zAt(index).toDouble()
        return AABB(x + INSET, y + INSET, z + INSET, x + 1.0 - INSET, y + 1.0 - INSET, z + 1.0 - INSET)
    }

    private fun colorAt(path: NavPath, index: Int, alpha: Int): Color4b {
        // Move i connects position i to i + 1, so a position is coloured by the move that arrives
        // at it. The first position has no incoming move and borrows the first one's colour.
        val moveIndex = (index - 1).coerceIn(0, max(0, path.moveCount - 1))
        val base = if (path.moveCount == 0) {
            NavMove.colorOf(NavMove.WALK)
        } else {
            NavMove.colorOf(path.kindAt(moveIndex))
        }
        return Color4b(ARGB.red(base.argb), ARGB.green(base.argb), ARGB.blue(base.argb), alpha)
    }

    /** Inset from the block edges so faces do not z-fight with real geometry. */
    private const val INSET = 0.04
    private const val FACE_ALPHA = 70
    private const val OUTLINE_ALPHA = 165
    private const val MAX_BOXES = 512
}
