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
package net.ccbluex.liquidbounce.compat.client

import org.lwjgl.util.tinyfd.TinyFileDialogs

/**
 * `TinyFileDialogs.tinyfd_messageBox`, whose button type differs between the LWJGL each Minecraft version ships.
 * LWJGL 3.4.1 (26.1.2) passes and returns the button as an int. Returns 1 for ok/yes, 0 otherwise.
 */
fun messageBox(
    title: CharSequence,
    message: CharSequence,
    dialogType: CharSequence,
    iconType: CharSequence,
    defaultOkYes: Boolean,
): Int =
    TinyFileDialogs.tinyfd_messageBox(title, message, dialogType, iconType, if (defaultOkYes) 1 else 0)
