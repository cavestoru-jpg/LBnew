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

package net.ccbluex.liquidbounce.features.module.modules.combat.spearelytratarget

import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySelector
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.KineticWeapon
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/**
 * Everything the module needs to know about how a spear actually kills, read off the item rather
 * than hardcoded — every spear tier and any future kinetic weapon carries its own numbers.
 *
 * ## The vanilla mechanic
 *
 * A spear is a *use* item, not an attack item: right-click starts a charge
 * ([net.minecraft.world.item.ItemUseAnimation] `SPEAR`). While the item is being used,
 * `ItemStack.onUseTick` calls `KineticWeapon.damageEntities` **every tick, server-side only**, and
 * that is the one and only thing that deals the damage. It lands when all of the following hold:
 *
 * - `usedTicks >= delayTicks` — the windup has passed;
 * - `usedTicks <= damageConditions.maxDurationTicks` — the window has not closed;
 * - a raycast **along the look direction**, bounded by the item's `AttackRange` and stopped by
 *   terrain, hits the entity. That range has a **minimum** as well as a maximum (2.0 and 4.5 for a
 *   vanilla spear), so a target closer than [minReach] cannot be hit at all;
 * - own speed and speed relative to the target clear `minSpeed` / `minRelativeSpeed`, thresholds
 *   that are scaled by how well the look direction agrees with the direction of travel;
 * - the target was not stabbed within the last [contactCooldownTicks] ticks.
 *
 * Nothing here can be forced from the client — the client's whole job is to arrive fast, pointed
 * the right way, at the right distance, already charged. Hence [ticksUntilStrikeBand]: the charge
 * has to start [delayTicks] *before* the target enters the band, not when it is already there.
 */
@Suppress("TooManyFunctions")
internal object SpearKinetics {

    /**
     * The kinetic profile of one spear, resolved against the player holding it.
     */
    class Profile(
        val slot: HotbarItemSlot,
        val delayTicks: Int,
        val windowTicks: Int,
        val contactCooldownTicks: Int,
        val minSpeed: Double,
        val minRelativeSpeed: Double,
        val minReach: Double,
        val maxReach: Double,
    ) {
        /**
         * Total ticks a charge stays lethal, counted from the moment the use starts.
         */
        val lethalUntilTick: Int get() = delayTicks + windowTicks
    }

    /**
     * The best spear in the hotbar, or `null` if there is none. Selected on the kinetic component
     * rather than the item tag, because that component is exactly what the server tests.
     */
    fun findSpearSlot(): HotbarItemSlot? =
        Slots.Hotbar.findSlot { stack -> stack.has(DataComponents.KINETIC_WEAPON) }

    fun profileFor(slot: HotbarItemSlot): Profile? {
        val stack = slot.itemStack
        val weapon = stack.get(DataComponents.KINETIC_WEAPON) ?: return null
        val damage = weapon.damageConditions().orElse(null) ?: return null
        val range = player.getAttackRangeWith(stack)

        return Profile(
            slot = slot,
            delayTicks = weapon.delayTicks(),
            windowTicks = damage.maxDurationTicks(),
            contactCooldownTicks = weapon.contactCooldownTicks(),
            minSpeed = damage.minSpeed().toDouble(),
            minRelativeSpeed = damage.minRelativeSpeed().toDouble(),
            minReach = range.effectiveMinRange(player).toDouble(),
            maxReach = range.effectiveMaxRange(player).toDouble(),
        )
    }

    fun isKinetic(stack: ItemStack): Boolean = stack.has(DataComponents.KINETIC_WEAPON)

    /**
     * The same motion vector the server uses for its speed gates — taken from vanilla rather than
     * from `deltaMovement` so the client's estimate cannot drift from the check it is predicting.
     */
    fun motionOf(entity: Entity): Vec3 = KineticWeapon.getMotion(entity)

    fun ownSpeed(): Double = motionOf(player).length()

    /**
     * Speed at which the gap to [target] is shrinking. This is the projection of relative motion
     * onto the line of approach, which is both what decides when contact happens and a conservative
     * stand-in for the server's relative-speed gate (it can only under-estimate, never over).
     */
    fun closingSpeed(target: LivingEntity): Double {
        val toTarget = target.position().subtract(player.position())
        if (toTarget.lengthSqr() < 1.0E-6) {
            return 0.0
        }

        return motionOf(player).subtract(motionOf(target)).dot(toTarget.normalize())
    }

    fun gapTo(target: LivingEntity): Double = player.position().distanceTo(target.position())

    /**
     * Ticks until the target enters the band where a stab can connect, or `null` when we are not
     * closing at all and it never will at this rate.
     *
     * Returns 0 once already inside the band. Deliberately measured against [Profile.maxReach]: the
     * charge must be live at the moment the band is *entered*, and at elytra speed the whole band
     * is crossed in a tick or two.
     */
    fun ticksUntilStrikeBand(target: LivingEntity, profile: Profile): Int? {
        val gap = gapTo(target) - profile.maxReach
        if (gap <= 0.0) {
            return 0
        }

        val closing = closingSpeed(target)
        if (closing <= 1.0E-3) {
            return null
        }

        return ceil(gap / closing).toInt()
    }

    /**
     * Whether we are carrying enough speed for the hit to register at all. Charging below this is
     * wasted — the pass will connect geometrically and still deal nothing.
     */
    fun hasStrikeSpeed(target: LivingEntity, profile: Profile): Boolean =
        ownSpeed() >= profile.minSpeed && closingSpeed(target) >= profile.minRelativeSpeed

    /**
     * Whether the target sits in the shaft's reach band right now.
     *
     * The weapon is modelled as a segment running from [Profile.minReach] to [Profile.maxReach]
     * ahead of the eye — the spear itself, held out in front. Only what that segment passes through
     * is pierced. Beyond the far end it is out of reach, and **inside the near end the segment
     * starts past the target entirely**, so a point-blank ram deals nothing at all. On a wing the
     * whole band is crossed in one or two ticks, which is why the charge has to be live before the
     * far edge is reached rather than when contact looks imminent.
     */
    fun isInStrikeBand(target: LivingEntity, profile: Profile): Boolean {
        val gap = gapTo(target)
        return gap >= profile.minReach && gap <= profile.maxReach
    }

    /**
     * True once we are past the near edge — the target can no longer be pierced this pass no matter
     * what we do, because the shaft now starts behind it.
     */
    fun isInsideDeadZone(target: LivingEntity, profile: Profile): Boolean =
        gapTo(target) < profile.minReach

    /**
     * The entity the tip would actually pierce this instant, resolved with vanilla's own raycast so
     * it agrees with the server's decision exactly rather than approximating it.
     *
     * Caveat worth knowing: this reads the player's **real** look direction. Under
     * [net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection.CHANGE_LOOK] that is our
     * aim and the answer is exact; under a silent correction the real look lags the aim, so treat a
     * negative as "not confirmed" rather than "will miss".
     */
    fun pierceTarget(profile: Profile, tickDelta: Float = 0f): LivingEntity? {
        val range = player.getAttackRangeWith(profile.slot.itemStack)
        val hit = range.getClosesetHit(player, tickDelta, EntitySelector.CAN_BE_PICKED) as? EntityHitResult
            ?: return null

        if (!range.isInRange(player, hit.location)) {
            return null
        }

        return hit.entity as? LivingEntity
    }
}
