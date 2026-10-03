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

package net.ccbluex.liquidbounce.features.module.modules.combat.crystalaura.mine

import net.ccbluex.liquidbounce.features.module.modules.combat.crystalaura.world.WorldView
import net.minecraft.world.entity.Entity

/**
 * What the module hub asks of an AutoMine engine, the contract both [MineJob] (vanilla breaking) and [PacketMineJob]
 * (packet breaking through `ModuleSpeedMine`) keep. Main thread only.
 *
 * The one rule the hub builds on: [plan] returns a [MinePlan] exactly on the ticks the dig TAKES. Such a tick
 * carries a dig packet - or the aim that leads to one - and therefore no attack and no use of the aura
 * (`PacketOrderI`, `MultiActionsF`); the hub files the plan's rotation and slot and consults [execute] at EXECUTE.
 * On every other tick [plan] returns null and the aura plans as if nothing were being dug.
 */
interface AutoMineEngine {

    /** A job is in progress (it may still leave this tick to the aura). */
    val active: Boolean

    /** One-liner for the module's `Debug` trace. */
    fun describe(): String

    /**
     * Decides this tick at PLAN. [target] is a freshly searched plan, only looked at while nothing runs; [auraOffers]
     * is whether the aura has an action ready THIS tick.
     */
    fun plan(
        view: WorldView,
        target: MineTarget?,
        auraOffers: Boolean,
        slack: Float,
        rayIgnore: (Entity) -> Boolean,
    ): MinePlan?

    /**
     * Performs [plan] at EXECUTE. [allowDig] is the hub's foreign-click gate for this tick, [foreignDig] whether a
     * dig packet of somebody else's already went out in it. Returns a line for the `Debug` trace.
     */
    fun execute(
        plan: MinePlan,
        view: WorldView,
        rayIgnore: (Entity) -> Boolean,
        allowDig: Boolean,
        foreignDig: Boolean,
    ): String

    /** The module stands down for a while (a screen, a totem swap); see the implementations. */
    fun stop()

    /** Forget everything: disable, a world change, no targets, a change of engine. */
    fun reset()
}
