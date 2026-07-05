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

    /** Single tick the override is held past the aim phase so the click goes out on target. */
    private const val TICKED_STRIKE_TICKS = 1

    // --- TICKED timing mode ------------------------------------------------------------------
    //
    // A discrete, predictable rotate → strike → release cycle measured in ticks. [aimTicks] is
    // how many ticks the AngleSmooth gets to home onto the target before the hit lands; the
    // override is then held for one more tick so the click actually goes out *on* the target
    // rotation, and on the tick after that the override expires and RotationManager snaps the
    // crosshair straight back to the player's real (cursor) rotation.
    //
    // With the minimum [aimTicks] of 1 the cycle is exactly three ticks:
    //   tick C      — aim tick (AngleSmooth moves toward the target)
    //   tick C + 1  — strike tick (override still live → the click goes out on target)
    //   tick C + 2  — release tick (override expired → instant snap back to the cursor)
    // Larger [aimTicks] just extend the homing phase by that many ticks before the same
    // strike + release. The click is gated to land `aimTicks` ticks ahead, and the override is
    // forced to live exactly `aimTicks + 1` ticks so it covers the aim phase plus the strike
    // tick and nothing more.

    /**
     * How many ticks the AngleSmooth has to home onto the target before the click fires.
     * Minimum 1 → a 3-tick cycle (1 aim + 1 strike + 1 instant release to cursor).
     */
    private val aimTicks by int("AimTicks", 1, 1..20, "ticks")

    /**
     * HvH option: when on, the cycle is gated on **weapon cooldown readiness** instead of the
     * click scheduler's CPS plan.
     *
     * The CPS scheduler (Stabilized/Spamming/etc.) decides tick-by-tick whether a click is
     * "scheduled", and that decision lags behind the weapon's actual attack-speed cooldown: the
     * sword may be ready while the scheduler hasn't planned a click, so the override is never set
     * and the hit is delayed by however long the pattern takes to catch up. For HvH that delay is
     * unacceptable — you want to hit the very tick the weapon is ready.
     *
     * With Instant on, the gate asks the weapon's [net.ccbluex.liquidbounce.utils.clicking.ItemCooldown]
     * whether it will be ready in [aimTicks] ticks (it extrapolates `attackStrengthTicker` forward,
     * so it predicts readiness just like the cooldown-gated click path does). As soon as the weapon
     * will be ready, the rotate → strike → release cycle starts and the hit fires on the strike
     * tick with zero CPS lag. The strike tick itself is already enforced by [isEnforcedClick]
     * (cooldown-ready forces a click), so the whole cycle runs at full attack speed.
     */
    private val instant by boolean("Instant", true)

    /**
     * Gate is open only while a hit is coming up exactly [aimTicks] ticks ahead — giving the
     * AngleSmooth exactly [aimTicks] homing ticks before the strike tick.
     *
     * With [instant] the gate is driven by weapon cooldown readiness (HvH — no CPS lag); without
     * it, by the click scheduler's CPS plan (legit — humanized click cadence).
     */
    fun tickedGateOpen(): Boolean = if (instant) {
        ModuleKillAura.clicker.itemCooldown?.isCooldownPassed(aimTicks) != false
    } else {
        ModuleKillAura.clicker.willClickAt(aimTicks)
    }

    override fun toRotationTarget(
        rotation: Rotation,
        entity: Entity?,
        considerInventory: Boolean,
        whenReached: RestrictedSingleUseAction?
    ): RotationTarget {
        val base = super.toRotationTarget(rotation, entity, considerInventory, whenReached)

        return when (rotationTiming) {
            KillAuraRotationTiming.SNAP -> RotationTarget(
                base.rotation,
                base.entity,
                base.processors,
                // Force a 1-tick reset window so the rotation actually releases between hits.
                SNAP_TICKS_UNTIL_RESET,
                base.resetThreshold,
                base.considerInventory,
                base.movementCorrection,
                base.whenReached
            )
            KillAuraRotationTiming.TICKED -> RotationTarget(
                base.rotation,
                base.entity,
                base.processors,
                // Cover the [aimTicks] homing phase plus the one strike tick, then expire so the
                // next tick is an instant release back to the cursor rotation.
                aimTicks + TICKED_STRIKE_TICKS,
                base.resetThreshold,
                base.considerInventory,
                base.movementCorrection,
                base.whenReached
            )
            else -> base
        }
    }

    enum class KillAuraRotationTiming(override val tag: String) : Tagged {
        NORMAL("Normal"),
        SNAP("Snap"),
        ON_TICK("OnTick"),
        TICKED("Ticked")
    }

}
