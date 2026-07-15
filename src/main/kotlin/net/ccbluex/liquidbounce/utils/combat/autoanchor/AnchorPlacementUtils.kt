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
package net.ccbluex.liquidbounce.utils.combat.autoanchor

import net.ccbluex.liquidbounce.common.ShapeFlag
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.entity.getExposureToExplosion
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/** Echo `BlockUtils.PlacementHit`: the position a block ends up at + the face click that places it. */
data class AnchorPlacementHit(val placementPos: BlockPos, val hitResult: BlockHitResult)

/**
 * Port of echo's `BlockUtils` placement helpers (face-point sampling with optional
 * legit raycast requirement) plus the exposure/ray helpers used by AutoAnchor2.
 */
object AnchorPlacementUtils {

    private const val PLACE_RAY_EPSILON = 1.0E-4
    private const val PLACE_FACE_CORNER_OFFSET = 0.49

    private val placeFaceSampleOffsets = arrayOf(
        doubleArrayOf(0.0, 0.0),
        doubleArrayOf(PLACE_FACE_CORNER_OFFSET, PLACE_FACE_CORNER_OFFSET),
        doubleArrayOf(PLACE_FACE_CORNER_OFFSET, -PLACE_FACE_CORNER_OFFSET),
        doubleArrayOf(-PLACE_FACE_CORNER_OFFSET, PLACE_FACE_CORNER_OFFSET),
        doubleArrayOf(-PLACE_FACE_CORNER_OFFSET, -PLACE_FACE_CORNER_OFFSET)
    )

    fun partialTick(): Float = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)

    /**
     * Finds a clickable face point for placing a block at [pos]: for every sturdy
     * neighbor face, sample the face center then the four near-corner points; with
     * [requireRaycast] the eye ray must land exactly on that face (legit placement).
     * Nearest (by eye distance) surviving face wins.
     */
    fun findPlacementHit(pos: BlockPos, requireRaycast: Boolean): AnchorPlacementHit? {
        val eyePos = player.getEyePosition(partialTick())
        var bestHit: AnchorPlacementHit? = null
        var bestDistanceSq = Double.MAX_VALUE

        for (direction in Direction.entries) {
            val adjacent = pos.relative(direction)
            val face = direction.opposite

            if (!world.getBlockState(adjacent).isFaceSturdy(world, adjacent, face)) continue

            val hit = findPlacementHitOnFace(eyePos, pos, adjacent, direction, face, requireRaycast) ?: continue

            val distanceSq = eyePos.distanceToSqr(hit.hitResult.location)
            if (distanceSq < bestDistanceSq) {
                bestDistanceSq = distanceSq
                bestHit = hit
            }
        }
        return bestHit
    }

    private fun findPlacementHitOnFace(
        eyePos: Vec3,
        placementPos: BlockPos,
        adjacent: BlockPos,
        direction: Direction,
        face: Direction,
        requireRaycast: Boolean
    ): AnchorPlacementHit? {
        for (offset in placeFaceSampleOffsets) {
            val facePoint = faceSamplePoint(adjacent, face, offset[0], offset[1])
            val hitResult = BlockHitResult(facePoint, face, adjacent, false)

            if (requireRaycast && !canRaycastPlacementFace(eyePos, hitResult, direction)) continue
            return AnchorPlacementHit(placementPos, hitResult)
        }
        return null
    }

    private fun canRaycastPlacementFace(eyePos: Vec3, placementHit: BlockHitResult, direction: Direction): Boolean {
        val facePoint = placementHit.location
        val rayEnd = facePoint.add(
            direction.stepX * PLACE_RAY_EPSILON,
            direction.stepY * PLACE_RAY_EPSILON,
            direction.stepZ * PLACE_RAY_EPSILON
        )

        val hitResult = world.clip(
            ClipContext(eyePos, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)
        )

        if (hitResult.type != HitResult.Type.BLOCK) return false
        if (hitResult.blockPos != placementHit.blockPos) return false
        return hitResult.direction == placementHit.direction
    }

    private fun faceSamplePoint(adjacent: BlockPos, face: Direction, offsetA: Double, offsetB: Double): Vec3 {
        val faceCenter = Vec3.atCenterOf(adjacent).add(
            face.stepX * 0.5,
            face.stepY * 0.5,
            face.stepZ * 0.5
        )
        return when (face.axis) {
            Direction.Axis.X -> faceCenter.add(0.0, offsetA, offsetB)
            Direction.Axis.Y -> faceCenter.add(offsetA, 0.0, offsetB)
            Direction.Axis.Z -> faceCenter.add(offsetA, offsetB, 0.0)
        }
    }

    /** Air or replaceable (echo BlockUtils.isValidPlacement). */
    fun isValidPlacement(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        return state.isAir || state.canBeReplaced()
    }

    /** Any neighbor with a sturdy face toward [pos] (echo BlockUtils.hasSupportingFace). */
    fun hasSupportingFace(pos: BlockPos): Boolean {
        for (direction in Direction.entries) {
            val adjacent = pos.relative(direction)
            if (world.getBlockState(adjacent).isFaceSturdy(world, adjacent, direction.opposite)) {
                return true
            }
        }
        return false
    }

    /** True if the player's hitbox occupies the block AABB at [pos]. */
    fun collidesWithPlayer(pos: BlockPos): Boolean =
        player.boundingBox.intersects(AABB(pos))

    /** Entities (not block entities!) with `blocksBuilding` overlapping [box]. */
    fun hasBlockingEntity(box: AABB): Boolean =
        world.getEntities(player, box) {
            !it.isRemoved && it.blocksBuilding && it.boundingBox.intersects(box)
        }.isNotEmpty()

    /**
     * Echo ExplosionUtils.getSeenPercent: vanilla exposure grid from the explosion
     * center to the (interpolated) target box. LB's [getExposureToExplosion] is the
     * vanilla `ServerExplosion.getSeenPercent` sampling with a box override.
     */
    fun exposureToTarget(explosionCenter: Vec3, targetBox: AABB, target: LivingEntity): Float {
        return try {
            ShapeFlag.noShapeChange = true
            target.getExposureToExplosion(explosionCenter, null, null, null, targetBox)
        } finally {
            ShapeFlag.noShapeChange = false
        }
    }

    /** Casts an OUTLINE ray from the eye along [rotation] out to block-interaction range. */
    fun raycastFromRotation(rotation: Rotation): BlockHitResult {
        val eye = player.getEyePosition(partialTick())
        val end = eye.add(rotation.directionVector.scale(player.blockInteractionRange()))
        return world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
    }

    /** True if a ray from the eye at [rotation] passes through (a slightly inflated) [clickedPos]. */
    fun rayIntersectsBlock(rotation: Rotation, clickedPos: BlockPos): Boolean {
        val eye = player.getEyePosition(partialTick())
        val end = eye.add(rotation.directionVector.scale(player.blockInteractionRange()))
        return AABB(clickedPos).inflate(PLACE_RAY_EPSILON).clip(eye, end).isPresent
    }
}
