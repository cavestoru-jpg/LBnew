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
package net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.impl.humancurve

/**
 * Bezier path expressed as a list of (yawOffset, pitchOffset) control points relative to a
 * separately-tracked start rotation. Offsets in degrees, evaluated via de Casteljau (O(K²)
 * in the number of controls — K is capped at 7 by [HumanAngleSmooth] config).
 *
 * Storing offsets instead of absolute rotations avoids yaw wrap-around artefacts that a naive
 * linear interpolation across the 180°/-180° seam would produce.
 */
data class BezierPath(
    val controls: List<Pair<Float, Float>>,
    val durationTicks: Int,
) {
    init {
        require(controls.size >= 2) { "Bezier path needs at least 2 control points" }
        require(durationTicks >= 1) { "Bezier path duration must be at least 1 tick" }
    }

    fun sample(t: Float): Pair<Float, Float> {
        val clamped = t.coerceIn(0f, 1f)
        val yaws = FloatArray(controls.size) { controls[it].first }
        val pitches = FloatArray(controls.size) { controls[it].second }
        var size = controls.size
        while (size > 1) {
            for (i in 0 until size - 1) {
                yaws[i] += (yaws[i + 1] - yaws[i]) * clamped
                pitches[i] += (pitches[i + 1] - pitches[i]) * clamped
            }
            size--
        }
        return yaws[0] to pitches[0]
    }
}
