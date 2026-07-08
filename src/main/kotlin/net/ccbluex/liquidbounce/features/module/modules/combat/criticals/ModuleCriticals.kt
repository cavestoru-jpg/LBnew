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
package net.ccbluex.liquidbounce.features.module.modules.combat.criticals

import net.ccbluex.liquidbounce.config.types.group.NoneMode
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.modes.CriticalsBlink
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.modes.CriticalsJump
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.modes.CriticalsNoGround
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.modes.CriticalsPacket
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.modes.CriticalsTimer
import net.ccbluex.liquidbounce.features.module.modules.movement.fly.ModuleFly
import net.ccbluex.liquidbounce.features.module.modules.movement.liquidwalk.ModuleLiquidWalk
import net.ccbluex.liquidbounce.utils.block.collideBlockIntersects
import net.ccbluex.liquidbounce.utils.clicking.Clicker
import net.ccbluex.liquidbounce.utils.network.sendStopSprinting
import net.ccbluex.liquidbounce.utils.combat.findEnemy
import net.ccbluex.liquidbounce.utils.entity.box
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.minecraft.world.effect.MobEffects.BLINDNESS
import net.minecraft.world.effect.MobEffects.LEVITATION
import net.minecraft.world.effect.MobEffects.SLOW_FALLING
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.block.WebBlock

/**
 * Criticals module
 *
 * Automatically crits every time you attack someone.
 */
object ModuleCriticals : ClientModule("Criticals", ModuleCategories.COMBAT) {

    val modes = choices("Mode", 1) {
        arrayOf(
            NoneMode(it),
            CriticalsPacket,
            CriticalsNoGround,
            CriticalsJump,
            CriticalsBlink,
            CriticalsTimer
        )
    }.apply(::tagBy)

    // --- "Always" crit-mode leniency (KillAura gate) ---
    // In ALWAYS mode KillAura only swings when a crit is physically possible. The vanilla gate is
    // strict (cooldown must be >90% charged and the player must not sprint), so with fast weapons /
    // high CPS / while sprinting it skips a lot of swings. These knobs relax that gate: swing once
    // the cooldown reaches [alwaysCritTolerance] and (optionally) while sprinting — more hits land,
    // at the cost of some of them not actually being crits.
    private val alwaysCritTolerance by float("AlwaysCritTolerance", 0.7f, 0.0f..1.0f)
    private val alwaysWhileSprinting by boolean("AlwaysWhileSprinting", true)

    object WhenSprinting : ToggleableValueGroup(ModuleCriticals, "WhenSprinting", false) {

        enum class StopSprintingMode(override val tag: String) : Tagged {
            NONE("None"),
            LEGIT("Legit"),
            ON_NETWORK("OnNetwork"),
            ON_ATTACK("OnAttack")
        }

        override val running: Boolean
            get() = super.running && wouldDoCriticalHit(true)
                && world.findEnemy(0.0f, enemyInRange) != null

        val stopSprinting by enumChoice("StopSprinting", StopSprintingMode.LEGIT)
        private val enemyInRange by float("Range", 4.0f, 0.0f..10.0f)

        @Suppress("unused")
        private val attackHandler = handler<AttackEntityEvent>(
            priority = CRITICAL_MODIFICATION
        ) { event ->
            if (stopSprinting == StopSprintingMode.ON_ATTACK && player.wasSprinting) {
                network.sendStopSprinting()
                player.wasSprinting = false
            }
        }

        @Suppress("unused")
        private val sprintHandler = handler<SprintEvent> { event ->
            when (stopSprinting) {
                StopSprintingMode.LEGIT ->
                    if (event.source == SprintEvent.Source.MOVEMENT_TICK || event.source == SprintEvent.Source.INPUT) {
                        event.sprint = false
                    }
                StopSprintingMode.ON_NETWORK ->
                    if (event.source == SprintEvent.Source.NETWORK || event.source == SprintEvent.Source.INPUT) {
                        event.sprint = false
                    }
                else -> {}
            }
        }

        fun shouldAttemptCritWhileSprinting(): Boolean {
            return this.running && this.stopSprinting == StopSprintingMode.NONE
        }
    }

    /**
     * Just some visuals.
     */
    object VisualsValueGroup : ToggleableValueGroup(this, "Visuals", false) {

        val fake by boolean("Fake", false)

        private val critical by int("Critical", 1, 0..20)
        private val magic by int("Magic", 0, 0..20)

        @Suppress("unused")
        private val attackHandler = handler<AttackEntityEvent> { event ->
            if (event.entity !is LivingEntity) {
                return@handler
            }

            if (!fake && !wouldDoCriticalHit()) {
                return@handler
            }

            showCriticals(event.entity)
        }

        fun showCriticals(entity: Entity) {
            if (!enabled) {
                return
            }

            repeat(critical) {
                player.crit(entity)
            }

            repeat(magic) {
                player.magicCrit(entity)
            }
        }

    }

    init {
        tree(WhenSprinting)
        tree(VisualsValueGroup)
    }

    /**
     * The Criticals selection mode
     */
    enum class CriticalsSelectionMode(override val tag: String) : Tagged {

        SMART("Smart"),
        IGNORE("Ignore"),
        ALWAYS("Always");

        fun isCriticalHit(target: Entity): Boolean {
            return when (this) {
                IGNORE -> true
                SMART -> !shouldWaitForCrit(target, ignoreState = true)
                // Always: attack whenever a crit is physically possible. The fallDistance check is
                // intentionally dropped here so KillAura does not skip swings while the player is
                // still rising; the server will still only apply crit damage during the falling
                // part of the jump. Cooldown/sprint strictness is relaxed by [alwaysCritTolerance]
                // and [alwaysWhileSprinting] so it lands more hits (trading some real crits).
                ALWAYS -> canDoCriticalHit(
                    ignoreOnGround = true,
                    ignoreSprint = alwaysWhileSprinting,
                    cooldownThreshold = alwaysCritTolerance
                )
            }
        }

        fun shouldStopSprinting(clicker: Clicker<*>, target: Entity?): Boolean {
            // If we don't care about critical hits we don't have to stop sprinting.
            if (this == IGNORE) {
                return false
            }

            // On ground, we cannot do critical hits anyway.
            if (player.onGround()) {
                return false
            }

            // If we are about to do a critical hit, we should stop sprinting.
            return target != null && clicker.willClickAt(1)
        }

    }

    fun shouldWaitForCrit(target: Entity, ignoreState: Boolean = false) = when {
        CriticalsBlink.running && CriticalsBlink.isInState -> false
        else -> CriticalsJump.shouldWaitForCrit(target, ignoreState)
    }

    fun allowsCriticalHit(ignoreOnGround: Boolean = false): Boolean {
        val blockingEffects = arrayOf(LEVITATION, BLINDNESS, SLOW_FALLING)

        val blockingConditions = booleanArrayOf(
            // Modules
            ModuleFly.running,
            ModuleLiquidWalk.running && ModuleLiquidWalk.standingOnWater(),
            player.isInLava, player.isInWater, player.isPassenger,
            // Cobwebs
            player.box.collideBlockIntersects(checkCollisionShape = false) { it is WebBlock },
            // Effects
            blockingEffects.any(player::hasEffect),
            // Disabling conditions
            player.onClimbable(), player.isNoGravity, player.isHandsBusy,
            player.abilities.flying,
            // On Ground
            player.onGround() && !ignoreOnGround
        )

        // Do not replace this with .none() since it is equivalent to .isEmpty()
        return blockingConditions.none { it }
    }

    fun canDoCriticalHit(
        ignoreOnGround: Boolean = false,
        ignoreSprint: Boolean = false,
        cooldownThreshold: Float = 0.9f
    ) =
        allowsCriticalHit(ignoreOnGround) && player.getAttackStrengthScale(0.5f) > cooldownThreshold &&
            (!player.isSprinting || ignoreSprint)

    fun wouldDoCriticalHit(ignoreSprint: Boolean = false) =
        canDoCriticalHit(false, ignoreSprint) && player.fallDistance > 0.0

}
