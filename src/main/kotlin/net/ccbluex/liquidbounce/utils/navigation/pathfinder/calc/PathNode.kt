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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

@JvmInline
value class PathNode(val packed: Long) {

    constructor(x: Int, y: Int, z: Int) : this(BlockPos.asLong(x, y, z))

    constructor(pos: BlockPos) : this(pos.x, pos.y, pos.z)

    val x: Int get() = BlockPos.getX(packed)
    val y: Int get() = BlockPos.getY(packed)
    val z: Int get() = BlockPos.getZ(packed)

    fun toBlockPos(): BlockPos = BlockPos(x, y, z)

    fun toVec3d(xOffset: Double = 0.5, yOffset: Double = 0.0, zOffset: Double = 0.5): Vec3 =
        Vec3(x + xOffset, y + yOffset, z + zOffset)

    fun distSqTo(other: PathNode): Double {
        val dx = (x - other.x).toDouble()
        val dy = (y - other.y).toDouble()
        val dz = (z - other.z).toDouble()
        return dx * dx + dy * dy + dz * dz
    }

    fun manhattanDistTo(other: PathNode): Double {
        return (Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z)).toDouble()
    }

    override fun toString(): String = "PathNode($x, $y, $z)"
}
