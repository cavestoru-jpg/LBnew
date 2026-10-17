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
package net.ccbluex.liquidbounce.compat.script;

import java.lang.reflect.Member;

/**
 * Reads the reflected member out of a Truffle host member descriptor (MixinHostClassDesc, 1.21.11 only). Upstream
 * LiquidBounce's 1.21.11 interface of the same name; it lives outside the mixin package because Mixin refuses to load
 * a non-mixin class from there.
 */
@FunctionalInterface
public interface MemberRetriever {
    Member getMember(Object o) throws ReflectiveOperationException;
}
