/*
 * Raycast helper for finding a visible aim point on a Respawn Anchor.
 */
package net.ccbluex.liquidbounce.utils.combat.autoanchor

import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.random.Random

object AnchorAimSearch {
    fun findClearAimPoint(anchorPos: BlockPos?, partialTick: Float): Vec3? {
        if (anchorPos == null || player == null || player!!.level() == null) {
            return anchorPos?.let { Vec3.atCenterOf(it) }
        }
        val eye = player!!.getEyePosition(partialTick)
        val center = Vec3.atCenterOf(anchorPos)
        val toEye = eye.subtract(center)
        val sorted = Direction.entries.sortedBy { dotEye(it, toEye) }
        for (face in sorted) {
            if (dotEye(face, toEye) <= 0.0) continue
            val candidate = searchFace(eye, anchorPos, center, face)
            if (candidate != null) return candidate
        }
        return center
    }

    fun canHitAnchor(eye: Vec3, aimPoint: Vec3, anchorPos: BlockPos): Boolean {
        val player = player ?: return false
        val dir = aimPoint.subtract(eye)
        if (dir.lengthSqr() < 1.0e-8) return true
        val end = eye.add(dir.normalize().scale(player.blockInteractionRange().toDouble()))
        val hit: BlockHitResult = player.level().clip(ClipContext(
            eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player
        ))
        return hit.type == HitResult.Type.BLOCK && hit.blockPos == anchorPos
    }

    private fun dotEye(dir: Direction, toEye: Vec3): Double =
        dir.stepX * toEye.x + dir.stepY * toEye.y + dir.stepZ * toEye.z

    @Suppress("CognitiveComplexMethod")
    private fun searchFace(eye: Vec3, anchorPos: BlockPos, anchorCenter: Vec3, faceDir: Direction): Vec3? {
        val fcx = anchorCenter.x + faceDir.stepX * 0.5
        val fcy = anchorCenter.y + faceDir.stepY * 0.5
        val fcz = anchorCenter.z + faceDir.stepZ * 0.5
        val axis = faceDir.axis
        val signA = if (axis == Direction.Axis.X) eye.y >= anchorCenter.y else eye.x >= anchorCenter.x
        val signB = if (axis == Direction.Axis.Z) eye.y >= anchorCenter.y else eye.z >= anchorCenter.z
        val offsets = listOf(0.45, 0.15, 0.0, -0.15, -0.45)
        for (offA in offsets) {
            for (offB in offsets) {
                val candidate = when (axis) {
                    Direction.Axis.X -> Vec3(fcx, fcy + offA * if (signA) 1 else -1, fcz + offB * if (signB) 1 else -1)
                    Direction.Axis.Y -> Vec3(fcx + offA * if (signA) 1 else -1, fcy, fcz + offB * if (signB) 1 else -1)
                    Direction.Axis.Z -> Vec3(fcx + offA * if (signA) 1 else -1, fcy + offB * if (signB) 1 else -1, fcz)
                }
                if (canHitAnchor(eye, candidate, anchorPos)) return candidate
            }
        }
        return null
    }
}
