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
package net.ccbluex.liquidbounce.features.module.modules.combat.killaura

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.RestrictedSingleUseAction
import net.minecraft.world.entity.Entity

object KillAuraRotationsValueGroup : RotationsValueGroup(ModuleKillAura, combatSpecific = true) {

    val rotationTiming by enumChoice("RotationTiming", KillAuraRotationTiming.NORMAL)
    val aimThroughWalls by boolean("ThroughWalls", false)

    /**
     * Gate is open only on ticks where the clicker plans to click within the next tick. That
     * way the rotation target is set for a single tick (the AngleSmooth at 180/180 lands the
     * snap, anything slower takes a bit longer at the user's choice), then we stop feeding the
     * RotationManager — combined with the forced [SNAP_TICKS_UNTIL_RESET] this releases the
     * aim immediately so the cheek is "rotate only on hit" rather than "always aimed".
     */
    fun snapGateOpen(): Boolean = ModuleKillAura.clicker.willClickAt(1)

    private const val SNAP_TICKS_UNTIL_RESET = 1

    override fun toRotationTarget(
        rotation: Rotation,
        entity: Entity?,
        considerInventory: Boolean,
        whenReached: RestrictedSingleUseAction?
    ): RotationTarget {
        val base = super.toRotationTarget(rotation, entity, considerInventory, whenReached)
        if (rotationTiming != KillAuraRotationTiming.SNAP) {
            return base
        }

        // Force a 1-tick reset window so the rotation actually releases between hits.
        return RotationTarget(
            base.rotation,
            base.entity,
            base.processors,
            SNAP_TICKS_UNTIL_RESET,
            base.resetThreshold,
            base.considerInventory,
            base.movementCorrection,
            base.whenReached
        )
    }

    enum class KillAuraRotationTiming(override val tag: String) : Tagged {
        NORMAL("Normal"),
        SNAP("Snap"),
        ON_TICK("OnTick")
    }

}
