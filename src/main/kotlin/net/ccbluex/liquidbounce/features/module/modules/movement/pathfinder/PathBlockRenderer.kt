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

import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.addBoxFaces
import net.ccbluex.liquidbounce.render.addBoxOutlines
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementKind
import net.minecraft.util.ARGB
import net.minecraft.world.phys.AABB
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sin

/**
 * Renders the active path as translucent filled blocks, one per node, tinted by the type of the
 * movement leading into that node (walk, dig, pillar, …). A subtle global pulse keeps it alive
 * without the busy animation of the old comet trail.
 *
 * All boxes are batched into two draw calls (faces + outlines). Very long best-effort segments
 * are strided down to [MAX_BOXES] so rendering stays cheap.
 */
object PathBlockRenderer {

    /** Inset from the block edges so faces don't z-fight with real geometry. */
    private const val INSET = 0.04
    private const val FACE_ALPHA = 70
    private const val OUTLINE_ALPHA = 165
    private const val MAX_BOXES = 512

    fun render(env: WorldRenderEnvironment, path: Path, partialTicks: Float) {
        if (path.isEmpty) return
        val nodes = path.nodes
        if (nodes.isEmpty()) return

        val time = System.nanoTime() / 1_000_000_000.0 + partialTicks / 20.0
        val pulse = (0.82 + 0.18 * sin(time * 2.2)).toFloat()

        val count = nodes.size
        val stride = max(1, ceil(count.toDouble() / MAX_BOXES).toInt())

        env.withPositionRelativeToCamera {
            // Filled faces.
            drawCustomMesh(ClientRenderPipelines.Quads) { pose ->
                val matrix = pose.pose()
                var i = 0
                while (i < count) {
                    addBoxFaces(matrix, boxFor(nodes[i]), colorForNode(path, i, FACE_ALPHA, pulse))
                    i += stride
                }
            }
            // Outlines on top for definition.
            drawCustomMesh(ClientRenderPipelines.Lines) { pose ->
                val matrix = pose.pose()
                var i = 0
                while (i < count) {
                    addBoxOutlines(matrix, boxFor(nodes[i]), colorForNode(path, i, OUTLINE_ALPHA, pulse))
                    i += stride
                }
            }
        }
    }

    private fun boxFor(n: PathNode): AABB = AABB(
        n.x + INSET, n.y + INSET, n.z + INSET,
        n.x + 1.0 - INSET, n.y + 1.0 - INSET, n.z + 1.0 - INSET,
    )

    private fun colorForNode(path: Path, nodeIndex: Int, alpha: Int, pulse: Float): Color4b {
        val base = if (path.movements.isEmpty()) {
            MovementKind.WALK.color
        } else {
            // Movement i connects node i -> node i+1; colour a node by the move that leads into it.
            path.movements[(nodeIndex - 1).coerceIn(0, path.movements.size - 1)].color
        }
        val a = (alpha * pulse).toInt().coerceIn(0, 255)
        return Color4b(ARGB.red(base.argb), ARGB.green(base.argb), ARGB.blue(base.argb), a)
    }
}
