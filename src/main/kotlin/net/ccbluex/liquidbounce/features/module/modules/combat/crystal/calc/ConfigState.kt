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
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player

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
    /**
     * Entities considered for damage — both the ones we want to hurt and the ones we must not.
     *
     * Snapshotted as a list rather than queried from the world because the world is not safe to walk
     * from a worker thread.
     */
    val entities: List<Entity>,

    /** Who the calculation is trying to kill. */
    val target: Player,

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
    val antiPortal: Boolean,
    val antiQuiver: Boolean,

    /** How far friends are protected from our own crystals. */
    val friendProtection: FriendProtection
) {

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
