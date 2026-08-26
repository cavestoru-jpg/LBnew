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
import net.ccbluex.liquidbounce.config.types.group.Mode
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.world.entity.EntityEvent
import net.minecraft.world.entity.LivingEntity
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * KillEffect
 *
 * Triggers a visual effect at the death position when the local player kills an entity.
 */
object ModuleKillEffect : ClientModule("KillEffect", ModuleCategories.RENDER) {

    /** Window (in ticks) during which a death after our attack still counts as our kill. */
    private const val ATTACK_TTL_TICKS = 130L

    internal val modes = choices(
        "Mode",
        KillEffectWaveMode,
        arrayOf<Mode>(KillEffectWaveMode, KillEffectScanMode),
    )

    /**
     * Off = any death in range plays the effect, not only the ones we finished with our own hand.
     * The last hit is often not a swing at all — a crystal, an anchor or an arrow never shows up in
     * [attackedEntities] — so this is the switch to reach for when kills go unnoticed.
     */
    private val onlyOwnKills by boolean("OnlyOwnKills", true)
    private val maximumDistance by float("MaximumDistance", 64f, 4f..256f, "blocks")

    /** UUID of recently-attacked entities → tick they should be forgotten at. */
    private val attackedEntities = Object2LongOpenHashMap<UUID>().apply {
        defaultReturnValue(-1L)
    }

    /**
     * Deaths arrive as an entity-event packet on the network thread, so they are parked here and
     * resolved against the world on the next tick.
     *
     * This packet is the whole trigger. Watching entity removals — what this module used to do —
     * could never work: the client removes every entity with
     * [net.minecraft.world.entity.Entity.RemovalReason.DISCARDED] whatever happened to it, and
     * `KILLED` is a server-side reason that never reaches us. The death status the server sends to
     * play the death animation is the one signal a client actually gets.
     */
    private val pendingDeaths = ConcurrentLinkedQueue<ClientboundEntityEventPacket>()

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        val now = player.tickCount.toLong()
        attackedEntities.put(event.entity.uuid, now + ATTACK_TTL_TICKS)
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val packet = event.packet as? ClientboundEntityEventPacket ?: return@handler
        if (packet.eventId == EntityEvent.DEATH) {
            pendingDeaths += packet
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        var packet = pendingDeaths.poll()
        while (packet != null) {
            val victim = mc.level?.let(packet::getEntity) as? LivingEntity
            if (victim != null && isOurKill(victim)) {
                (modes.activeMode as? KillEffectMode)?.onKill(victim)
            }
            packet = pendingDeaths.poll()
        }
    }

    private fun isOurKill(victim: LivingEntity): Boolean {
        if (victim === mc.player || victim.distanceTo(player) > maximumDistance) {
            return false
        }

        val expireAt = attackedEntities.removeLong(victim.uuid)
        val attackedByUs = expireAt >= 0L && expireAt >= player.tickCount.toLong()
        return attackedByUs || !onlyOwnKills
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        attackedEntities.clear()
        pendingDeaths.clear()
        resetActive()
    }

    private fun resetActive() {
        (modes.activeMode as? KillEffectMode)?.reset()
    }

    override fun onDisabled() {
        attackedEntities.clear()
        pendingDeaths.clear()
        resetActive()
        super.onDisabled()
    }

}
