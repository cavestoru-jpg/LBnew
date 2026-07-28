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

package net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.impl

import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.AngleSmooth
import net.ccbluex.liquidbounce.utils.aiming.utils.VisibilityPredicate
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.random
import net.ccbluex.liquidbounce.utils.math.firstHit
import net.ccbluex.liquidbounce.utils.math.fma
import net.ccbluex.liquidbounce.utils.math.minus
import net.ccbluex.liquidbounce.utils.math.pointAtProportion
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.sqrt

/**
 * Multipoint spring smoother (custom, not upstream).
 *
 * Fundamentally different from the factor/step-based smoothers (Linear, Sigmoid, Interpolation,
 * Acceleration) and the path-based ones (Human, Chaotic, Natural, Ai):
 *
 * - Smoothing is a damped spring (second-order system with angular velocity state) instead of a
 *   per-tick constant/factored step. Velocity continuity gives natural acceleration and a soft,
 *   overshoot-damped settle — no two ticks move at the same speed unless the spring says so.
 * - The aim anchor is a MULTIPOINT constellation on the target hitbox (center, inset corners,
 *   edge-shifted face centers) instead of the single deterministic best point. The anchor is held
 *   as box-relative proportions for a few ticks, so it tracks the moving target without re-rolling
 *   every tick (per-tick re-roll would make the spring never converge).
 * - Anchor scoring includes an edge bias: points away from the hitbox center get a bonus, so the
 *   crosshair is diverted from the torso center (where every client's aim converges) toward the
 *   edges of the box.
 * - Motion lead shifts the anchor by the target's velocity, keeping the aim on the box while the
 *   target strafes.
 *
 * Why it barely misses: every anchor candidate is validated with a real raycast
 * ([AABB.firstHit] + [VisibilityPredicate.Outline]) before it can be picked, and once the spring
 * settles within [snapThreshold] the rotation snaps exactly onto the validated hit point. The
 * rotation therefore always ends up looking at a spot that genuinely intersects the hitbox.
 *
 * Grim notes: the processor only produces rotations — they go through the RotationManager pipeline
 * (grid-dithered normalization in [RotationManager.update]); deltas are wrapDegrees-based and
 * continuous, no packets are sent from here.
 */
class MultipointAngleSmooth(parent: ModeValueGroup<*>) : AngleSmooth("Multipoint", parent) {

    private val stiffness by floatRange("Stiffness", 0.28f..0.42f, 0.05f..1f)
    private val damping by floatRange("Damping", 0.72f..0.82f, 0.3f..0.98f)
    private val maxTurnSpeed by float("MaxTurnSpeed", 60f, 5f..180f, "°/t")
    private val holdTicks by intRange("HoldTicks", 4..8, 1..20, "ticks")
    private val edgeBias by float("EdgeBias", 0.35f, 0f..1f)
    private val edgeMargin by float("EdgeMargin", 0.12f, 0.02f..0.45f)
    private val leadFactor by float("LeadFactor", 1f, 0f..3f, "ticks")
    private val snapThreshold by float("SnapThreshold", 1.5f, 0f..5f, "°")

    /** Maximum distance of a box-relative proportion point from the box center: sqrt(3)/2. */
    private val maxCenterDist = sqrt(3.0) / 2.0

    /** How many degrees of score bonus a fully off-center point gets at EdgeBias = 1. */
    private val edgeBonusScale = 30f

    private var yawVelocity = 0f
    private var pitchVelocity = 0f

    private var heldProportions: Vec3? = null
    private var holdTicksLeft = 0

    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation
    ): Rotation {
        val entity = rotationTarget.entity

        // Reset path (or a non-combat consumer without an entity): plain spring, stiffer so the
        // silent rotation returns to the real rotation quickly and cleanly. RotationManager takes
        // the final exact step itself once within its resetThreshold.
        if (entity == null) {
            heldProportions = null
            holdTicksLeft = 0
            return springStep(currentRotation, targetRotation, stiffnessBoost = 1.5f)
        }

        val eyes = player.eyePosition
        val box = entity.boundingBox

        val spot = resolveSpot(eyes, box, entity, currentRotation)
            // No valid multipoint on the box right now — fall back to the point the
            // PointTracker resolved, so aim never stalls.
            ?: return springStep(currentRotation, targetRotation)

        val target = Rotation.lookingAt(point = spot, from = eyes)

        // Snap-on-arrival: once the spring is close enough, land exactly on the validated hit
        // point. This is what keeps the miss rate near zero — the settled rotation points at a
        // spot that provably intersects the hitbox.
        if (currentRotation.angleTo(target) <= snapThreshold) {
            yawVelocity = 0f
            pitchVelocity = 0f
            return target
        }

        return springStep(currentRotation, target)
    }

    /**
     * Picks (or re-validates the held) aim anchor on the hitbox. Returns the exact point on the
     * box surface the raycast hit, or null when nothing on the box is currently hittable.
     */
    private fun resolveSpot(eyes: Vec3, box: AABB, entity: Entity, currentRotation: Rotation): Vec3? {
        val lead = entity.deltaMovement.scale(leadFactor.toDouble())

        val held = heldProportions
        if (held != null && holdTicksLeft > 0) {
            holdTicksLeft--
            val spot = box.pointAtProportion(held.x, held.y, held.z).add(lead)
            val hit = rayHit(box, eyes, spot)
            if (hit != null) {
                return hit
            }
            // Held point no longer hittable — re-pick immediately.
        }

        val candidates = candidateProportions().mapNotNull { prop ->
            val spot = box.pointAtProportion(prop.x, prop.y, prop.z).add(lead)
            val hit = rayHit(box, eyes, spot) ?: return@mapNotNull null
            if (!VisibilityPredicate.Outline.isVisible(eyes, hit)) {
                return@mapNotNull null
            }

            val angleCost = Rotation.lookingAt(point = hit, from = eyes).angleTo(currentRotation)
            val centerDist = prop.distanceTo(Vec3(0.5, 0.5, 0.5)) / maxCenterDist
            val score = angleCost - edgeBias * edgeBonusScale * centerDist.toFloat()
            Triple(prop, hit, score)
        }

        if (candidates.isEmpty()) {
            heldProportions = null
            holdTicksLeft = 0
            return null
        }

        val sorted = candidates.sortedBy { it.third }
        val window = sorted.subList(0, 3.coerceAtMost(sorted.size))
        val chosen = window[ThreadLocalRandom.current().nextInt(window.size)]

        heldProportions = chosen.first
        holdTicksLeft = holdTicks.random()
        return chosen.second
    }

    /**
     * Raycast from [eyes] through [spot] (elongated against fp-precision) onto the box surface.
     * Returns the hit point when the ray actually intersects the box.
     */
    private fun rayHit(box: AABB, eyes: Vec3, spot: Vec3): Vec3? =
        box.firstHit(eyes, eyes.fma(2.0, spot - eyes))

    /**
     * The multipoint constellation: box center, 8 corners inset by [edgeMargin] and the 6 face
     * centers shifted to the same inset — all box-relative proportions, so the anchor tracks the
     * moving target while held.
     */
    private fun candidateProportions(): List<Vec3> {
        val m = edgeMargin.toDouble()
        val h = 1.0 - m
        val c = 0.5

        return listOf(
            Vec3(c, c, c),
            Vec3(m, m, m), Vec3(m, m, h), Vec3(m, h, m), Vec3(m, h, h),
            Vec3(h, m, m), Vec3(h, m, h), Vec3(h, h, m), Vec3(h, h, h),
            Vec3(m, c, c), Vec3(h, c, c),
            Vec3(c, m, c), Vec3(c, h, c),
            Vec3(c, c, m), Vec3(c, c, h),
        )
    }

    /**
     * One tick of the damped spring: velocity integrates the remaining delta and decays by
     * [damping]; the step is capped by [maxTurnSpeed]. The spring stiffens with distance so far
     * targets are reached fast while close targets settle softly.
     */
    private fun springStep(current: Rotation, target: Rotation, stiffnessBoost: Float = 1f): Rotation {
        val delta = current.rotationDeltaTo(target)
        val distanceFactor = 0.7f + 0.6f * (delta.length() / 90f).coerceIn(0f, 1f)
        val stiffness = stiffness.random() * stiffnessBoost * distanceFactor
        val damping = damping.random()

        yawVelocity = ((yawVelocity + delta.deltaYaw * stiffness) * damping)
            .coerceIn(-maxTurnSpeed, maxTurnSpeed)
        pitchVelocity = ((pitchVelocity + delta.deltaPitch * stiffness) * damping)
            .coerceIn(-maxTurnSpeed, maxTurnSpeed)

        return Rotation(current.yaw + yawVelocity, current.pitch + pitchVelocity)
    }

    /**
     * Stateless worst-case estimate (slowest spring settings) used by KillAura's ON_TICK gate.
     */
    override fun calculateTicks(currentRotation: Rotation, targetRotation: Rotation): Int {
        var current = currentRotation
        var yawVel = 0f
        var pitchVel = 0f
        val stiffness = stiffness.start
        val damping = damping.start

        var ticks = 0
        while (!current.approximatelyEquals(targetRotation) && ticks < 80) {
            val delta = current.rotationDeltaTo(targetRotation)
            yawVel = (yawVel + delta.deltaYaw * stiffness) * damping
            pitchVel = (pitchVel + delta.deltaPitch * stiffness) * damping
            current = Rotation(current.yaw + yawVel, current.pitch + pitchVel)
            ticks++
        }

        return ticks
    }

}
