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
package net.ccbluex.liquidbounce.utils.aiming.data

import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil.angleDifference
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.math.toDegrees
import net.ccbluex.liquidbounce.utils.math.toRadians
import net.ccbluex.liquidbounce.utils.entity.rotation
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.lang.Math.fma
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

@JvmRecord
data class Rotation @JvmOverloads constructor(
    val yaw: Float,
    val pitch: Float,
    val isNormalized: Boolean = false,
) {

    companion object {
        @JvmField
        val ZERO = Rotation(0f, 0f)

        /**
         * Adds triangular sub-quantum noise (±5–40% of [gcd]) to a non-zero grid-quantized delta.
         * Zero deltas are kept exact so a still player stays still on the wire (no spurious
         * rotation packets, no AimDuplicateLook-style duplicates).
         */
        private fun dither(quantizedDelta: Double, gcd: Double): Double {
            if (quantizedDelta == 0.0) {
                return 0.0
            }

            val random = ThreadLocalRandom.current()
            val amplitude = gcd * (0.05 + 0.35 * random.nextDouble())
            val noise = (random.nextDouble() - random.nextDouble()) * amplitude
            return quantizedDelta + noise
        }

        @JvmStatic
        fun lookingAt(point: Vec3, from: Vec3): Rotation {
            return fromRotationVec(point.subtract(from))
        }

        @JvmStatic
        fun fromRotationVec(lookVec: Vec3): Rotation =
            fromRotationVec(lookVec.x, lookVec.y, lookVec.z)

        @JvmStatic
        fun fromRotationVec(diffX: Double, diffY: Double, diffZ: Double): Rotation {
            return Rotation(
                Mth.wrapDegrees(atan2(diffZ, diffX).toDegrees().toFloat() - 90f),
                Mth.wrapDegrees(-atan2(diffY, hypot(diffX, diffZ)).toDegrees().toFloat())
            )
        }
    }

    val directionVector: Vec3
        get() = Vec3.directionFromRotation(pitch, yaw)

    val xRot: Float get() = pitch
    val yRot: Float get() = yaw

    @JvmOverloads
    fun toQuaternion(dest: Quaternionf = Quaternionf()): Quaternionf =
        dest.rotationYXZ(Mth.PI - yRot.toRadians(), -xRot.toRadians(), 0f)

    /**
     * Quantizes the rotation delta onto the mouse-sensitivity grid and then dithers it with
     * sub-quantum noise.
     *
     * Historically this snapped the delta to EXACT multiples of the sensitivity GCD, which makes
     * every rotation delta on the wire a perfect integer multiple of one constant — anticheats
     * (e.g. Grim's AimProcessor) derive the sensitivity from the GCD of consecutive deltas and
     * flag the unnaturally exact grid. The dither keeps deltas near the grid (human-looking)
     * without the exact-multiple signature. Settled rotations (zero delta) stay exactly zero.
     *
     * Also clamps pitch at ±90°.
     *
     * @return [Rotation] with dithered yaw and pitch
     */
    fun normalize(): Rotation {
        if (isNormalized) return this

        val gcd = RotationUtil.gcd

        // We use the [currentRotation] to calculate the normalized rotation, if it's null, we use
        // the player's rotation
        val currentRotation = RotationManager.currentRotation ?: player.rotation

        // get rotation differences
        val diff = currentRotation.rotationDeltaTo(this)

        // round onto the sensitivity grid
        val g1 = (diff.deltaYaw / gcd).roundToInt() * gcd
        val g2 = (diff.deltaPitch / gcd).roundToInt() * gcd

        // fix rotation, dithering the quantized delta off the exact grid
        val yaw = currentRotation.yaw + dither(g1, gcd).toFloat()
        val pitch = currentRotation.pitch + dither(g2, gcd).toFloat()

        return Rotation(yaw, pitch.coerceIn(-90f, 90f), isNormalized = true)
    }

    /**
     * Calculates the angle between this and the other rotation.
     *
     * @return angle in degrees
     */
    fun angleTo(other: Rotation): Float {
        return rotationDeltaTo(other).length().coerceAtMost(180.0F)
    }

    /**
     * Calculates what angles would need to be added to arrive at [other].
     *
     * Wrapped 360°
     */
    fun rotationDeltaTo(other: Rotation): RotationDelta {
        return RotationDelta(
            angleDifference(other.yaw, this.yaw),
            angleDifference(other.pitch, this.pitch)
        )
    }

    /**
     * Calculates a new rotation that is closer to the [other] rotation by a limiting factor of
     * [horizontalFactor] and [verticalFactor], which should be between 0 and 180 degrees.
     */
    fun towardsLinear(other: Rotation, horizontalFactor: Float, verticalFactor: Float): Rotation {
        val diff = rotationDeltaTo(other)
        val rotationDifference = diff.length()
        val straightLineYaw = abs(diff.deltaYaw / rotationDifference) * horizontalFactor
        val straightLinePitch = abs(diff.deltaPitch / rotationDifference) * verticalFactor

        return Rotation(
            this.yaw + diff.deltaYaw.coerceIn(-straightLineYaw, straightLineYaw),
            this.pitch + diff.deltaPitch.coerceIn(-straightLinePitch, straightLinePitch)
        )
    }

    /**
     * Interpolates this rotation towards [other] using the given [factor].
     */
    fun interpolateTo(other: Rotation, factor: Float): Rotation = Rotation(
        fma(factor, other.yaw - yaw, yaw),
        fma(factor, other.pitch - pitch, pitch),
    )

    @JvmOverloads
    fun approximatelyEquals(other: Rotation, tolerance: Float = 2f): Boolean {
        return angleTo(other) <= tolerance
    }

    fun add(x: Float, y: Float): Rotation {
        return Rotation(yaw = this.yRot + y, pitch = this.xRot + x)
    }

}
