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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FIRST_PRIORITY
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Where each player will be over the next twenty ticks (`su.catlean.wf`).
 *
 * A crystal decided now goes off later, and over that gap the target moves. Aiming the calculation
 * at where they were is how an aura lands a full-damage hit on empty air behind a sprinting player.
 *
 * What this is NOT is a straight-line extrapolation, which is what an earlier version of this port
 * used. Straight lines are wrong in exactly the situations that decide fights: a player running at a
 * wall does not pass through it, one stepping off a ledge does not keep their height, and one who
 * has already stopped does not keep sliding. The source simulates instead — clamped horizontal
 * speed, gravity, and a real collide-and-slide against the world, twenty ticks deep, refreshed every
 * tick.
 *
 * The clamps matter as much as the physics. Horizontal speed is pinned into a band rather than taken
 * literally, because a single tick's delta is noisy and a player who was momentarily fast is not
 * about to keep accelerating. Below the lower bound the horizontal component is dropped entirely —
 * that is the difference between "walking" and "standing still while strafing a pixel".
 */
object CrystalPrediction : EventListener, MinecraftShortcuts {

    /** How many ticks ahead are simulated. Nothing asks for more than this. */
    const val HORIZON = 20

    private val tracks = HashMap<UUID, List<AABB>>()

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = FIRST_PRIORITY) {
        tracks.clear()

        for (candidate in world.players()) {
            tracks[candidate.uuid] = simulate(candidate)
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        tracks.clear()
    }

    /** Where [player]'s box will be in [ticks] ticks. Falls back to where it is now. */
    fun box(player: Player, ticks: Int): AABB {
        val track = tracks[player.uuid] ?: return player.boundingBox
        return track[ticks.coerceIn(0, track.lastIndex)]
    }

    /**
     * The FEET of the predicted box.
     *
     * Explosion damage is measured from the bottom of an entity, not its centre, so this is the
     * point the damage model wants.
     */
    fun feet(player: Player, ticks: Int): Vec3 {
        val predicted = box(player, ticks)
        return predicted.center.add(0.0, -predicted.ysize / 2.0, 0.0)
    }

    /**
     * Simulate one player forward, returning a box per tick.
     *
     * Starts from the PREVIOUS tick's position rather than the current one, matching the source: the
     * delta was measured across that step, so applying it from where the step began keeps the two
     * consistent.
     */
    private fun simulate(target: Player): List<AABB> {
        val delta = if (target === player) {
            target.deltaMovement
        } else {
            Vec3(target.x - target.xOld, target.y - target.yOld, target.z - target.zOld)
        }

        var dx = delta.x
        var dz = delta.z
        var dy = delta.y

        val horizontal = hypot(dx, dz)
        val floor = if (target.isShiftKeyDown) SNEAK_SPEED else WALK_SPEED
        val speed = horizontal.coerceIn(floor, SPRINT_SPEED)

        if (horizontal != 0.0) {
            dx = dx / horizontal * speed
            dz = dz / horizontal * speed
        }

        // A player who is airborne and still rising is at the top of a jump by the time this
        // matters; treating them as already falling is closer than carrying the upward velocity.
        if (!target.onGround() && dy > 0.0) {
            dy = GRAVITY_STEP
        }

        var box = target.boundingBox.move(
            target.xOld - target.x,
            target.yOld - target.y,
            target.zOld - target.z
        )

        if (horizontal < STANDING_STILL) {
            dx = 0.0
            dz = 0.0

            // Neither moving nor falling: they are simply standing, and twenty copies of the same
            // box is both the right answer and far cheaper than simulating it.
            if (abs(dy) < STANDING_VERTICAL) {
                return List(HORIZON) { box }
            }
        }

        val track = ArrayList<AABB>(HORIZON)

        repeat(HORIZON) {
            dy = if (onGround(box)) {
                GRAVITY_STEP
            } else {
                (dy - GRAVITY_ACCEL) * DRAG
            }

            box = step(box, dx, dy, dz)
            track.add(box)
        }

        return track
    }

    private fun onGround(box: AABB): Boolean =
        world.getBlockCollisions(null, box.move(0.0, GROUND_PROBE, 0.0)).any()

    /**
     * Move the box, sliding along whatever stops it — axis at a time, vertical first.
     *
     * The order is vanilla's and it is not interchangeable: resolving Y first is what lets a player
     * land on a block and then keep moving across it, rather than being stopped by its side.
     */
    private fun step(box: AABB, dx: Double, dy: Double, dz: Double): AABB {
        val collisions = world.getBlockCollisions(null, box.expandTowards(dx, dy, dz)).toList()

        val movedY = Shapes.collide(net.minecraft.core.Direction.Axis.Y, box, collisions, dy)
        var result = box.move(0.0, movedY, 0.0)

        val movedX = Shapes.collide(net.minecraft.core.Direction.Axis.X, result, collisions, dx)
        result = result.move(movedX, 0.0, 0.0)

        val movedZ = Shapes.collide(net.minecraft.core.Direction.Axis.Z, result, collisions, dz)
        return result.move(0.0, 0.0, movedZ)
    }

    /**
     * The horizontal speed band.
     *
     * Taken from the source verbatim. They are not round numbers because they are not thresholds
     * somebody chose — they are the actual per-tick speeds of sneaking, walking and sprinting.
     */
    private const val SNEAK_SPEED = 0.08511
    private const val WALK_SPEED = 0.2837
    private const val SPRINT_SPEED = 0.45392

    /** Below this the horizontal component is noise, not travel. */
    private const val STANDING_STILL = 0.05674

    /** And below this vertically, the player is not going anywhere at all. */
    private const val STANDING_VERTICAL = 0.1

    private const val GRAVITY_STEP = -0.0784
    private const val GRAVITY_ACCEL = 0.08
    private const val DRAG = 0.98

    /** How far down to look when asking whether the box is resting on something. */
    private const val GROUND_PROBE = -0.01

}
