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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal

import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * What we have asked the server to do and not yet seen the answer to (`su.catlean.CrystalTracker`).
 *
 * Everything a crystal aura gets wrong at speed comes from acting on a world view one round trip out
 * of date: placing twice into the same cell because the first crystal has not spawned, or attacking
 * a crystal twice because the first hit is unacknowledged. Both are wasted actions and both look
 * exactly like a client not paying attention.
 *
 * Four separate ledgers, because they answer four different questions:
 *
 * - [attacked] — crystal ids we have hit. Gates `LimitBreak`.
 * - [reservations] — the SPACE a crystal we asked for will occupy. Gates `LimitPlace`, and it has to
 *   be a volume rather than a cell: a crystal is two blocks wide, so a placement one cell over lands
 *   inside one already on its way.
 * - [placements] and [attacks] — per-target attempt records. They are what makes "this keeps
 *   failing" answerable at all, which is both the `FailNotify` message and the filter that stops the
 *   aura hammering a crystal the server refuses to destroy.
 *
 * Timeouts are latency-derived rather than constant. A fixed half second is far too long on a local
 * connection and far too short on a bad one, and this is precisely a question about how long the
 * round trip takes.
 */
object CrystalTracker : MinecraftShortcuts {

    /** Crystal ids we attacked, and when. */
    private val attacked = ConcurrentHashMap<Int, Long>()

    /** The volume each in-flight placement will fill, and when it was asked for. */
    private val reservations = ConcurrentHashMap<AABB, Long>()

    private val placements = ConcurrentHashMap<BlockPos, Attempt>()
    private val attacks = ConcurrentHashMap<Int, Attempt>()

    /**
     * A record of asking for the same thing repeatedly.
     *
     * [distanceAtCreation] is what lets an entry retire early: if the player has walked away from
     * the position, whatever was being attempted there is no longer what they want, and holding the
     * record would block the cell for no reason.
     */
    private class Attempt(
        val position: Vec3,
        val place: Boolean,
        val distanceAtCreation: Double,
        var attempts: Int = 1,
        var time: Long = System.currentTimeMillis()
    ) {
        /** Enough failures at one spot that the configuration, not the luck, is the problem. */
        fun isFailing(latency: Int): Boolean =
            attempts >= max(MIN_ATTEMPTS, ceil(latency / ATTEMPT_PING_DIVISOR).toInt())
    }

    fun latency(): Int = (player.playerInfo?.latency ?: 0).coerceAtLeast(0)

    // ------------------------------------------------------------------ breaking

    fun markAttacked(entityId: Int) {
        attacked.putIfAbsent(entityId, System.currentTimeMillis())

        val position = world.getEntity(entityId)?.position() ?: return
        record(attacks, entityId, position, place = false)
    }

    /** Whether this crystal already has a hit on the way. Gates `LimitBreak`. */
    fun isAttacked(entityId: Int): Boolean {
        expire()
        return attacked.containsKey(entityId)
    }

    /**
     * Whether a crystal has refused to die often enough to be considered a ghost.
     *
     * A crystal the server keeps not destroying is either not there or not ours to break; either
     * way, continuing to swing at it is packets spent on nothing.
     */
    fun isGhost(entityId: Int): Boolean {
        expire()
        return attacks[entityId]?.isFailing(latency()) == true
    }

    // ------------------------------------------------------------------ placing

    fun markPlaced(pos: BlockPos) {
        reservations[crystalVolume(pos)] = System.currentTimeMillis()
        record(placements, pos.immutable(), pos.center, place = true)
    }

    /**
     * Whether a placement at [pos] would collide with one already in flight.
     *
     * `LimitPlace` is what decides how wide "collide" is. On, any overlapping reservation blocks it —
     * correct, because the crystals themselves would overlap. Off, only a reservation for the very
     * same cell counts, which places faster and produces the failures the strict mode avoids.
     */
    fun isReserved(pos: BlockPos, limitPlace: Boolean): Boolean {
        expire()

        val volume = crystalVolume(pos)

        return reservations.keys.any { reserved ->
            if (limitPlace) {
                reserved.intersects(volume)
            } else {
                reserved.center.distanceToSqr(volume.center) < SAME_CELL_EPSILON
            }
        }
    }

    /** Whether a placement here keeps failing, for the notification. */
    fun isFailingPlacement(pos: BlockPos): Boolean {
        expire()
        return placements[pos]?.isFailing(latency()) == true
    }

    /**
     * Retire the placement a spawn confirms, and free the space it reserved.
     *
     * Driven by the spawn packet rather than by scanning the world: the packet IS the confirmation,
     * and it arrives before the entity is built.
     */
    fun onCrystalSpawned(position: Vec3) {
        placements.keys.removeIf { it.center.distanceToSqr(position) < SPAWN_MATCH_DISTANCE_SQ }
        reservations.keys.removeIf { it.center.distanceToSqr(position) < RESERVATION_MATCH_DISTANCE_SQ }
    }

    fun clear() {
        attacked.clear()
        reservations.clear()
        placements.clear()
        attacks.clear()
    }

    // ------------------------------------------------------------------ internals

    private fun <K> record(into: ConcurrentHashMap<K, Attempt>, key: K, position: Vec3, place: Boolean) {
        into.compute(key) { _, existing ->
            if (existing == null) {
                Attempt(position, place, player.position().distanceToSqr(position))
            } else {
                existing.attempts++
                existing.time = System.currentTimeMillis()
                existing
            }
        }
    }

    /**
     * The space a crystal placed on [pos] will occupy.
     *
     * A block wider than the support in each horizontal direction and two tall above it — the
     * crystal's own hitbox, which is why a neighbouring placement conflicts with this one.
     */
    private fun crystalVolume(pos: BlockPos): AABB = AABB(
        pos.x - 0.5, pos.y + 1.0, pos.z - 0.5,
        pos.x + 1.5, pos.y + 3.0, pos.z + 1.5
    )

    private fun expire() {
        val now = System.currentTimeMillis()
        val latency = latency()

        attacked.entries.removeIf { now - it.value > latency * ATTACKED_PING_FACTOR }
        reservations.entries.removeIf {
            now - it.value > max(latency * RESERVATION_PING_FACTOR, MIN_RESERVATION_MS)
        }

        val self = player.position()
        placements.entries.removeIf { expired(it.value, self, now, latency) }
        attacks.entries.removeIf { expired(it.value, self, now, latency) }
    }

    /**
     * An attempt record dies either because the player has moved away from what it describes, or
     * because it is simply old.
     *
     * The movement threshold is tighter once the attempt is already failing: a record that is doing
     * nothing useful should be the first to go.
     */
    private fun expired(attempt: Attempt, self: Vec3, now: Long, latency: Int): Boolean {
        val moved = abs(attempt.distanceAtCreation - self.distanceToSqr(attempt.position))
        val allowed = if (attempt.isFailing(latency)) MOVED_WHILE_FAILING else MOVED_NORMALLY

        return moved >= allowed || now - attempt.time > ATTEMPT_LIFETIME_MS
    }

    /** Attacked ids stay on the books for two round trips. */
    private const val ATTACKED_PING_FACTOR = 2

    /** Reservations for one and a half, with a floor for connections fast enough to report zero. */
    private const val RESERVATION_PING_FACTOR = 1.5
    private const val MIN_RESERVATION_MS = 50.0

    private const val MIN_ATTEMPTS = 5
    private const val ATTEMPT_PING_DIVISOR = 25.0

    /**
     * How long an attempt record lives when nothing else retires it.
     *
     * The source's value is an encrypted constant that did not survive deobfuscation. A second is
     * long enough to accumulate the attempts the threshold needs on any playable connection, and
     * short enough that a stale record cannot hold a cell for a noticeable time.
     */
    private const val ATTEMPT_LIFETIME_MS = 1_000L

    private const val MOVED_WHILE_FAILING = 1.0
    private const val MOVED_NORMALLY = 10.0

    private const val SPAWN_MATCH_DISTANCE_SQ = 0.3
    private const val RESERVATION_MATCH_DISTANCE_SQ = 2.25
    private const val SAME_CELL_EPSILON = 0.01

}
