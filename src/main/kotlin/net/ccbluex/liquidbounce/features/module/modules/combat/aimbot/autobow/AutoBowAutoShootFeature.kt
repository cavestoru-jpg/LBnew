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

package net.ccbluex.liquidbounce.features.module.modules.combat.aimbot.autobow

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeybindIsPressedEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.combat.aimbot.ModuleAutoBow
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.projectiles.ArrowBallistics
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.rotation
import net.ccbluex.liquidbounce.utils.entity.useItem
import net.ccbluex.liquidbounce.utils.entity.usingItemOrNull
import net.ccbluex.liquidbounce.utils.math.geometry.Line
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TridentItem
import kotlin.math.ceil
import kotlin.math.max

/**
 * Releases the drawn bow (throws the trident, fires the charged crossbow) once it is charged and,
 * with [AutoBowAimbotFeature] on, once the rotation that will carry the shot actually hits.
 *
 * Runs on [GameTickEvent] at default priority — after RotationManager's FIRST_PRIORITY handler has
 * run the aimbot and `update()` — and releases the bow by reporting the use key unpressed to
 * `handleKeybinds`. That release leaves BEFORE this tick's movement packet, so the rotation that
 * steers it is [RotationManager.serverRotation], the one already on the wire. A crossbow fires
 * from a use packet that carries [RotationManager.currentRotation] instead.
 */
object AutoBowAutoShootFeature : ToggleableValueGroup(ModuleAutoBow, "AutoShoot", true) {

    private val charged by int("Charged", 15, 3..20, suffix = "ticks")

    private val chargedRandom by floatRange(
        "ChargedRandom",
        0.0F..0.0F,
        -10.0F..10.0F,
        suffix = "ticks"
    )
    private val delayBetweenShots by float("DelayBetweenShots", 0.0F, 0.0F..5.0F, suffix = "s")

    // Declared before AimCheck, whose change hook toggles its visibility.
    private val aimThresholdValue = float("AimThreshold", 1.5F, 0.1F..4.0F, suffix = "°")
    private val aimThreshold by aimThresholdValue

    /**
     * What makes the aim good enough to release while the aimbot has a target.
     */
    private val aimCheck by enumChoice("AimCheck", AimCheck.HIT)
        .onChanged { syncAimThresholdVisibility(it) }

    /**
     * Holds a bow shot until it also hits with one tick more or less of charge. The server counts
     * the draw with its own ticks, so jitter can shift the charge by one, and below full power
     * that moves the arrow by about a metre at 30 blocks. From 21 ticks on the power is saturated
     * and this never holds. Needs the aimbot and [AimCheck.HIT].
     */
    val safeCharge by boolean("SafeCharge", true)

    private val requiresHypotheticalHit by boolean("RequiresHypotheticalHit", false)
    private val usePrechargedCrossbow by boolean("UsePrechargedCrossbow", false)

    init {
        syncAimThresholdVisibility(aimCheck)
    }

    private fun syncAimThresholdVisibility(current: AimCheck) =
        aimThresholdValue.notAnOption(current != AimCheck.ANGLE)

    private var currentChargeRandom: Int? = null

    private fun updateChargeRandom() {
        val lenHalf = (chargedRandom.endInclusive - chargedRandom.start) / 2.0F
        val mid = chargedRandom.start + lenHalf

        currentChargeRandom =
            (mid + ModuleAutoBow.random.nextGaussian() * lenHalf).toInt()
                .coerceIn(chargedRandom.start.toInt(), chargedRandom.endInclusive.toInt())
    }

    private fun getChargedRandom(): Int {
        if (currentChargeRandom == null) {
            updateChargeRandom()
        }

        return currentChargeRandom!!
    }

    private var forceUncharged = false

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        forceUncharged = false

        if (ticksUntilGatesOpen() != 0) {
            return@handler
        }

        val stack = usingItemStack()

        if (requiresHypotheticalHit) {
            val hypotheticalHit = getHypotheticalHit(stack)

            if (hypotheticalHit == null || !hypotheticalHit.shouldBeAttacked()) {
                return@handler
            }
        } else if (AutoBowAimbotFeature.enabled) {
            val target = AutoBowAimbotFeature.targetTracker.target ?: return@handler

            val aimed = when (aimCheck) {
                AimCheck.HIT -> AutoBowAimbotFeature.shotHits(target, stack, shotRotation(stack), safeCharge)
                AimCheck.ANGLE -> {
                    val targetRotation = RotationManager.activeRotationTarget ?: return@handler
                    RotationManager.serverRotation.angleTo(targetRotation.rotation) <= aimThreshold
                }
            }

            if (!aimed) {
                return@handler
            }
        }

        if (stack.item is CrossbowItem) {
            if (stack.isChargedCrossbow) {
                useItem(usingItemHand() ?: return@handler)
                ModuleAutoBow.lastShotTimer.reset()
            } else {
                forceUncharged = true
            }
        } else {
            forceUncharged = true
            if (stack.item is BowItem) {
                updateChargeRandom()
            }
        }
    }

    @Suppress("unused")
    private val keybindHandler = handler<KeybindIsPressedEvent> { event ->
        if (event.keyBinding == mc.options.keyUse && forceUncharged) {
            event.isPressed = false
        }
    }

    /**
     * Ticks until every gate except the aim opens — the charge threshold and the delay between
     * shots: 0 when they are open now, null when nothing this feature releases is held. The
     * aimbot plans its rotation for that tick.
     *
     * For a crossbow that is still loading the charge gate is the load finishing (this feature
     * then releases the use key to complete it; that is not a shot).
     */
    fun ticksUntilGatesOpen(): Int? {
        usingItemHand() ?: return null

        val stack = usingItemStack()
        val ticksUsingItem = player.ticksUsingItem

        val chargeTicks = when (stack.item) {
            is CrossbowItem -> if (stack.isChargedCrossbow) {
                0
            } else {
                CrossbowItem.getChargeDuration(stack, player) - ticksUsingItem
            }

            is BowItem -> charged + getChargedRandom() - ticksUsingItem
            is TridentItem -> TridentItem.THROW_THRESHOLD_TIME + 1 - ticksUsingItem
            else -> return null
        }

        val remainingDelay = (delayBetweenShots * 1000.0F).toLong() - ModuleAutoBow.lastShotTimer.elapsed
        val delayTicks = if (remainingDelay >= 0L) {
            // Chronometer.hasElapsed is strict, so a remainder of exactly 0 ms is still closed.
            ceil((remainingDelay + 1L) / MILLISECONDS_PER_TICK).toInt()
        } else {
            0
        }

        return max(max(chargeTicks, delayTicks), 0)
    }

    /**
     * The rotation a shot released now leaves with: the one on the wire for a bow or trident, the
     * one the use packet carries for a crossbow (`useItem`'s default).
     */
    private fun shotRotation(stack: ItemStack): Rotation = if (stack.item is CrossbowItem) {
        RotationManager.currentRotation ?: player.rotation
    } else {
        RotationManager.serverRotation
    }

    private fun usingItemHand(): InteractionHand? {
        return player.usingItemHand
            ?: if (usePrechargedCrossbow) {
                InteractionHand.entries.find { player.getItemInHand(it).isChargedCrossbow }
            } else {
                null
            }
    }

    private fun usingItemStack(): ItemStack {
        return player.usingItemOrNull ?: usingItemHand()?.let { player.getItemInHand(it) } ?: ItemStack.EMPTY
    }

    /**
     * The attackable entity a shot released now would hit first, flown by [AutoBowResolver] with
     * the aimbot's prediction settings.
     */
    private fun getHypotheticalHit(stack: ItemStack): Entity? {
        val info = AutoBowResolver.shotInfo(stack, player.ticksUsingItem) ?: return null
        val rotation = shotRotation(stack)
        val line = Line(player.eyePosition, rotation.directionVector)

        val candidates = world.entitiesForRendering().filter { entity ->
            entity != player &&
                entity.shouldBeAttacked() &&
                line.distanceToSqr(entity.position()) < 10.0 * 10.0
        }.map { entity ->
            entity to AutoBowAimbotFeature.predictionFor(entity, 0)
        }

        return AutoBowResolver.firstHit(
            rotation,
            ArrowBallistics.Physics.of(info),
            AutoBowResolver.currentShooter(info),
            candidates,
            collideBlocks = true
        )
    }

    private inline val ItemStack.isChargedCrossbow
        get() = CrossbowItem.isCharged(this)

    override fun onDisabled() {
        forceUncharged = false
        super.onDisabled()
    }

    private const val MILLISECONDS_PER_TICK = 50.0

}

/**
 * What [AutoBowAutoShootFeature] requires of the aim before releasing.
 */
enum class AimCheck(override val tag: String) : Tagged {
    /**
     * The rotation that will carry the shot, flown the way the server flies it, hits the
     * predicted target.
     */
    HIT("Hit"),

    /**
     * The rotation on the wire is within `AimThreshold` degrees of the aimbot's current request.
     */
    ANGLE("Angle"),
}
