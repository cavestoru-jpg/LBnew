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
@file:Suppress("unused")

package net.ccbluex.liquidbounce.compat.world

import net.ccbluex.liquidbounce.compat.core.TypedInstance
import net.minecraft.core.Holder
import net.minecraft.core.HolderSet
import net.minecraft.resources.ResourceKey
import net.minecraft.tags.TagKey

/*
 * 1.21.11 only: 26.1's `TypedInstance.is(...)` defaults (26.1.2 TypedInstance.java), as extensions on the compat
 * interface - see its KDoc for why they cannot be interface members here. Every Kotlin file of the 1.21.11 node
 * star-imports this package. A receiver typed as ItemStack or BlockState still calls the class's own member (Kotlin
 * prefers members), which means the same thing.
 */

fun <T : Any> TypedInstance<T>.`is`(tag: TagKey<T>): Boolean = typeHolder().`is`(tag)

fun <T : Any> TypedInstance<T>.`is`(set: HolderSet<T>): Boolean = set.contains(typeHolder())

fun <T : Any> TypedInstance<T>.`is`(rawType: T): Boolean = typeHolder().value() === rawType

fun <T : Any> TypedInstance<T>.`is`(type: Holder<T>): Boolean = typeHolder() === type

fun <T : Any> TypedInstance<T>.`is`(type: ResourceKey<T>): Boolean = typeHolder().`is`(type)
