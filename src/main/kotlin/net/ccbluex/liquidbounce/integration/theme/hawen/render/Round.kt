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
package net.ccbluex.liquidbounce.integration.theme.hawen.render

/**
 * Per-corner radii. Mirrors dev.sk3d.client.utils.render.draw.Round from hawen
 * so component ports keep the same call sites.
 *
 * LB = left-bottom, LT = left-top, RB = right-bottom, RT = right-top.
 */
@Suppress("ConstructorParameterNaming", "FunctionParameterNaming", "VariableNaming")
data class Round(
    val LB: Float,
    val LT: Float,
    val RB: Float,
    val RT: Float,
) {
    fun add(LB: Float, LT: Float, RB: Float, RT: Float) =
        Round(this.LB + LB, this.LT + LT, this.RB + RB, this.RT + RT)

    fun sub(LB: Float, LT: Float, RB: Float, RT: Float) =
        Round(this.LB - LB, this.LT - LT, this.RB - RB, this.RT - RT)

    fun sub(amount: Float) = sub(amount, amount, amount, amount)

    fun mul(LB: Float, LT: Float, RB: Float, RT: Float) =
        Round(this.LB * LB, this.LT * LT, this.RB * RB, this.RT * RT)

    companion object {
        @JvmStatic
        val ZERO = Round(0f, 0f, 0f, 0f)

        @JvmStatic
        fun zero(): Round = ZERO

        @JvmStatic
        fun of(round: Float): Round = Round(round, round, round, round)

        @JvmStatic
        fun of(LB: Float, LT: Float, RB: Float, RT: Float): Round = Round(LB, LT, RB, RT)

        @JvmStatic
        fun of(round: Round): Round = round
    }
}
