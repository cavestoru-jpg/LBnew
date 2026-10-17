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
import net.minecraft.core.SectionPos
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.material.Fluid
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * The fluid state of a SIMULATED entity: 26.1.2's `EntityFluidInteraction` (EntityFluidInteraction.java), line for
 * line, but measured at the simulation's position and box and pushing the simulation's velocity.
 *
 * Vanilla's class reads everything off the entity (`getFluidInteractionBox`, `getBoundingBox().minY`, `getBlockX/Z`,
 * `getEyeY`, :34-45) and pushes through `entity.addDeltaMovement` (:188). SimulatedPlayer used to hand it the REAL
 * player, so every simulated tick in moving fluid measured where the player is instead of where the simulation is,
 * and pushed the live player's velocity - which then disagrees with what the client sends.
 *
 * The client's own hooks on vanilla's class (`MixinEntityFluidInteraction`) are applied here the same way, for the
 * local player only: NoPush Liquids replaces the flow, a cancelled `PlayerFluidCollisionCheckEvent` drops the push.
 * The 1.21.11 version of this class (src/compat/1.21.11) follows 1.21.11's fluid rules.
 */
class SimulatedFluids private constructor(private val trackers: LinkedHashMap<TagKey<Fluid>, Tracker>) {

    private class Tracker {
        var height = 0.0
        var eyesInside = false
        var accumulatedCurrent: Vec3 = Vec3.ZERO
        var currentCount = 0

        fun reset() {
            height = 0.0
            eyesInside = false
            accumulatedCurrent = Vec3.ZERO
            currentCount = 0
        }

        fun copyFrom(other: Tracker) {
            height = other.height
            eyesInside = other.eyesInside
            accumulatedCurrent = other.accumulatedCurrent
            currentCount = other.currentCount
        }
    }

    /**
     * `EntityFluidInteraction.update(entity, ignoreCurrent)` (:32-89) for [entity] standing at [pos] with [box] and
     * eyes at [eyeY]: `Entity.updateFluidInteraction`'s measurement (Entity.java:1559-1560).
     */
    fun update(entity: Entity, pos: Vec3, box: AABB, eyeY: Double, ignoreCurrent: Boolean) {
        trackers.values.forEach(Tracker::reset)
        val fluidBox = fluidInteractionBox(entity, pos, box) ?: return
        val x0 = Mth.floor(fluidBox.minX)
        val y0 = Mth.floor(fluidBox.minY)
        val z0 = Mth.floor(fluidBox.minZ)
        val x1 = Mth.ceil(fluidBox.maxX) - 1
        val y1 = Mth.ceil(fluidBox.maxY) - 1
        val z1 = Mth.ceil(fluidBox.maxZ) - 1
        val level = entity.level()
        if (!hasFluidAndLoaded(level, x0 - 1, y0, z0 - 1, x1 + 1, y1, z1 + 1)) {
            return
        }

        val entityY = box.minY
        val eyeBlockX = Mth.floor(pos.x)
        val eyeBlockZ = Mth.floor(pos.z)
        val localPlayer = entity === mc.player
        val mutablePos = BlockPos.MutableBlockPos()
        for (x in x0..x1) {
            for (y in y0..y1) {
                for (z in z0..z1) {
                    mutablePos.set(x, y, z)
                    val fluidState = level.getFluidState(mutablePos)
                    if (fluidState.isEmpty) {
                        continue
                    }

                    val fluidBottom = mutablePos.y.toDouble()
                    val fluidTop = fluidBottom + fluidState.getHeight(level, mutablePos)
                    if (fluidTop < fluidBox.minY) {
                        continue
                    }

                    val tracker = trackerFor(fluidState.type) ?: continue
                    if (x == eyeBlockX && z == eyeBlockZ && eyeY >= fluidBottom && eyeY <= fluidTop) {
                        tracker.eyesInside = true
                    }
                    tracker.height = max(fluidTop - entityY, tracker.height)
                    if (!ignoreCurrent) {
                        var flow = flowAt(localPlayer, level, mutablePos, fluidState)
                        if (tracker.height < 0.4) {
                            flow = flow.scale(tracker.height)
                        }
                        tracker.accumulatedCurrent = tracker.accumulatedCurrent.add(flow)
                        tracker.currentCount++
                    }
                }
            }
        }
    }

    /**
     * What `LivingEntity.checkFallDamage` re-measures after a move on 26.1: everything
     * (`updateFluidInteraction`, LivingEntity.java:359-362). The 1.21.11 version re-measures water only.
     */
    fun updateAfterMove(entity: Entity, pos: Vec3, box: AABB, eyeY: Double, ignoreCurrent: Boolean) =
        update(entity, pos, box, eyeY, ignoreCurrent)

    /**
     * `Tracker.applyCurrentTo(entity, scale)` (:172-190) applied to the simulation's [velocity]; returns the new
     * velocity. [entity] decides only the player/non-player rule and whether the client's hook applies.
     */
    fun applyCurrent(fluid: TagKey<Fluid>, entity: Entity, velocity: Vec3, scale: Double): Vec3 {
        val tracker = trackers[fluid] ?: return velocity
        // MixinEntityFluidInteraction.hookFluidMovement (applyCurrentTo HEAD): NoSlow Fluid cancels the local
        // player's push
        if (entity === mc.player && EventManager.callEvent(PlayerFluidCollisionCheckEvent(fluid)).isCancelled) {
            return velocity
        }
        if (tracker.currentCount == 0 || tracker.accumulatedCurrent.lengthSqr() < 1.0E-5f.toDouble()) {
            return velocity
        }

        var impulse = if (entity !is Player) {
            tracker.accumulatedCurrent.normalize()
        } else {
            tracker.accumulatedCurrent.scale(1.0 / tracker.currentCount)
        }
        impulse = impulse.scale(scale)
        if (abs(velocity.x) < 0.003 && abs(velocity.z) < 0.003 && impulse.length() < 0.0045000000000000005) {
            impulse = impulse.normalize().scale(0.0045000000000000005)
        }
        return velocity.add(impulse)
    }

    fun getFluidHeight(fluid: TagKey<Fluid>): Double = trackers[fluid]?.height ?: 0.0

    /** `EntityFluidInteraction.isInFluid` (:145-147): any height. */
    fun isInFluid(fluid: TagKey<Fluid>): Boolean = getFluidHeight(fluid) > 0.0

    fun isEyeInFluid(fluid: TagKey<Fluid>): Boolean = trackers[fluid]?.eyesInside ?: false

    fun copy(): SimulatedFluids {
        val copy = SimulatedFluids(trackers.keys)
        for ((tag, tracker) in trackers) {
            copy.trackers.getValue(tag).copyFrom(tracker)
        }
        return copy
    }

    private constructor(fluids: Set<TagKey<Fluid>>) : this(fluids.associateWithTo(LinkedHashMap()) { Tracker() })

    /** `getTrackerFor` (:121-131). */
    private fun trackerFor(fluid: Fluid): Tracker? =
        trackers.entries.firstOrNull { (tag, _) -> fluid.`is`(tag) }?.value

    /** `FluidState.getFlow`, with NoPush Liquids for the local player (`MixinEntityFluidInteraction`). */
    private fun flowAt(localPlayer: Boolean, level: Level, pos: BlockPos, fluidState: FluidState): Vec3 {
        if (localPlayer && ModuleNoPush.ignoresLiquids()) {
            ModuleNoPush.liquidFlow(level, pos, fluidState)?.let { return it }
        }
        return fluidState.getFlow(level, pos)
    }

    companion object {

        /**
         * The fluid state [entity] has right now, read through its public getters (Entity.java:1647-1649, :3603-3605),
         * for reads before the simulation's first [update]. No current is carried over: every tick measures it anew.
         */
        fun of(entity: Entity): SimulatedFluids {
            val fluids = SimulatedFluids(linkedSetOf(FluidTags.WATER, FluidTags.LAVA))
            for ((tag, tracker) in fluids.trackers) {
                tracker.height = entity.getFluidHeight(tag)
                tracker.eyesInside = entity.isEyeInFluid(tag)
            }
            return fluids
        }

        /**
         * `Entity.getFluidInteractionBox` (Entity.java:4012-4021) at the simulated position: the box deflated by
         * 0.001; for a passenger the vehicle's own clipping (`modifyPassengerFluidInteractionBox` is protected), read
         * through the entity's getter and moved to [pos].
         */
        private fun fluidInteractionBox(entity: Entity, pos: Vec3, box: AABB): AABB? {
            if (entity.vehicle == null) {
                return box.deflate(0.001)
            }
            return entity.fluidInteractionBox?.move(pos.subtract(entity.position()))
        }

        /** `hasFluidAndLoaded` (:91-119). */
        private fun hasFluidAndLoaded(level: Level, x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): Boolean {
            val sectionX0 = SectionPos.blockToSectionCoord(x0)
            val sectionY0 = SectionPos.blockToSectionCoord(y0)
            val sectionZ0 = SectionPos.blockToSectionCoord(z0)
            val sectionX1 = SectionPos.blockToSectionCoord(x1)
            val sectionY1 = SectionPos.blockToSectionCoord(y1)
            val sectionZ1 = SectionPos.blockToSectionCoord(z1)
            var hasFluid = false
            for (chunkZ in sectionZ0..sectionZ1) {
                for (chunkX in sectionX0..sectionX1) {
                    val chunk = level.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) ?: return false
                    val sections = chunk.sections
                    for (sectionY in sectionY0..sectionY1) {
                        val sectionIndex = chunk.getSectionIndexFromSectionY(sectionY)
                        if (sectionIndex >= 0 && sectionIndex < sections.size) {
                            hasFluid = hasFluid or sections[sectionIndex].hasFluid()
                        }
                    }
                }
            }
            return hasFluid
        }
    }
}
