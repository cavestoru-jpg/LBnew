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

package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.fma
import net.ccbluex.liquidbounce.utils.math.minus
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

@Suppress("MaxLineLength", "MagicNumber")
internal object TargetEntityMovementPrediction : ToggleableValueGroup(ElytraRotationProcessor, "Prediction", true) {
    private val mode by enumChoice("Mode", PredictMode.INTERCEPT)
    private val glidingOnly by boolean("GlidingOnly", true)
    private val multiplier by floatRange("Multiplier", 1.8f..2f, 0.5f..3f)

    internal fun predictPosition(
        target: LivingEntity,
        targetPosition: Vec3
    ) = when {
        !enabled || (glidingOnly && !target.isFallFlying) -> targetPosition
        else -> mode.predict(target, targetPosition, multiplier.random().toDouble())
    }
}

@Suppress("unused", "MagicNumber")
private enum class PredictMode(
    override val tag: String,
    val predict: (target: LivingEntity, targetPosition: Vec3, multiplier: Double) -> Vec3
) : Tagged {
    SIMPLE("Simple", { target, targetPosition, multiplier ->
        targetPosition.fma(multiplier, target.deltaMovement)
    }),
    WITH_GRAVITY("WithGravity", { target, targetPosition, multiplier ->
        SIMPLE.predict(
            target,
            targetPosition,
            multiplier
        ) - Vec3(
            0.0,
            0.5 * 0.05 * multiplier * multiplier,
            0.0
        )
    }),

    /**
     * Lead-intercept ("перехват по дуге"). Instead of aiming where the target *is* (pure pursuit,
     * which makes us tail-chase along a curve and bleed closure distance when the target moves
     * laterally), we aim at the meeting point computed from our speed and the target's velocity.
     * We then glide toward that point along an arc, cutting the corner.
     *
     * Solves for the smallest positive time `t` of |R + V*t| = s*t, i.e. the quadratic
     * `(V·V - s²)t² + 2(R·V)t + R·R = 0`, where R = target - player, V = target velocity,
     * s = our speed. The aim point is `targetPosition + V * t`.
     *
     * [multiplier] is analytical here (exact meet time), so it is ignored; it only affects
     * [SIMPLE]/[WITH_GRAVITY]. Falls back to [SIMPLE] when intercept is undefined (we are barely
     * moving, or cannot catch up at the current speed).
     */
    INTERCEPT("Intercept", { target, targetPosition, multiplier ->
        val rel = targetPosition - player.position()
        val targetVel = target.deltaMovement
        val ourSpeed = player.deltaMovement.length()

        val a = targetVel.lengthSqr() - ourSpeed * ourSpeed
        val b = 2.0 * rel.dot(targetVel)
        val c = rel.lengthSqr()

        val t = solveInterceptTime(a, b, c)

        if (ourSpeed < 0.05 || t == null) {
            SIMPLE.predict(target, targetPosition, multiplier)
        } else {
            targetPosition.fma(t.coerceAtMost(MAX_LEAD_TICKS), targetVel)
        }
    })
}

/**
 * Upper bound (in ticks) on how far ahead of the target we lead, so distant targets do not throw
 * the aim point absurdly far along their velocity.
 */
private const val MAX_LEAD_TICKS = 40.0

/**
 * Smallest strictly-positive root of `a*t² + b*t + c = 0`, or `null` if there is none.
 * Handles the degenerate near-linear case (`a ≈ 0`).
 */
@Suppress("MagicNumber")
private fun solveInterceptTime(a: Double, b: Double, c: Double): Double? {
    if (kotlin.math.abs(a) < 1e-6) {
        if (kotlin.math.abs(b) < 1e-6) {
            return null
        }
        val t = -c / b
        return if (t > 0.0) t else null
    }

    val discriminant = b * b - 4.0 * a * c
    if (discriminant < 0.0) {
        return null
    }

    val sqrtD = sqrt(discriminant)
    val t1 = (-b - sqrtD) / (2.0 * a)
    val t2 = (-b + sqrtD) / (2.0 * a)

    val positives = listOf(t1, t2).filter { it > 0.0 }
    return positives.minOrNull()
}
