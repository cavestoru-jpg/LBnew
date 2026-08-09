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

import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.Difficulty
import net.minecraft.core.registries.Registries
import net.minecraft.world.damagesource.CombatRules
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.damagesource.DamageTypes
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.shapes.Shapes
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * How much an end crystal exploding at a point would hurt somebody (`su.catlean.qh`).
 *
 * The arithmetic is vanilla's and is reproduced exactly, because anything else makes every decision
 * built on top of it wrong: a min-damage threshold is only meaningful if the number it compares
 * against is the number the server will produce. What is NOT vanilla — and what this exists for —
 * is that the world can be described as it WILL be rather than as it is:
 *
 * - [ghost] positions are treated as air: blocks about to be mined or blown up, which will not be
 *   shielding the target by the time the crystal goes off.
 * - [solid] positions are treated as full blocks: obsidian we are about to place, which WILL be
 *   shielding us.
 *
 * Without those two lists the calculation is always one action behind — it would refuse a placement
 * because of a block that is already being broken, and walk into a blast because the base it is
 * about to place does not exist yet.
 */
object CrystalDamage : MinecraftShortcuts {

    /**
     * End crystals explode with power 6, and vanilla's blast radius is twice the power. Every
     * distance in the formula is expressed as a fraction of it.
     */
    private const val BLAST_DIAMETER = 12.0

    /** Protection points assumed per armour piece when the real enchantments are not to be trusted. */
    private const val ASSUMED_PROTECTION_PER_PIECE = 8.0f

    /**
     * Blast resistance at or above which a block is never destroyed by the explosion, so it can be
     * trusted to keep blocking line of sight.
     */
    private const val INDESTRUCTIBLE_RESISTANCE = 600.0f

    /** Blocks a single ray may be restarted past before the walk is abandoned as blocked. */
    private const val MAX_CLIP_RESTARTS = 32

    /** How far past an ignored block to restart, so the next clip does not find the same one. */
    private const val RESTART_EPSILON = 1.0E-4

    private const val PLAYER_HALF_WIDTH = 0.3
    private const val PLAYER_HEIGHT = 1.8

    /**
     * Damage [target] would take from a crystal at [explosionPos].
     *
     * Returns 0 past the blast radius without doing any work — that early exit is not just an
     * optimisation, it is what keeps the per-position cost low enough to scan a whole region.
     */
    fun damage(
        explosionPos: Vec3,
        target: ConfigState.EntityState,
        difficulty: Difficulty,
        ghost: List<BlockPos> = emptyList(),
        solid: List<BlockPos> = emptyList(),
        terrainIgnore: Boolean = false
    ): Float {
        // Creative players take nothing, so every figure computed for one is a zero the scan spent
        // hundreds of rays arriving at.
        if (target.creative) {
            return 0.0f
        }

        val box = target.box

        // Distance is measured from the target's FEET, not the centre of its box: vanilla puts the
        // reference point at the bottom of the entity.
        val feet = box.center.add(0.0, -box.ysize / 2.0, 0.0)
        val distanceRatio = feet.distanceTo(explosionPos) / BLAST_DIAMETER

        if (distanceRatio > 1.0) {
            return 0.0f
        }

        // No early-out at zero exposure. The curve does not bottom out at zero — it bottoms out at
        // one, and the server deals that one point through armour like any other. Short-circuiting
        // here reported a fully covered player as taking nothing, which then read as a free hit.
        val exposure = seenPercent(explosionPos, box, ghost, solid, terrainIgnore)

        return applyMitigation(target, difficulty, rawDamage(distanceRatio, exposure.toDouble()))
    }

    /**
     * Damage before armour for somebody standing at [position], sized like a player.
     *
     * For friend protection, which asks a different question from targeting: not "how hard would
     * this hit" but "could this hit them at all". Skipping the mitigation makes it an UPPER bound,
     * and for a feature whose job is to not hurt teammates, over-estimating is the correct way to be
     * wrong.
     */
    fun unmitigatedDamage(
        explosionPos: Vec3,
        position: Vec3,
        terrainIgnore: Boolean = false
    ): Float {
        val box = AABB(
            position.x - PLAYER_HALF_WIDTH, position.y, position.z - PLAYER_HALF_WIDTH,
            position.x + PLAYER_HALF_WIDTH, position.y + PLAYER_HEIGHT, position.z + PLAYER_HALF_WIDTH
        )

        val distanceRatio = position.distanceTo(explosionPos) / BLAST_DIAMETER
        if (distanceRatio > 1.0) {
            return 0.0f
        }

        val exposure = seenPercent(explosionPos, box, emptyList(), emptyList(), terrainIgnore)
        return rawDamage(distanceRatio, exposure.toDouble())
    }

    /**
     * Vanilla's explosion damage curve, before anything the target is wearing.
     *
     * `v` is how much of the blast reaches them — distance and cover folded into one number — and
     * the curve is quadratic in it, which is why half the distance is far more than twice the damage.
     */
    private fun rawDamage(distanceRatio: Double, exposure: Double): Float {
        val v = (1.0 - distanceRatio) * exposure
        return ((v * v + v) / 2.0 * 7.0 * BLAST_DIAMETER + 1.0).toFloat()
    }

    /**
     * Armour, resistance and protection, in the order the server applies them.
     *
     * Order is load-bearing. Difficulty scales the raw number first, armour absorbs a share of what
     * is left, resistance scales that, and protection enchantments come last — applying any two of
     * them the other way round produces a different figure.
     */
    private fun applyMitigation(
        target: ConfigState.EntityState,
        difficulty: Difficulty,
        raw: Float
    ): Float {
        var damage = when (difficulty) {
            Difficulty.PEACEFUL -> return 0.0f
            Difficulty.EASY -> min(raw / 2.0f + 1.0f, raw)
            Difficulty.HARD -> raw * 1.5f
            else -> raw
        }

        damage = afterArmor(damage, target.armorValue, target.armorToughness)

        target.resistanceAmplifier?.let { amplifier ->
            val remaining = 25 - (amplifier + 1) * 5
            damage = max(damage * remaining / 25.0f, 0.0f)
        }

        if (damage <= 0.0f) {
            return 0.0f
        }

        return if (target.protectionPoints > 0.0f) {
            CombatRules.getDamageAfterMagicAbsorb(damage, target.protectionPoints)
        } else {
            damage
        }
    }

    /**
     * Vanilla's armour absorption, reimplemented rather than called.
     *
     * `CombatRules.getDamageAfterAbsorb` takes a `LivingEntity`, and reaching through one from the
     * worker thread is exactly what crashed the client: its attribute map is a set the game thread
     * is mutating, and the iterator dereferences a field mid-swap. The entity is only used there for
     * the armour-piercing branch, which needs a non-null `source.getWeaponItem()` and a
     * `ServerLevel` — an explosion on a client has neither. What remains is this arithmetic,
     * verified against the bytecode.
     */
    private fun afterArmor(damage: Float, armor: Float, toughness: Float): Float {
        val divisor = 2.0f + toughness / 4.0f
        val effective = Mth.clamp(armor - damage / divisor, armor * 0.2f, 20.0f)

        return damage * (1.0f - effective / 25.0f)
    }

    /**
     * The fraction of rays from [explosionPos] to [box] that arrive unobstructed — vanilla's
     * `getSeenPercent`, with [ghost] and [solid] folded into the ray test.
     *
     * The eight corners are tested first as their own pass. All eight clear means the target is
     * fully exposed and the grid would only confirm it; none clear means fully covered. Both cases
     * are common enough — open ground and a target behind a wall — that the shortcut is worth more
     * than it costs, and when it does not fire the corner results are carried into the grid rather
     * than recomputed.
     */
    private fun seenPercent(
        explosionPos: Vec3,
        box: AABB,
        ghost: List<BlockPos>,
        solid: List<BlockPos>,
        terrainIgnore: Boolean
    ): Float {
        val stepX = 1.0 / ((box.maxX - box.minX) * 2.0 + 1.0)
        val stepY = 1.0 / ((box.maxY - box.minY) * 2.0 + 1.0)
        val stepZ = 1.0 / ((box.maxZ - box.minZ) * 2.0 + 1.0)

        if (stepX < 0.0 || stepY < 0.0 || stepZ < 0.0) {
            return 0.0f
        }

        // Vanilla nudges every sample by half the leftover of the grid on X and Z, which centres
        // the sampling inside the box instead of hugging its minimum face. Dropping it shifted every
        // ray by about a twentieth of a block for a player-sized target.
        val offsetX = (1.0 - floor(1.0 / stepX) * stepX) / 2.0
        val offsetZ = (1.0 - floor(1.0 / stepZ) * stepZ) / 2.0

        var clear = 0
        var total = 0

        // Corner pass.
        for (x in 0..1) {
            for (y in 0..1) {
                for (z in 0..1) {
                    val point = Vec3(
                        Mth.lerp(x.toDouble(), box.minX, box.maxX) + offsetX,
                        Mth.lerp(y.toDouble(), box.minY, box.maxY),
                        Mth.lerp(z.toDouble(), box.minZ, box.maxZ) + offsetZ
                    )
                    if (isClear(explosionPos, point, ghost, solid, terrainIgnore)) {
                        clear++
                    }
                    total++
                }
            }
        }

        if (clear == total) {
            return 1.0f
        }
        if (clear == 0) {
            return 0.0f
        }

        // Full grid, skipping the corners already counted above.
        var a = 0.0
        while (a <= 1.0) {
            var b = 0.0
            while (b <= 1.0) {
                var c = 0.0
                while (c <= 1.0) {
                    if (!isCorner(a, b, c)) {
                        val point = Vec3(
                            Mth.lerp(a, box.minX, box.maxX) + offsetX,
                            Mth.lerp(b, box.minY, box.maxY),
                            Mth.lerp(c, box.minZ, box.maxZ) + offsetZ
                        )
                        if (isClear(explosionPos, point, ghost, solid, terrainIgnore)) {
                            clear++
                        }
                        total++
                    }
                    c += stepZ
                }
                b += stepY
            }
            a += stepX
        }

        return clear.toFloat() / total
    }

    /** Whether a sample sits exactly on one of the eight corners, and was therefore already counted. */
    private fun isCorner(a: Double, b: Double, c: Double): Boolean =
        (a == 0.0 || a == 1.0) && (b == 0.0 || b == 1.0) && (c == 0.0 || c == 1.0)

    /**
     * Whether the ray from [from] to [to] reaches without hitting anything.
     *
     * [ghost] and [solid] are consulted alongside the world, which is the whole point: they describe
     * the world at the moment the crystal will actually go off rather than now.
     *
     * The walk is vanilla's own `clip`, restarted just past every block that is not really there.
     * Sampling the segment at intervals instead would be simpler and wrong — a ray crossing near a
     * block corner can pass through a cell without any sample landing in it, and every such miss
     * reads as exposure the target does not have.
     */
    private fun isClear(
        from: Vec3,
        to: Vec3,
        ghost: List<BlockPos>,
        solid: List<BlockPos>,
        terrainIgnore: Boolean
    ): Boolean {
        // Solids first. They are blocks that do not exist yet, so the world walk below cannot see
        // them, and there are only ever a handful — the base about to go down.
        for (pos in solid) {
            if (Shapes.block().clip(from, to, pos) != null) {
                return false
            }
        }

        var origin = from

        repeat(MAX_CLIP_RESTARTS) {
            val hit = world.clip(
                ClipContext(origin, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
            )

            if (hit.type != HitResult.Type.BLOCK) {
                return true
            }

            if (!isTransparentToBlast(hit.blockPos, ghost, terrainIgnore)) {
                return false
            }

            // Step a hair past the block we are ignoring, or the next clip finds it again.
            val direction = to.subtract(origin)
            if (direction.lengthSqr() < RESTART_EPSILON * RESTART_EPSILON) {
                return true
            }
            origin = hit.location.add(direction.normalize().scale(RESTART_EPSILON))
        }

        return false
    }

    /**
     * Whether a block in the way should be treated as already gone.
     *
     * [ghost] is the caller's own list — what it is about to mine or blow up. `terrainIgnore` is the
     * broader claim that anything the blast itself would destroy is not cover, which is true of the
     * damage the crystal deals but only for one explosion; it is a setting rather than a rule
     * because assuming it wrongly turns a wall into an opening.
     *
     * Glowstone is pinned to indestructible whatever the setting says. It is what an anchor is
     * fuelled with, so it is routinely sitting in the blast, and counting it as cleared would
     * over-estimate every hit near one.
     */
    private fun isTransparentToBlast(
        pos: BlockPos,
        ghost: List<BlockPos>,
        terrainIgnore: Boolean
    ): Boolean {
        if (pos in ghost) {
            return true
        }

        if (!terrainIgnore) {
            return false
        }

        val block = world.getBlockState(pos).block
        if (block == Blocks.GLOWSTONE) {
            return false
        }

        return block.explosionResistance < INDESTRUCTIBLE_RESISTANCE
    }

}
