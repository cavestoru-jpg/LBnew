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

import net.minecraft.core.BlockPos
import net.minecraft.world.entity.boss.enderdragon.EndCrystal

/**
 * What a crystal at some point is worth (`su.catlean.kn`).
 *
 * Four numbers rather than one, because "best" is not a single quantity: a position that deals more
 * damage is not better if it also kills us, and one that deals less is better if it finishes them.
 */
class DamageData(
    /** Damage the target would take. */
    val targetDamage: Float,

    /** Damage we would take. */
    val selfDamage: Float,

    /**
     * The self-damage cap was exceeded and the position is allowed anyway.
     *
     * Set only when all three of the original's conditions hold: `OverrideSelfDamage` is on, the hit
     * would kill, and we would survive it. It is carried rather than recomputed because the later
     * ranking has to know the difference between a position that respects the cap and one that was
     * let through in spite of it.
     */
    val selfDamageOverridden: Boolean,

    /** The target's health and absorption would both be gone. */
    val lethal: Boolean
)

/**
 * The outcome of one calculation (`su.catlean.wv`): what to do, and what it is worth.
 *
 * [target] is deliberately loose — a [BlockPos] when the answer is "place here", an [EndCrystal] when
 * it is "blow that up". The two are ranked against each other by the same damage numbers, so they
 * have to be able to come back through the same channel.
 */
class CalcResult(
    val target: Any?,
    val damageData: DamageData
) {

    val placePos: BlockPos?
        get() = target as? BlockPos

    val breakTarget: EndCrystal?
        get() = target as? EndCrystal

}
