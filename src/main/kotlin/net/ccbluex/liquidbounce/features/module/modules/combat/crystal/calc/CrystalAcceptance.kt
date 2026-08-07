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

/**
 * Whether a position is worth using, given what it would do to them and to us (`su.catlean.k5`).
 *
 * Three separate questions, each with its own escape hatch, and the escape hatches are the
 * interesting part — a crystal aura that only ever obeys its thresholds passes up the hit that ends
 * the fight. Each override is narrow and each is a setting:
 *
 * - [isSelfDamageOverridden] — over the self-damage cap, allowed because it kills and we live.
 * - [acceptsDamage] — under the minimum damage, allowed because it kills.
 * - [isEfficient] — the ordinary damage-for-damage trade, skipped entirely for the above.
 */
object CrystalAcceptance : MinecraftShortcuts {

    /** Damage below which a hit is never worth a crystal, whatever else is true. */
    private const val NEGLIGIBLE_DAMAGE = 0.6f

    /**
     * A lethal hit under this much damage is only taken when we are already committed to the fight.
     *
     * The reasoning is that a kill predicted off two or three points of damage rests entirely on the
     * target's health being what we last saw, and at melee range we have far better information
     * about that than at distance.
     */
    private const val CONFIDENT_LETHAL_DAMAGE = 4.0f

    /**
     * The self-damage cap is exceeded but the position is taken anyway (`k5.Y`).
     *
     * All three conditions have to hold, and the first is the one that is easy to miss: this only
     * ever fires when the cap has ACTUALLY been exceeded. Below the cap there is nothing to override
     * and the ordinary path handles it.
     */
    fun isSelfDamageOverridden(
        targetDamage: Float,
        selfDamage: Float,
        config: ConfigState
    ): Boolean {
        if (!config.overrideSelfDamage) {
            return false
        }

        if (selfDamage <= config.maxSelfDamage) {
            return false
        }

        val targetHp = config.target.health + config.target.absorptionAmount
        if (targetDamage * config.lethalMultiplier <= targetHp) {
            return false
        }

        // Trading our own life for theirs is not a trade. Absorption counts on both sides.
        val ownHp = player.health + player.absorptionAmount
        return selfDamage < ownHp
    }

    /**
     * Whether the damage clears the minimum (`k5.z`, plus its caller's fallback).
     *
     * The plain answer is the minimum-damage setting. The override lets a smaller hit through when
     * it finishes the target — subject to [CONFIDENT_LETHAL_DAMAGE], which keeps the aura from
     * spending crystals on a kill it only believes in because its health reading is stale.
     *
     * NOT PORTED YET: the original has a further branch that treats a target as softer when their
     * armour durability has fallen below `ArmorPercent`. Its accept/reject direction could not be
     * read — the expression it turns on multiplies by the obfuscator's own class key, which the
     * deobfuscator left unresolved. Leaving it out only ever makes this stricter, so it costs hits
     * rather than causing wrong ones.
     */
    fun acceptsDamage(targetDamage: Float, config: ConfigState, engagedInMelee: Boolean): Boolean {
        if (targetDamage >= config.minDamage) {
            return true
        }

        if (targetDamage < NEGLIGIBLE_DAMAGE || !config.overrideMinDamage) {
            return false
        }

        val targetHp = config.target.health + config.target.absorptionAmount
        if (targetDamage * config.lethalMultiplier <= targetHp) {
            return false
        }

        return targetDamage > CONFIDENT_LETHAL_DAMAGE || engagedInMelee
    }

    /**
     * The ordinary trade (`k5.x`): how much damage we get per point we take.
     *
     * Short-circuits to accepted when the self-damage override already fired, because that decision
     * was made on stronger grounds — the hit kills — and re-testing it against a ratio would throw
     * the kill away.
     */
    fun isEfficient(
        targetDamage: Float,
        selfDamage: Float,
        selfDamageOverridden: Boolean,
        config: ConfigState
    ): Boolean {
        if (selfDamageOverridden) {
            return true
        }

        // No self damage at all is a free hit, and dividing by it would not be.
        if (selfDamage <= 0.0f) {
            return true
        }

        return targetDamage / selfDamage >= config.efficiencyFactor
    }

}
