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
package net.ccbluex.liquidbounce.features.module.modules.render.killeffect

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldEntityRemoveEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.minecraft.world.entity.Entity
import java.util.UUID

/**
 * KillEffect
 *
 * Triggers a visual effect at the death position when the local player kills an entity.
 */
object ModuleKillEffect : ClientModule("KillEffect", ModuleCategories.RENDER) {

    /** Window (in ticks) during which a removal-after-attack is considered a kill by us. */
    private const val ATTACK_TTL_TICKS = 40L

    internal val modes = choices("Mode", KillEffectWaveMode, arrayOf(KillEffectWaveMode))

    /** UUID of recently-attacked entities → tick they should be forgotten at. */
    private val attackedEntities = Object2LongOpenHashMap<UUID>().apply {
        defaultReturnValue(-1L)
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        val now = player.tickCount.toLong()
        attackedEntities.put(event.entity.uuid, now + ATTACK_TTL_TICKS)
    }

    @Suppress("unused")
    private val entityRemoveHandler = handler<WorldEntityRemoveEvent> { event ->
        if (event.reason != Entity.RemovalReason.KILLED) return@handler

        val entity = event.entity
        val expireAt = attackedEntities.removeLong(entity.uuid)
        if (expireAt < 0L || expireAt < player.tickCount.toLong()) return@handler

        modes.activeMode.onKill(entity)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        attackedEntities.clear()
        modes.activeMode.reset()
    }

    override fun onDisabled() {
        attackedEntities.clear()
        modes.activeMode.reset()
        super.onDisabled()
    }

}
