/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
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
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * 1.21.11 stand-in for 26.1's `net.minecraft.world.entity.EntityFluidInteraction`: the same API src/main
 * (SimulatedPlayer) uses, but computing what the 1.21.11 Entity computes, because that is the physics a 1.21.11
 * client runs and the model Grim applies to it (GrimPlayer.java:1112,1117 branch on <= 1.21.11):
 *
 * - heights and currents: `Entity.updateFluidHeightAndDoFluidPushing(tag, scale)` (1.21.11 Entity.java:3559-3632),
 *   split into the measuring half ([update]) and the pushing half ([applyCurrentTo]) the way 26.1 splits it;
 * - eyes: `Entity.updateFluidOnEyes()` (:1539-1555), one block at the eye position;
 * - "in fluid": water is `wasTouchingWater` = any fluid top at or above the box bottom (:1527-1535), lava is
 *   `fluidHeight > 0` (`isInLava`, :1623).
 *
 * Tracks [FluidTags.WATER] and [FluidTags.LAVA], the two 1.21.11 Entity pushes and tracks.
 *
 * The client's own fluid hooks are applied here as 26.1's `MixinEntityFluidInteraction` applies them to every vanilla
 * `EntityFluidInteraction` (SimulatedPlayer's copies included) when the entity is the local player: NoPush Liquids
 * replaces the flow ([measure]) and a cancelled `PlayerFluidCollisionCheckEvent` drops the push ([applyCurrentTo]).
 * The real 1.21.11 player's own pass is hooked separately (compat `MixinEntityFluidPushing`).
 */
class EntityFluidInteraction private constructor(private val trackers: Map<TagKey<Fluid>, Tracker>) {

    constructor(fluids: Set<TagKey<Fluid>>) : this(fluids.associateWithTo(LinkedHashMap()) { Tracker() })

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
     * What 1.21.11 `Entity.baseTick` measures (Entity.java:1515-1521 and `updateFluidOnEyes`, :1539-1555): every
     * height is cleared, then each tracked fluid is measured by the measuring half of
     * `updateFluidHeightAndDoFluidPushing`, then the eyes.
     */
    fun update(entity: Entity, ignoreCurrent: Boolean) {
        trackers.values.forEach(Tracker::reset)
        for ((tag, tracker) in trackers) {
            if (tag == FluidTags.WATER && ridesDryBoat(entity)) {
                continue
            }
            measure(entity, tag, tracker, ignoreCurrent)
        }
        updateEyes(entity)
    }

    /**
     * What 1.21.11 `LivingEntity.checkFallDamage` re-measures after a move: WATER only, through
     * `updateInWaterStateAndDoWaterCurrentPushing` (LivingEntity.java:359-362 -> Entity.java:1524-1537). 26.1 re-measures
     * every fluid there (`updateFluidInteraction`, 26.1.2 LivingEntity.java:359-362). Nothing is cleared first and the
     * eyes are not touched, as in vanilla.
     */
    fun updateWater(entity: Entity, ignoreCurrent: Boolean) {
        val tracker = trackers[FluidTags.WATER] ?: return
        if (ridesDryBoat(entity)) {
            tracker.touching = false
            tracker.accumulatedCurrent = Vec3.ZERO
            tracker.currentCount = 0
            return
        }
        measure(entity, FluidTags.WATER, tracker, ignoreCurrent)
    }

    /**
     * 1.21.11 `updateInWaterStateAndDoWaterCurrentPushing` (Entity.java:1524-1527): riding a boat that is not under
     * water, water is not measured at all - not touching, no push, and the height is left as it was (cleared already
     * on the base-tick path, :1517). 26.1 gets the same through the passenger's fluid box (boat-clipped or null).
     */
    private fun ridesDryBoat(entity: Entity): Boolean {
        val vehicle = entity.vehicle
        return vehicle is AbstractBoat && !vehicle.isUnderWater
    }

    /** The measuring half of 1.21.11 `updateFluidHeightAndDoFluidPushing` (Entity.java:3559-3599) for one fluid. */
    private fun measure(entity: Entity, tag: TagKey<Fluid>, tracker: Tracker, ignoreCurrent: Boolean) {
        tracker.touching = false
        tracker.accumulatedCurrent = Vec3.ZERO
        tracker.currentCount = 0
        // :3560 - next to an unloaded chunk nothing is measured and the stored height is left as it was
        if (entity.touchingUnloadedChunk()) {
            return
        }

        val level = entity.level()
        val box = entity.boundingBox.deflate(0.001)
        val x0 = Mth.floor(box.minX)
        val x1 = Mth.ceil(box.maxX)
        val y0 = Mth.floor(box.minY)
        val y1 = Mth.ceil(box.maxY)
        val z0 = Mth.floor(box.minZ)
        val z1 = Mth.ceil(box.maxZ)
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
                    if (top < box.minY) {
                        continue
                    }

                    tracker.touching = true
                    height = max(top - box.minY, height)
                    if (!ignoreCurrent) {
                        var flow = flowAt(entity, level, pos, fluidState)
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

    /** `FluidState.getFlow`, with NoPush Liquids for the local player (26.1 `MixinEntityFluidInteraction`). */
    private fun flowAt(entity: Entity, level: Level, pos: BlockPos, fluidState: FluidState): Vec3 {
        if (entity === mc.player && ModuleNoPush.ignoresLiquids()) {
            ModuleNoPush.liquidFlow(level, pos, fluidState)?.let { return it }
        }
        return fluidState.getFlow(level, pos)
    }

    /** 1.21.11 `Entity.updateFluidOnEyes()` (Entity.java:1539-1555): one block at the eyes, unguarded by chunks. */
    private fun updateEyes(entity: Entity) {
        trackers.values.forEach { it.eyesInside = false }
        val eyeY = entity.eyeY
        val vehicle = entity.vehicle
        if (vehicle is AbstractBoat && !vehicle.isUnderWater &&
            vehicle.boundingBox.maxY >= eyeY && vehicle.boundingBox.minY <= eyeY
        ) {
            return
        }

        val level = entity.level()
        val eyePos = BlockPos.containing(entity.x, eyeY, entity.z)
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

    /** The pushing half of 1.21.11 `updateFluidHeightAndDoFluidPushing` (Entity.java:3600-3618). */
    fun applyCurrentTo(fluid: TagKey<Fluid>, entity: Entity, scale: Double) {
        val tracker = trackers[fluid] ?: return
        // 26.1 MixinEntityFluidInteraction.hookFluidMovement: NoSlow Fluid cancels the local player's push
        if (entity === mc.player && EventManager.callEvent(PlayerFluidCollisionCheckEvent(fluid)).isCancelled) {
            return
        }
        var current = tracker.accumulatedCurrent
        if (current.length() <= 0.0) {
            return
        }

        if (tracker.currentCount > 0) {
            current = current.scale(1.0 / tracker.currentCount)
        }
        if (entity !is Player) {
            current = current.normalize()
        }

        val oldMovement = entity.deltaMovement
        current = current.scale(scale)
        if (abs(oldMovement.x) < 0.003 && abs(oldMovement.z) < 0.003 && current.length() < 0.0045000000000000005) {
            current = current.normalize().scale(0.0045000000000000005)
        }
        entity.deltaMovement = entity.deltaMovement.add(current)
    }

    fun getFluidHeight(fluid: TagKey<Fluid>): Double = trackers[fluid]?.height ?: 0.0

    fun isInFluid(fluid: TagKey<Fluid>): Boolean {
        val tracker = trackers[fluid] ?: return false
        return if (fluid == FluidTags.WATER) tracker.touching else tracker.height > 0.0
    }

    fun isEyeInFluid(fluid: TagKey<Fluid>): Boolean = trackers[fluid]?.eyesInside ?: false

    /** See the 26.1.2 version (src/compat/26.1.2/.../FluidCompat.kt). */
    fun deepCopy(): EntityFluidInteraction {
        val copy = EntityFluidInteraction(trackers.keys)
        for ((tag, tracker) in trackers) {
            copy.trackers.getValue(tag).copyFrom(tracker)
        }
        return copy
    }

    companion object {
        /**
         * The entity's current fluid state as 1.21.11 keeps it in fields of Entity (`fluidHeight`, `fluidOnEyes`,
         * `wasTouchingWater`), read through their public getters. The current is not kept between ticks on 1.21.11
         * (it is applied as it is measured), so the snapshot has none - [update] measures it again anyway.
         */
        fun of(entity: Entity): EntityFluidInteraction {
            val interaction = EntityFluidInteraction(setOf(FluidTags.WATER, FluidTags.LAVA))
            for ((tag, tracker) in interaction.trackers) {
                tracker.height = entity.getFluidHeight(tag)
                tracker.eyesInside = entity.isEyeInFluid(tag)
                tracker.touching = if (tag == FluidTags.WATER) entity.isInWater else tracker.height > 0.0
            }
            return interaction
        }
    }
}

/** 26.1.2 `Entity.fluidInteraction`; on 1.21.11 a snapshot built from the Entity's own fluid fields. */
val Entity.fluidInteraction: EntityFluidInteraction
    get() = EntityFluidInteraction.of(this)

/** See the 26.1.2 version (src/compat/26.1.2/.../FluidCompat.kt). */
fun EntityFluidInteraction.deepCopy(): EntityFluidInteraction = this.deepCopy()
