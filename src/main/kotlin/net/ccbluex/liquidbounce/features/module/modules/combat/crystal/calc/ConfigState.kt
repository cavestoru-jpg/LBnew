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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.minecraft.core.BlockPos
import net.minecraft.world.Difficulty
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * Everything the crystal calculation is allowed to see, frozen at the moment the calculation was
 * ordered (`su.catlean.gr`).
 *
 * This is what makes `AsyncCalc` possible, and it is the reason the type exists at all rather than
 * the calculation just reading the settings. A calculation running off the main thread cannot ask a
 * setting for its value, cannot walk the entity list and cannot trust a target reference to still be
 * alive — so all of it is copied here on the game thread first, once, and the worker only ever reads
 * this object.
 *
 * The field names come from the original's getters, which survived deobfuscation intact. The
 * declaration ORDER does not: in the source these are positional constructor arguments whose order
 * the decompiler scrambled, and order carries no behaviour, so they are named here instead.
 *
 * ### Accessor map
 *
 * Recorded because it cost real work to derive and everything that reads a config state in the
 * original — `CrystalCalc`, `k5`, `AutoCrystal` — does so through these one-letter accessors, which
 * are otherwise unreadable. It was recovered by composing three facts, none of them a guess:
 * `ConfigState`'s constructor maps parameters to fields, its getters map fields to accessors, and
 * `AutoCrystal.java:3000-3208` passes the settings positionally. The `se`-typed slot lands exactly
 * on `friendProtection`, which pins the alignment of everything around it.
 *
 * ```
 * b() entities            r() target             P() placeRange        g() explodeRange
 * t() maxSelfDamage       a() minDamage          d() oldVer            h() armorScale
 * H() facePlaceHp         m() overrideSelfDamage q() efficiencyFactor  l() rayTrace
 * I() friendProtection    F() removeFire         v() terrainIgnore     V() lethalMultiplier
 * s() minimizeSelfDamage  U() maxDamageReduction K() calcShields       O() removeLava
 * X() grimBreakRange      p() explodeEChestFarm  S() antiPortal        L() antiQuiver
 * w() overrideMinDamage
 * ```
 *
 * One trap it exposes: `Settings.boolSetting` in the deobfuscated source is NOT only the boolean
 * factory — several int settings are registered through it too, `lethalMultiplier` and `placeDelay`
 * among them. The field type in this class is the reliable signal, not the factory name.
 */
class ConfigState(
    /** Who the calculation is trying to kill, frozen. */
    val target: EntityState,

    /** Us, frozen the same way. */
    val self: EntityState,

    /** Difficulty scales the raw explosion damage before anything else does. */
    val difficulty: Difficulty,

    /**
     * The eye position the whole calculation reasons from.
     *
     * Snapshotted rather than read live for the same reason as everything else here, and one more:
     * off the game thread the player keeps moving while the scan runs, so a reach test at the start
     * and a rotation at the end would be measured from different places.
     */
    val eye: Vec3,

    /**
     * Bounding boxes of entities that stop a crystal being placed, collected on the game thread.
     *
     * The entity list is the one thing a worker must not touch: block reads off-thread are merely
     * risky, but iterating a live entity list while the game mutates it throws. Boxes are enough for
     * the only question the scan asks of them.
     */
    val blockingBoxes: List<AABB>,

    /**
     * Blocks that are being broken and will be gone by the time the crystal goes off.
     *
     * Without this the calculation is a step behind reality: it credits the target with cover that
     * is already being mined away, and passes up the position that opens up the instant it drops.
     */
    val ghostBlocks: List<BlockPos>,

    /**
     * Where the target is expected to BE when the crystal goes off, not where it is now.
     *
     * A crystal placed this tick explodes on a later one, and over that gap a sprinting player moves
     * about a third of a block per tick. Aiming the calculation at where they were is how an aura
     * lands full-damage hits on empty air behind a moving target.
     */
    val predictedTargetPos: Vec3,

    /**
     * Where WE are expected to be when the crystal is broken.
     *
     * The break happens a tick or more after the placement is decided, and reach is measured from
     * us. Judging it from where we stand now proposes crystals that have drifted out of reach by the
     * time there is one to hit.
     */
    val predictedSelfPos: Vec3,

    /**
     * Boxes of players we must not hurt, already filtered to friends on the game thread.
     *
     * Kept as boxes for the same reason as [blockingBoxes] — a worker cannot walk the entity list —
     * and paired with their remaining health so [FriendProtection.ONLY_LETHAL] can tell a scratch
     * from a kill.
     */
    val friendBoxes: List<FriendInfo>,

    /**
     * Whether to credit the target with fully enchanted armour.
     *
     * We cannot read another player's enchantments, so this is which way to be wrong: high
     * under-estimates the damage and passes up hits that would land, low over-estimates and wastes
     * crystals.
     */
    val assumeBestArmor: Boolean,

    val placeRange: Float,
    val explodeRange: Float,

    val minDamage: Float,
    val maxSelfDamage: Float,

    /** Damage below which a hit is not worth the crystal, expressed against our own health. */
    val overrideMinDamage: Boolean,
    val overrideSelfDamage: Boolean,

    /**
     * How much of the target's armour to believe.
     *
     * Armour durability is not visible to us, so a damage figure computed from what they are wearing
     * is an upper bound on their protection and therefore a lower bound on the damage. Scaling it
     * down trades a slightly optimistic damage estimate for not passing up hits that would land.
     */
    val armorScale: Float,

    /** Whether any piece the target wears is below [armorScale] percent durability. */
    val armorAboutToBreak: Boolean,

    /** Health at or below which the target is face-placed regardless of self damage. */
    val facePlaceHp: Float,

    /** Weight given to damage-per-self-damage when ranking positions. */
    val efficiencyFactor: Float,

    /**
     * Multiplier applied to the damage when asking "would this kill?".
     *
     * Above 1 the calculation demands that much MORE than the target's remaining health before it
     * calls a position lethal, which is how it stops betting on a hit that a heal, a shield or a
     * regeneration tick would survive. Registered as an int over 1..3.
     */
    val lethalMultiplier: Int,

    val minimizeSelfDamage: Boolean,
    val maxDamageReduction: Float,

    /** Place against 1.12 rules: a crystal needs bedrock or obsidian and two free blocks above. */
    val oldVer: Boolean,

    /** Require the placement to be reachable by a real ray, not just within distance. */
    val rayTrace: Boolean,

    /** Treat fire in the target cell as removable rather than as an obstacle. */
    val removeFire: Boolean,
    val removeLava: Boolean,

    /** Ignore blocks the explosion would destroy when working out line of sight. */
    val terrainIgnore: Boolean,

    /** Count a shield the target may raise into the damage estimate. */
    val calcShields: Boolean,

    /** Grim measures break range from a different origin; this matches it. */
    val grimBreakRange: Boolean,

    val explodeEChestFarm: Boolean,

    /**
     * Obsidian lying on the ground nearby — the signature of somebody breaking ender chests.
     *
     * Resolved here rather than in the scan because it is one answer for the whole tick and it needs
     * the entity list, which a worker thread must not touch.
     */
    val droppedObsidian: Boolean,

    /** An arrow younger than five ticks near the target: they are shooting, not standing. */
    val freshArrowNearTarget: Boolean,
    val antiPortal: Boolean,
    val antiQuiver: Boolean,

    /** How far friends are protected from our own crystals. */
    val friendProtection: FriendProtection
) {

    /** A friend and what it would take to kill them. */
    class FriendInfo(val position: Vec3, val health: Float)

    /**
     * Everything the calculation needs to know about somebody, copied on the game thread.
     *
     * Not a reference to the entity, and that is the entire point. A worker thread reading a live
     * `LivingEntity` — its attributes, effects or equipment — races the game thread that is ticking
     * it, and the attribute map is backed by a set whose iterator dereferences a field the other
     * thread is replacing. That crashes the client outright, in `refreshDirtyAttributes`, with a
     * stack trace naming whatever entity happened to be ticking.
     *
     * So nothing here is lazy and nothing here is a handle. Reading a field of this object cannot
     * touch the game.
     */
    class EntityState(
        val box: AABB,
        val position: Vec3,
        val health: Float,
        val absorption: Float,
        val armorValue: Float,
        val armorToughness: Float,

        /** Amplifier of the resistance effect, or null when there is none. */
        val resistanceAmplifier: Int?,

        /** Blast protection doubled plus ordinary protection, already summed over the armour. */
        val protectionPoints: Float,
        val creative: Boolean,
        val usingItem: Boolean,
        val holdingShield: Boolean,
        val holdingBow: Boolean,
        val lookAngle: Vec3
    ) {
        val effectiveHealth: Float
            get() = health + absorption
    }

    /** How much a friend standing in the blast is allowed to be hurt. */
    enum class FriendProtection(override val tag: String) : Tagged {
        /** Friends are not considered at all. */
        NONE("None"),

        /** A position that would KILL a friend is rejected; hurting one is allowed. The default. */
        ONLY_LETHAL("OnlyLethal"),

        /** A position that would hurt a friend at all is rejected. */
        FULL("Full")
    }

}
