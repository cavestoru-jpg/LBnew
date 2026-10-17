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
package net.ccbluex.liquidbounce.compat.world

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.PlayerFluidCollisionCheckEvent
import net.ccbluex.liquidbounce.features.module.modules.movement.ModuleNoPush
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.Level
import net.minecraft.world.level.material.Fluid
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * The fluid state of a SIMULATED entity on 1.21.11 - same API as the 26.1.2 version (src/compat/26.1.2), following
 * what the 1.21.11 Entity computes (the physics a 1.21.11 client runs and Grim models for it, GrimPlayer.java:1112,
 * 1117), but measured at the simulation's position and box and pushing the simulation's velocity, never the entity's:
 *
 * - heights and currents: `Entity.updateFluidHeightAndDoFluidPushing(tag, scale)` (Entity.java:3559-3624), split
 *   into measuring ([update], [updateAfterMove]) and pushing ([applyCurrent]);
 * - eyes: `Entity.updateFluidOnEyes()` (:1539-1555), one block at the eye position;
 * - "in fluid": water is `wasTouchingWater` = any fluid top at or above the box bottom (:1527-1535), lava is
 *   `fluidHeight > 0` (`isInLava`, :1623).
 *
 * The client's hooks on the real player's pass (compat `MixinEntityFluidPushing`) are applied the same way for the
 * local player: NoPush Liquids replaces the flow, a cancelled `PlayerFluidCollisionCheckEvent` drops the push.
 */
class SimulatedFluids private constructor(private val trackers: LinkedHashMap<TagKey<Fluid>, Tracker>) {

    private constructor(fluids: Set<TagKey<Fluid>>) : this(fluids.associateWithTo(LinkedHashMap()) { Tracker() })

    private class Tracker {
        var height = 0.0
        var touching = false
        var eyesInside = false
        var accumulatedCurrent: Vec3 = Vec3.ZERO
        var currentCount = 0

        fun reset() {
            height = 0.0
            touching = false
            eyesInside = false
            accumulatedCurrent = Vec3.ZERO
            currentCount = 0
        }

        fun copyFrom(other: Tracker) {
            height = other.height
            touching = other.touching
            eyesInside = other.eyesInside
            accumulatedCurrent = other.accumulatedCurrent
            currentCount = other.currentCount
        }
    }

    /**
     * What 1.21.11 `Entity.baseTick` measures (Entity.java:523-524 -> :1516-1521 and `updateFluidOnEyes`, :1539-1555):
     * every height is cleared, each tracked fluid is measured, then the eyes.
     */
    fun update(entity: Entity, pos: Vec3, box: AABB, eyeY: Double, ignoreCurrent: Boolean) {
        trackers.values.forEach(Tracker::reset)
        for ((tag, tracker) in trackers) {
            if (tag == FluidTags.WATER && ridesDryBoat(entity)) {
                continue
            }
            measure(entity, box, tag, tracker, ignoreCurrent)
        }
        updateEyes(entity, pos, eyeY)
    }

    /**
     * What 1.21.11 `LivingEntity.checkFallDamage` re-measures after a move: WATER only, through
     * `updateInWaterStateAndDoWaterCurrentPushing` (LivingEntity.java:359-362 -> Entity.java:1524-1537). Nothing is
     * cleared first and the eyes are not touched, as in vanilla. 26.1 re-measures every fluid there.
     */
    fun updateAfterMove(entity: Entity, pos: Vec3, box: AABB, eyeY: Double, ignoreCurrent: Boolean) {
        val tracker = trackers[FluidTags.WATER] ?: return
        if (ridesDryBoat(entity)) {
            tracker.touching = false
            tracker.accumulatedCurrent = Vec3.ZERO
            tracker.currentCount = 0
            return
        }
        measure(entity, box, FluidTags.WATER, tracker, ignoreCurrent)
    }

    /**
     * The pushing half of `updateFluidHeightAndDoFluidPushing` (Entity.java:3602-3618) applied to the simulation's
     * [velocity]; returns the new velocity. [entity] decides only the player/non-player rule and whether the client's
     * hook applies (which, like `MixinEntityFluidPushing`, fires only when there is a push to apply).
     */
    fun applyCurrent(fluid: TagKey<Fluid>, entity: Entity, velocity: Vec3, scale: Double): Vec3 {
        val tracker = trackers[fluid] ?: return velocity
        var current = tracker.accumulatedCurrent
        if (current.length() <= 0.0) {
            return velocity
        }
        if (entity === mc.player && EventManager.callEvent(PlayerFluidCollisionCheckEvent(fluid)).isCancelled) {
            return velocity
        }

        if (tracker.currentCount > 0) {
            current = current.scale(1.0 / tracker.currentCount)
        }
        if (entity !is Player) {
            current = current.normalize()
        }

        current = current.scale(scale)
        if (abs(velocity.x) < 0.003 && abs(velocity.z) < 0.003 && current.length() < 0.0045000000000000005) {
            current = current.normalize().scale(0.0045000000000000005)
        }
        return velocity.add(current)
    }

    fun getFluidHeight(fluid: TagKey<Fluid>): Double = trackers[fluid]?.height ?: 0.0

    fun isInFluid(fluid: TagKey<Fluid>): Boolean {
        val tracker = trackers[fluid] ?: return false
        return if (fluid == FluidTags.WATER) tracker.touching else tracker.height > 0.0
    }

    fun isEyeInFluid(fluid: TagKey<Fluid>): Boolean = trackers[fluid]?.eyesInside ?: false

    fun copy(): SimulatedFluids {
        val copy = SimulatedFluids(trackers.keys)
        for ((tag, tracker) in trackers) {
            copy.trackers.getValue(tag).copyFrom(tracker)
        }
        return copy
    }

    /** The measuring half of `updateFluidHeightAndDoFluidPushing` (Entity.java:3559-3599) for one fluid. */
    private fun measure(entity: Entity, box: AABB, tag: TagKey<Fluid>, tracker: Tracker, ignoreCurrent: Boolean) {
        tracker.touching = false
        tracker.accumulatedCurrent = Vec3.ZERO
        tracker.currentCount = 0
        val level = entity.level()
        // :3560 - next to an unloaded chunk nothing is measured and the stored height is left as it was
        if (touchingUnloadedChunk(level, box)) {
            return
        }

        val fluidBox = box.deflate(0.001)
        val x0 = Mth.floor(fluidBox.minX)
        val x1 = Mth.ceil(fluidBox.maxX)
        val y0 = Mth.floor(fluidBox.minY)
        val y1 = Mth.ceil(fluidBox.maxY)
        val z0 = Mth.floor(fluidBox.minZ)
        val z1 = Mth.ceil(fluidBox.maxZ)
        val localPlayer = entity === mc.player
        val pos = BlockPos.MutableBlockPos()
        var height = 0.0

        for (x in x0 until x1) {
            for (y in y0 until y1) {
                for (z in z0 until z1) {
                    pos.set(x, y, z)
                    val fluidState = level.getFluidState(pos)
                    if (!fluidState.`is`(tag)) {
                        continue
                    }

                    // :3583 - int + float, so the fluid's top is a float as in vanilla
                    val top = (y + fluidState.getHeight(level, pos)).toDouble()
                    if (top < fluidBox.minY) {
                        continue
                    }

                    tracker.touching = true
                    height = max(top - fluidBox.minY, height)
                    if (!ignoreCurrent) {
                        var flow = flowAt(localPlayer, level, pos, fluidState)
                        if (height < 0.4) {
                            flow = flow.scale(height)
                        }
                        tracker.accumulatedCurrent = tracker.accumulatedCurrent.add(flow)
                        tracker.currentCount++
                    }
                }
            }
        }

        tracker.height = height
    }

    /** `Entity.updateFluidOnEyes()` (Entity.java:1539-1555) at the simulated eyes: one block, no chunk guard. */
    private fun updateEyes(entity: Entity, pos: Vec3, eyeY: Double) {
        trackers.values.forEach { it.eyesInside = false }
        val vehicle = entity.vehicle
        if (vehicle is AbstractBoat && !vehicle.isUnderWater &&
            vehicle.boundingBox.maxY >= eyeY && vehicle.boundingBox.minY <= eyeY
        ) {
            return
        }

        val level = entity.level()
        val eyePos = BlockPos.containing(pos.x, eyeY, pos.z)
        val eyeFluid = level.getFluidState(eyePos)
        // :1550 - int + float as well
        if (eyePos.y + eyeFluid.getHeight(level, eyePos) > eyeY) {
            for ((tag, tracker) in trackers) {
                if (eyeFluid.`is`(tag)) {
                    tracker.eyesInside = true
                }
            }
        }
    }

    /** `FluidState.getFlow`, with NoPush Liquids for the local player (compat MixinEntityFluidPushing). */
    private fun flowAt(localPlayer: Boolean, level: Level, pos: BlockPos, fluidState: FluidState): Vec3 {
        if (localPlayer && ModuleNoPush.ignoresLiquids()) {
            ModuleNoPush.liquidFlow(level, pos, fluidState)?.let { return it }
        }
        return fluidState.getFlow(level, pos)
    }

    companion object {

        /**
         * The fluid state [entity] has right now, read through its public getters (Entity.java:1469, :1619, :3635),
         * for reads before the simulation's first [update]. No current is carried over: every tick measures it anew.
         */
        fun of(entity: Entity): SimulatedFluids {
            val fluids = SimulatedFluids(linkedSetOf(FluidTags.WATER, FluidTags.LAVA))
            for ((tag, tracker) in fluids.trackers) {
                tracker.height = entity.getFluidHeight(tag)
                tracker.eyesInside = entity.isEyeInFluid(tag)
                tracker.touching = if (tag == FluidTags.WATER) entity.isInWater else tracker.height > 0.0
            }
            return fluids
        }

        /**
         * `updateInWaterStateAndDoWaterCurrentPushing` (Entity.java:1524-1527): riding a boat that is not under water,
         * water is not measured at all - not touching, no push, the height left as it was.
         */
        private fun ridesDryBoat(entity: Entity): Boolean {
            val vehicle = entity.vehicle
            return vehicle is AbstractBoat && !vehicle.isUnderWater
        }

        /** `Entity.touchingUnloadedChunk()` for the simulated box (`getBoundingBox().inflate(1.0)` + `hasChunksAt`). */
        private fun touchingUnloadedChunk(level: Level, box: AABB): Boolean {
            val inflated = box.inflate(1.0)
            return !level.hasChunksAt(
                Mth.floor(inflated.minX), Mth.floor(inflated.minZ), Mth.ceil(inflated.maxX), Mth.ceil(inflated.maxZ)
            )
        }
    }
}
