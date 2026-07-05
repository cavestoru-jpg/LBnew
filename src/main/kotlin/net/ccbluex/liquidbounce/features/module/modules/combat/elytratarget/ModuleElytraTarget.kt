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

package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items

/**
 * Following the target on elytra.
 * Works with [ModuleKillAura] together
 *
 * Enhanced with Elysium's elytra combat logic:
 * - Predictive chase positioning
 * - Flight speed synchronization
 * - Elytra resolver (escape)
 * - Elytra motion freeze
 * - Advanced prediction utilities
 *
 * https://youtu.be/1wa8uKH_apY
 *
 * @author sqlerrorthing
 */
@Suppress("MagicNumber")
object ModuleElytraTarget : ClientModule("ElytraTarget", ModuleCategories.COMBAT) {
    private val targetTracker = tree(ElytraTargetTracker)

    init {
        tree(ElytraRotationProcessor)
        tree(AutoFirework)
        tree(ElytraChase)
        tree(ElytraArcChase)
        tree(ElytraResolver)
        tree(ElytraMotion)
    }

    private val targetRenderer = tree(TargetRenderer(this, targetTracker))
    private val safe by boolean("Safe", true)
    private val alwaysGlide by boolean("AlwaysGlide", false)
    private val autoOpenElytra by boolean("AutoOpenElytra", true)

    // Settings from Elysium's ElytraTarget
    private val elytraDistance by float("ElytraDistance", 30.0f, 5.0f..100.0f, "blocks")
    private val forward by float("Forward", 3.0f, 0.0f..10.0f, "blocks")
    private val predictDistance by float("PredictDistance", 2.7f, 1.0f..5.0f, "blocks")
    private val targetGlidersOnly by boolean("TargetGlidersOnly", true)
    private val visualReverse by boolean("VisualReverse", false)

    @JvmStatic
    @get:JvmName("canAlwaysGlide")
    val canAlwaysGlide get() =
        alwaysGlide
        && target != null
        && super.running
        && !player.abilities.flying

    val canIgnoreKillAuraRotations get() =
        running
        && ElytraRotationProcessor.ignoreKillAura

    fun isSameTargetRendering(target: LivingEntity) =
        running
        && targetRenderer.enabled
        && targetTracker.target
            ?.takeIf { it == target } != null

    override val running: Boolean
        get() = super.running && (player.isFallFlying || autoOpenElytra)

    internal val target get() = targetTracker.target

    /**
     * Checks if the entity should be targeted by ElytraTarget
     */
    fun shouldTarget(target: LivingEntity): Boolean {
        if (!target.isAlive || target === player) {
            return false
        }

        // Temporarily removed TargetGlidersOnly check for debugging
        // if (TargetGlidersOnly && !target.isFallFlying) {
        //     return false
        // }

        return true
    }

    @Suppress("unused")
    private val targetUpdateHandler = tickHandler {
        // Auto-open elytra if enabled and player is in air
        if (autoOpenElytra && !player.isFallFlying) {
            tryStartElytra()
        }

        // Only search for new target if we don't have one or current is invalid
        val currentTarget = targetTracker.target
        if (currentTarget != null && currentTarget.isAlive && shouldTarget(currentTarget)) {
            // Current target is still valid, keep it
            // Update prediction data for target
            ElytraPredictUtils.updateEntity(currentTarget)
            return@tickHandler
        }

        // Current target is invalid or null, find a new one
        // Don't reset here - let selectFirst handle it
        targetTracker.selectFirst { potentialTarget ->
            shouldTarget(potentialTarget)
        }

        // Update prediction data for new target if found
        targetTracker.target?.let { ElytraPredictUtils.updateEntity(it) }
    }

    /**
     * Tries to start elytra flight if conditions are met
     */
    private fun tryStartElytra() {
        // Check if player can use elytra
        if (player.abilities.flying || player.isPassenger || player.onClimbable() ||
            player.isInWater || player.hasEffect(MobEffects.LEVITATION)) {
            return
        }

        // Check if player has elytra equipped and it's not broken
        val chestSlot = player.getItemBySlot(EquipmentSlot.CHEST)
        if (!chestSlot.`is`(Items.ELYTRA) || chestSlot.nextDamageWillBreak()) {
            return
        }

        // Check if player is falling (not on ground and moving down)
        if (player.onGround() || player.deltaMovement.y >= 0.0) {
            return
        }

        // Start elytra flight
        player.startFallFlying()
        network.send(
            ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING)
        )
    }

    override fun onDisabled() {
        targetTracker.reset()
        ElytraChase.onDisable()
        ElytraArcChase.onDisable()
        ElytraResolver.onDisable()
        ElytraMotion.onDisable()
        ElytraPredictUtils.clear()
    }
}
