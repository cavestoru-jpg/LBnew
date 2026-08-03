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
package net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal

import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.FacePlace
import net.ccbluex.liquidbounce.utils.entity.armorItems
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import kotlin.math.acos
import kotlin.math.min

// ── Damage model (OpenMio Class_1029 / Class_0247 ports) ─────────────────

internal fun ModuleAutoCrystal.totalHealth(entity: Player): Float = entity.health + entity.absorptionAmount

internal fun ModuleAutoCrystal.holdsTotem(p: Player): Boolean =
    p.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || p.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)

/** Durability percentage of the target's worst armor piece (OpenMio PlayerUtil.method_2). */
internal fun ModuleAutoCrystal.lowestArmorPercent(p: Player): Float {
    var lowest = 100.0f
    for (stack in p.armorItems) {
        if (stack.isEmpty || stack.maxDamage <= 0) continue
        val percent = (stack.maxDamage - stack.damageValue) * 100.0f / stack.maxDamage
        if (percent < lowest) {
            lowest = percent
        }
    }
    return lowest
}

/**
 * Min-damage gate for [target] (OpenMio Class_1029.method_34): FacePlace lowers it to 0.6
 * against weak targets; it never exceeds the target's remaining health.
 */
internal fun ModuleAutoCrystal.minDamageGate(target: Player): Float {
    if (FacePlace.enabled &&
        (totalHealth(target) <= FacePlace.health || lowestArmorPercent(target) <= FacePlace.armor)
    ) {
        return 0.6f
    }
    return min(minDamage, totalHealth(target))
}

/**
 * Full rejection rule for one candidate (OpenMio Class_1029.method_2):
 *
 * - AntiSuicide: reject anything that would pop or kill us — unless it kills the target
 *   AND we hold a totem, because then we survive the trade (OpenMio POP/KILL logic).
 * - A candidate that pops or kills the target is always allowed past this point.
 * - DamageRatio (place only): reject unfavorable trades.
 * - Otherwise: reject below the min-damage gate or above the self-damage limit.
 *
 * @return true when the candidate must be rejected.
 */
internal fun ModuleAutoCrystal.rejectsByDamage(target: Player, selfDamage: Float, targetDamage: Float, isPlace: Boolean): Boolean {
    val lethalToTarget = targetDamage >= totalHealth(target)

    if (antiSuicide && selfDamage >= totalHealth(player) && !(lethalToTarget && holdsTotem(player))) {
        return true
    }
    if (lethalToTarget) {
        return false
    }
    if (isPlace && damageRatio > 0.0f && selfDamage > 0.0f && targetDamage / selfDamage < damageRatio) {
        return true
    }
    return targetDamage < minDamageGate(target) || selfDamage > maxSelfDamage
}

/** OpenMio AntiFriend: never place or break something that would pop or kill a friend. */
internal fun ModuleAutoCrystal.friendWouldDie(crystalPos: Vec3): Boolean {
    if (!antiFriend) return false

    for (p in world.players()) {
        if (p === player || !FriendManager.isFriend(p) || p.isDeadOrDying) continue
        if (calculateDamage(crystalPos, p) >= totalHealth(p)) return true
    }
    return false
}

/**
 * Vanilla-accurate end-crystal damage (exposure raycast + armor/resistance/protection and the
 * LIVE shield state) via LiquidBounce's [getDamageFromExplosion]. Crystal explosion power is 6.
 */
internal fun ModuleAutoCrystal.calculateDamage(crystalPos: Vec3, target: Player): Float =
    target.getDamageFromExplosion(crystalPos, power = 6f)

/**
 * Place-time damage: like [calculateDamage], but a target merely CARRYING a shield is scored
 * as if it were already blocking toward the crystal (see [ModuleAutoCrystal.assumeShield]).
 * The live-state model alone always loses the race — the shield rises between our place and
 * the pop — so frontal-arc candidates are zeroed up front and the scan flanks instead.
 */
internal fun ModuleAutoCrystal.calculatePlaceDamage(crystalPos: Vec3, target: Player): Float {
    val damage = calculateDamage(crystalPos, target)
    if (!assumeShield || damage <= 0.0f) return damage
    // Already raised: the live model inside calculateDamage has handled it.
    if (target.isBlocking) return damage
    if (!carriesShield(target)) return damage

    return if (withinBlockingArc(target, crystalPos)) 0.0f else damage
}

private fun carriesShield(target: Player): Boolean =
    target.offhandItem.has(DataComponents.BLOCKS_ATTACKS) ||
        target.mainHandItem.has(DataComponents.BLOCKS_ATTACKS)

/**
 * Vanilla's shield arc: the front hemisphere around the head yaw (horizontal angle to the
 * damage source within 90 degrees of the view vector).
 */
private fun withinBlockingArc(target: Player, source: Vec3): Boolean {
    val toSource = source.subtract(target.position())
    val flat = Vec3(toSource.x, 0.0, toSource.z)
    if (flat.lengthSqr() < 1.0E-6) return true

    val view = target.calculateViewVector(0.0f, target.yHeadRot)
    val angle = acos(flat.normalize().dot(view).coerceIn(-1.0, 1.0))
    return angle <= HALF_PI
}

private const val HALF_PI = Math.PI / 2.0
