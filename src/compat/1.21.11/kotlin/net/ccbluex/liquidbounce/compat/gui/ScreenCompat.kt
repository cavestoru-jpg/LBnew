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
@file:Suppress("FunctionName", "unused", "UNUSED_PARAMETER")

package net.ccbluex.liquidbounce.compat.gui

import net.minecraft.client.GuiMessage
import net.minecraft.client.GuiMessageTag
import net.minecraft.client.Options
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MessageSignature
import net.minecraft.network.chat.contents.ObjectContents
import net.minecraft.network.chat.contents.objects.ObjectInfo
import java.util.Optional

/*
 * 1.21.11 only: constructors that gained a parameter in 26.1, as factory functions with the 26.1 shape. A call
 * with the 26.1 argument list matches no 1.21.11 constructor, so it resolves to these.
 */

/** Mirror of 26.1.2 `net.minecraft.client.multiplayer.chat.GuiMessageSource`; 1.21.11 messages carry no source. */
enum class GuiMessageSource {
    PLAYER,
    SYSTEM_SERVER,
    SYSTEM_CLIENT,
}

/** 26.1.2 GuiMessage(addedTime, content, signature, source, tag) (GuiMessage.java:14); 1.21.11 has no source. */
fun GuiMessage(
    addedTime: Int,
    content: Component,
    signature: MessageSignature?,
    source: GuiMessageSource,
    tag: GuiMessageTag?,
): GuiMessage = GuiMessage(addedTime, content, signature, tag)

/**
 * 26.1.2 ChatScreen(initial, isDraft, closeOnSubmit) (ChatScreen.java:50). 1.21.11's chat screen always closes on
 * submit, which is `closeOnSubmit = true` - the only value src/main passes (ClientChat.openChat's default).
 */
fun ChatScreen(initial: String, isDraft: Boolean, closeOnSubmit: Boolean): ChatScreen = ChatScreen(initial, isDraft)

/**
 * 26.1.2 OptionsScreen(lastScreen, options, inWorld) (OptionsScreen.java:50). 1.21.11 decides the in-world buttons
 * from `minecraft.level` itself (OptionsScreen.java:119).
 */
fun OptionsScreen(lastScreen: Screen, options: Options, inWorld: Boolean): OptionsScreen =
    OptionsScreen(lastScreen, options)

/** 26.1.2 ObjectContents(contents, fallback) (ObjectContents.java:18); 1.21.11 has no fallback component. */
fun ObjectContents(contents: ObjectInfo, fallback: Optional<Component>): ObjectContents = ObjectContents(contents)
