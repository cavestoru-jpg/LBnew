/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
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
package net.ccbluex.liquidbounce.compat.script

/**
 * Maps between the names scripts and logs use (Mojang's) and the names classes have at runtime. 26.1 ships
 * unobfuscated, so both are the same and this is the identity. The 1.21.11 version (src/compat/1.21.11) maps to the
 * intermediary names the obfuscated game runs with. Directions as upstream LiquidBounce's EnvironmentRemapper:
 * class name Mojang -> runtime; class/field/method runtime -> Mojang.
 */
@Suppress("UNUSED_PARAMETER")
object EnvironmentRemapper {
    /** Starts loading the mappings in the background (no-op here). */
    fun prefetch() = Unit

    fun remapClassName(name: String): String = name

    fun remapClass(clazz: Class<*>): String = clazz.name

    /** [Class.getSimpleName] under the Mojang name, for logs and debug lines. */
    fun simpleName(clazz: Class<*>): String = clazz.simpleName

    fun remapField(clazz: Class<*>, name: String): String = name

    fun remapField(className: String, name: String): String = name

    fun remapMethod(clazz: Class<*>, name: String): String = name
}
