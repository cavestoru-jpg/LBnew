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
package net.ccbluex.liquidbounce.features.module.modules.combat.totem

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.features.module.modules.player.nofall.ModuleNoFall
import net.ccbluex.liquidbounce.utils.block.getBlock
import net.ccbluex.liquidbounce.utils.block.getPotentialSecondBedBlock
import net.ccbluex.liquidbounce.utils.block.getSortedSphere
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.block.isCharged
import net.ccbluex.liquidbounce.utils.block.isFallDamageBlocking
import net.ccbluex.liquidbounce.utils.entity.FallingPlayer
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.entity.getEffectiveDamage
import net.ccbluex.liquidbounce.utils.entity.getExplosionDamageFromEntity
import net.ccbluex.liquidbounce.utils.entity.isBurrowed
import net.ccbluex.liquidbounce.utils.entity.isInHole
import net.ccbluex.liquidbounce.utils.world.bedRule
import net.ccbluex.liquidbounce.utils.world.respawnAnchorWorks
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Pose
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.RespawnAnchorBlock

/**
 * Incoming-damage prediction for the totem features.
 *
 * The damage model itself is NOT new: `utils/entity/EntityExtensions.kt` already mirrors the vanilla
 * pipeline ([getEffectiveDamage], [getExplosionDamageFromEntity], [getDamageFromExplosion]) and
 * `player/offhand/Totem.kt` already wires it up. That wiring is what this class lifts out, because
 * there it is a chain of nested `object`s parented to `ModuleOffhand` and cannot be mounted anywhere
 * else. Here it is a CLASS taking its owner as a constructor argument - the
 * `tree(WallHitBypass(this))` / `tree(PointTracker(this))` shape - so `ModuleMainHandTotem` and
 * `ModuleAutoTotem` can each own an instance with its own settings.
 *
 * Deliberate differences from the original wiring:
 * - **The verdict is cached per tick** ([warrantsTotem]). `ModuleAutoTotem.condition()` is called
 *   from `ScheduleInventoryActionEvent`, which fires MANY times inside one client tick
 *   (`InventoryManager`'s cycle loop), so an uncached [damageFromBlocks] would re-walk a
 *   ~4000-block sphere several times per tick. The cache key carries the health and the threshold,
 *   so a mid-tick damage packet still forces a recompute.
 * - **The block sphere is `by lazy`, not built from an `onChanged` hook.** The original fills its
 *   sphere field only from `onChanged`, which does not fire when the setting merely LOADS as true
 *   out of a saved config - that path leaves the field null and silently disables the block scan.
 * - **A null block state is skipped, not force-unwrapped.** The original dereferences the state of
 *   every sphere position; at a chunk border that is a crash rather than a missed prediction.
 * - The sub-toggles are flat booleans rather than nested toggleable groups, because a class cannot
 *   host nested `object` declarations the way the original's nested groups do.
 *
 * @param enabledByDefault off for `ModuleAutoTotem`, whose javelin semantics stay 1:1 by default
 *   (AGENTS.md guards that), on for `ModuleMainHandTotem`, which has no such legacy to protect.
 */
class IncomingDamage(
    owner: EventListener,
    enabledByDefault: Boolean,
) : ToggleableValueGroup(owner, "IncomingDamage", enabledByDefault) {

    /**
     * Compare the health left AFTER the predicted damage against the threshold, rather than asking
     * whether the damage alone would kill.
     *
     * On (the default) this is the aggressive reading: a totem goes in whenever
     * `health - predicted <= threshold`, so it is occasionally spent on a hit that would have been
     * survivable. Off, the prediction only fires when the incoming damage covers the whole health
     * bar - fewer swaps, but a double crystal landing inside one round trip can outrun it.
     */
    private val subtractCalculatedDamage by boolean("SubtractCalculatedDamage", true)

    /** Crystals, primed TNT, TNT minecarts and creepers, via [getExplosionDamageFromEntity]. */
    private val explosionEntities by boolean("ExplosionEntities", true)

    /**
     * Beds and charged respawn anchors. Off by default: it walks a radius-[BLOCK_SCAN_RADIUS] sphere
     * of block states, far and away the most expensive thing in here.
     */
    private val explosionBlocks by boolean("ExplosionBlocks", false)

    /** Fall damage, through the same predictor the offhand module uses. */
    private val fall by boolean("FallDamage", true)

    /** Do not count fall damage while actually gliding on an elytra. */
    private val fallIgnoreElytra by boolean("FallIgnoreElytra", false)

    /**
     * While burrowed or standing in a hole, use [safeHealth] in place of the caller's threshold.
     *
     * Explosions barely reach through obsidian, so the lower number lets a useful item stay in hand
     * longer. It can only ever make the feature LESS eager, never more.
     */
    private val safety by boolean("Safety", true)

    private val safeHealth by float("SafeHealth", 10f, 0f..20f, "HP")

    /** Offsets walked by [damageFromBlocks]; built once, on first use. */
    private val sphere by lazy { BlockPos.ZERO.getSortedSphere(BLOCK_SCAN_RADIUS) }

    /** The last prediction, for the debug read-out only. */
    var lastPredicted = 0f
        private set

    private var cachedTick = -1
    private var cachedHealth = Float.NaN
    private var cachedThreshold = Float.NaN
    private var cachedResult = false

    /**
     * Whether the predicted incoming damage warrants a totem at [threshold].
     *
     * Cheap to call repeatedly inside one tick - see the class KDoc on the cache. Callers check
     * [enabled] themselves and fall back to their own plain health test, so turning this group off
     * restores their original behaviour exactly.
     *
     * @param effectiveHealth health plus whatever absorption the caller decided to count.
     * @param threshold the caller's own health threshold, already adjusted for what it knows about
     *   (an elytra in the chest slot, a release hysteresis).
     */
    fun warrantsTotem(effectiveHealth: Float, threshold: Float): Boolean {
        val tick = player.tickCount
        if (tick == cachedTick && effectiveHealth == cachedHealth && threshold == cachedThreshold) {
            return cachedResult
        }

        val result = compute(effectiveHealth, threshold)

        cachedTick = tick
        cachedHealth = effectiveHealth
        cachedThreshold = threshold
        cachedResult = result

        return result
    }

    /** Drops the per-tick cache. For disable / world change / death paths. */
    fun reset() {
        cachedTick = -1
        cachedHealth = Float.NaN
        cachedThreshold = Float.NaN
        cachedResult = false
        lastPredicted = 0f
    }

    /**
     * The original's `healthBelowThreshold`, restated.
     *
     * The sources are probed cheapest first and each one short-circuits the moment the running
     * maximum covers [allowedDamage] - there is no reason to keep scanning once the answer cannot
     * change any more.
     */
    private fun compute(effectiveHealth: Float, threshold: Float): Boolean {
        val safeNow = safety && (player.isBurrowed() || player.isInHole())
        val effectiveThreshold = if (safeNow) safeHealth else threshold

        var allowedDamage = effectiveHealth - effectiveThreshold

        // At or under the threshold on health alone; no prediction needed.
        if (allowedDamage <= 0f) {
            lastPredicted = 0f
            return true
        }

        // Without the subtraction the question becomes "would this alone kill me", so the whole
        // health bar is what the damage has to cover.
        if (!subtractCalculatedDamage) {
            allowedDamage = effectiveHealth
        }

        var predicted = damageFromEntities(allowedDamage)

        if (predicted < allowedDamage) {
            predicted = predicted.coerceAtLeast(damageFromBlocks(allowedDamage))
        }

        // Fall damage ADDS to an explosion rather than competing with it: landing into a crystal is
        // both at once. The original does the same.
        if (predicted < allowedDamage) {
            predicted += fallDamage()
        }

        lastPredicted = predicted
        return predicted >= allowedDamage
    }

    /** The worst single explosive entity around us. */
    private fun damageFromEntities(allowedDamage: Float): Float {
        if (!explosionEntities) {
            return 0f
        }

        var maxDamage = 0f

        for (entity in world.entitiesForRendering()) {
            maxDamage = maxDamage.coerceAtLeast(player.getExplosionDamageFromEntity(entity))

            if (maxDamage >= allowedDamage) {
                return maxDamage
            }
        }

        return maxDamage
    }

    /**
     * The worst bed or charged anchor around us.
     *
     * The exploding block is passed as `exclude` because vanilla removes it BEFORE resolving its
     * explosion, so leaving it in would have it shield the blast it is itself producing. A bed is
     * two blocks and both have to go.
     */
    private fun damageFromBlocks(allowedDamage: Float): Float {
        if (!explosionBlocks) {
            return 0f
        }

        val bedsAreInert = !world.bedRule.explodes
        val anchorsAreInert = world.respawnAnchorWorks
        val playerPos = player.blockPosition()
        var maxDamage = 0f

        for (offset in sphere) {
            val pos = offset.offset(playerPos)
            val block = pos.getBlock()
            val state = pos.getState() ?: continue

            val noBedExplosion = bedsAreInert || block !is BedBlock
            val noAnchorExplosion =
                anchorsAreInert || block !is RespawnAnchorBlock || !block.isCharged(state)

            if (noBedExplosion && noAnchorExplosion) {
                continue
            }

            val exclude = if (noBedExplosion) {
                listOf(pos)
            } else {
                listOf(pos, block.getPotentialSecondBedBlock(state, pos))
            }

            maxDamage = maxDamage.coerceAtLeast(
                player.getDamageFromExplosion(
                    pos = pos.center,
                    power = BLOCK_BLAST_POWER,
                    explosionRange = BLOCK_BLAST_RANGE,
                    damageDistance = BLOCK_BLAST_RANGE * BLOCK_BLAST_RANGE,
                    exclude = exclude,
                    damageSource = player.damageSources().badRespawnPointExplosion(pos.center)
                )
            )

            if (maxDamage >= allowedDamage) {
                return maxDamage
            }
        }

        return maxDamage
    }

    /** What the ground we are heading for would do to us. */
    private fun fallDamage(): Float {
        if (!fall || ModuleNoFall.running || player.fallDistance <= MIN_FALL_DISTANCE) {
            return 0f
        }

        if (fallIgnoreElytra && player.isFallFlying && player.hasPose(Pose.FALL_FLYING)) {
            return 0f
        }

        val collision = FallingPlayer.fromPlayer(player).findCollision(FALL_LOOKAHEAD_TICKS)?.pos
            ?: return 0f

        if (collision.isFallDamageBlocking()) {
            return 0f
        }

        return player.getEffectiveDamage(
            player.damageSources().fall(),
            player.calculateFallDamage(player.fallDistance, 1f).toFloat()
        )
    }

    private companion object {

        /** Radius of the bed / anchor scan, matching the original's 10. */
        const val BLOCK_SCAN_RADIUS = 10f

        /** Vanilla bed / respawn-anchor blast power and its reach. */
        const val BLOCK_BLAST_POWER = 5f
        const val BLOCK_BLAST_RANGE = 10f

        /** Vanilla takes no fall damage below this distance. */
        const val MIN_FALL_DISTANCE = 3f

        /** How far ahead [FallingPlayer] is simulated. */
        const val FALL_LOOKAHEAD_TICKS = 20

    }

}
