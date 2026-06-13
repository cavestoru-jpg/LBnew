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

import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawGradientCircle
import net.ccbluex.liquidbounce.render.drawLineStrip
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.math.toVec3f
import net.minecraft.util.ARGB
import net.minecraft.world.phys.Vec3
import kotlin.math.sin

private const val COMET_SPEED = 6.0
private const val WAVE_FREQ = 2.0
private const val WAVE_K = 1.5
private const val ALPHA_GLOW = 50
private const val ALPHA_CORE = 210

/**
 * Comet Trail renderer.
 * Called from [ModulePathFinder]'s WorldRenderEvent handler.
 */
object CometTrailRenderer {

    fun render(env: WorldRenderEnvironment, path: Path, partialTicks: Float) {
        if (path.isEmpty) return
        val positions = path.nodePositions()
        if (positions.size < 2) return

        val time = System.nanoTime() / 1_000_000_000.0 + partialTicks / 20.0
        val arcLengths = buildArcLengths(positions)
        val totalLength = arcLengths.last()
        if (totalLength < 0.01) return

        val cometArcPos = (time * COMET_SPEED) % totalLength

        env.drawAnimatedStrip(path, positions, arcLengths, totalLength, cometArcPos, time, ALPHA_GLOW)
        env.drawAnimatedStrip(path, positions, arcLengths, totalLength, cometArcPos, time, ALPHA_CORE)

        val headPos = interpolateArcPos(positions, arcLengths, cometArcPos)
        env.withPositionRelativeToCamera(headPos.add(0.0, 0.15, 0.0)) {
            drawGradientCircle(
                outerRadius = 0.35f,
                innerRadius = 0.0f,
                innerColor = Color4b(255, 255, 255, 240),
                outerColor = Color4b(200, 230, 255, 0),
                noDepthTest = true,
            )
        }
    }

    private fun WorldRenderEnvironment.drawAnimatedStrip(
        path: Path,
        positions: List<Vec3>,
        arcLengths: List<Double>,
        totalLength: Double,
        cometArcPos: Double,
        time: Double,
        baseAlpha: Int,
    ) {
        for (i in 0 until positions.size - 1) {
            val arcA = arcLengths[i]
            val arcB = arcLengths[i + 1]
            val posA = positions[i]
            val posB = positions[i + 1]

            val brightnessA = computeBrightness(arcA - cometArcPos, totalLength, time, arcA)
            val brightnessB = computeBrightness(arcB - cometArcPos, totalLength, time, arcB)
            val colorA = movementColorAt(path, i, brightnessA, baseAlpha)
            val colorB = movementColorAt(path, i + 1, brightnessB, baseAlpha)
            val blended = blendColors(colorA.argb, colorB.argb)

            drawLineStrip(
                blended,
                relativeToCamera(posA.add(0.0, 0.1, 0.0)).toVec3f(),
                relativeToCamera(posB.add(0.0, 0.1, 0.0)).toVec3f(),
            )
        }
    }

    private fun computeBrightness(relDist: Double, totalLength: Double, time: Double, arc: Double): Float {
        val tailFade = when {
            relDist > 0 -> 0.1f
            else -> (1.0 + relDist / totalLength.coerceAtLeast(1.0)).toFloat().coerceIn(0.1f, 1.0f)
        }
        val wave = (0.5 + 0.5 * sin(WAVE_FREQ * time - WAVE_K * arc)).toFloat()
        return (tailFade * (0.7f + 0.3f * wave)).coerceIn(0.05f, 1.0f)
    }

    private fun movementColorAt(path: Path, nodeIndex: Int, brightness: Float, baseAlpha: Int): Color4b {
        val moveIndex = (nodeIndex - 1).coerceAtLeast(0).coerceAtMost(path.movements.size - 1)
        val baseColor = if (path.movements.isEmpty()) Color4b(240, 240, 240, baseAlpha)
        else path.movements[moveIndex].color

        val r = (ARGB.red(baseColor.argb) * brightness).toInt().coerceIn(0, 255)
        val g = (ARGB.green(baseColor.argb) * brightness).toInt().coerceIn(0, 255)
        val b = (ARGB.blue(baseColor.argb) * brightness).toInt().coerceIn(0, 255)
        val a = (baseAlpha * brightness).toInt().coerceIn(0, 255)
        return Color4b(r, g, b, a)
    }

    private fun buildArcLengths(positions: List<Vec3>): List<Double> {
        val lengths = ArrayList<Double>(positions.size)
        lengths.add(0.0)
        for (i in 1 until positions.size) {
            lengths.add(lengths[i - 1] + positions[i - 1].distanceTo(positions[i]))
        }
        return lengths
    }

    private fun interpolateArcPos(positions: List<Vec3>, arcLengths: List<Double>, arc: Double): Vec3 {
        for (i in 1 until arcLengths.size) {
            if (arcLengths[i] >= arc) {
                val segStart = arcLengths[i - 1]
                val segEnd = arcLengths[i]
                val t = if (segEnd > segStart) (arc - segStart) / (segEnd - segStart) else 0.0
                val a = positions[i - 1]
                val b = positions[i]
                return Vec3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
            }
        }
        return positions.last()
    }

    private fun blendColors(a: Int, b: Int): Int {
        return ARGB.color(
            (ARGB.alpha(a) + ARGB.alpha(b)) / 2,
            (ARGB.red(a) + ARGB.red(b)) / 2,
            (ARGB.green(a) + ARGB.green(b)) / 2,
            (ARGB.blue(a) + ARGB.blue(b)) / 2,
        )
    }
}
