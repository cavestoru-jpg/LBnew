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
package net.ccbluex.liquidbounce.compat.core;

import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.tags.TagKey;

/**
 * 1.21.11 stand-in for 26.1's {@code net.minecraft.core.TypedInstance} (26.1.2 TypedInstance.java). src/main extends
 * it ({@code TypedInstance<Item>.isSword}, ...) and implements it; on 1.21.11 its import is pointed here
 * (stonecutter.gradle.kts, movedClasses), ItemStack and BlockStateBase are declared to implement it for the compiler
 * (src/compat/1.21.11/interface-injection) and really implement it at runtime (MixinItemStackTypedInstance,
 * MixinBlockStateBaseTypedInstance).
 * <p>
 * Only the members with no namesake on ItemStack / BlockStateBase are declared here. 26.1's {@code is(...)} defaults
 * are Kotlin extensions instead (compat/world/TypedInstanceCompat.kt): both classes have their own {@code is(TagKey)},
 * {@code is(Holder)} and {@code is(HolderSet)} with different intermediary names (ItemStack {@code method_31573},
 * BlockStateBase {@code method_26164}, ...), and an interface method both of them would override cannot be given one
 * runtime name - the remapper refuses the jar ("Unfixable conflicts").
 */
public interface TypedInstance<T> {
    Holder<T> typeHolder();

    default Stream<TagKey<T>> tags() {
        return this.typeHolder().tags();
    }
}
