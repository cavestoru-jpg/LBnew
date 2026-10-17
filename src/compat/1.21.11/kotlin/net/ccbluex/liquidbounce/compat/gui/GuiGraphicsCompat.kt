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
@file:Suppress("NOTHING_TO_INLINE", "unused")

package net.ccbluex.liquidbounce.compat.gui

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.render.state.BlitRenderState
import net.minecraft.client.gui.render.state.GuiElementRenderState
import net.minecraft.client.gui.render.state.GuiItemRenderState
import net.minecraft.client.gui.render.state.GuiRenderState
import net.minecraft.client.gui.render.state.GuiTextRenderState
import net.minecraft.client.gui.render.state.pip.PictureInPictureRenderState
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack

/*
 * 1.21.11 only. src/main calls the 26.1 names of GuiGraphics (renamed GuiGraphicsExtractor in 26.1) and
 * GuiRenderState; these forward them to the 1.21.11 names. The package is imported automatically into
 * every Kotlin file that imports GuiGraphicsExtractor (stonecutter.gradle.kts, compatImports).
 * Mapping read off both versions' sources: GuiGraphicsExtractor.java (26.1.2) vs GuiGraphics.java (1.21.11).
 */

// GuiGraphicsExtractor.text (26.1.2 :258-282) = GuiGraphics.drawString (1.21.11 :242-267)
inline fun GuiGraphics.text(font: Font, text: String?, x: Int, y: Int, color: Int) =
    drawString(font, text, x, y, color)

inline fun GuiGraphics.text(font: Font, text: String?, x: Int, y: Int, color: Int, shadow: Boolean) =
    drawString(font, text, x, y, color, shadow)

inline fun GuiGraphics.text(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) =
    drawString(font, text, x, y, color)

inline fun GuiGraphics.text(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int, shadow: Boolean) =
    drawString(font, text, x, y, color, shadow)

inline fun GuiGraphics.text(font: Font, text: Component, x: Int, y: Int, color: Int) =
    drawString(font, text, x, y, color)

inline fun GuiGraphics.text(font: Font, text: Component, x: Int, y: Int, color: Int, shadow: Boolean) =
    drawString(font, text, x, y, color, shadow)

// centeredText (26.1.2 :286-295) = drawCenteredString (1.21.11 :229-238)
inline fun GuiGraphics.centeredText(font: Font, text: String, x: Int, y: Int, color: Int) =
    drawCenteredString(font, text, x, y, color)

inline fun GuiGraphics.centeredText(font: Font, text: Component, x: Int, y: Int, color: Int) =
    drawCenteredString(font, text, x, y, color)

inline fun GuiGraphics.centeredText(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) =
    drawCenteredString(font, text, x, y, color)

// textWithWordWrap (26.1.2 :299-303) = drawWordWrap (1.21.11 :271-275)
inline fun GuiGraphics.textWithWordWrap(font: Font, text: FormattedText, x: Int, y: Int, width: Int, color: Int) =
    drawWordWrap(font, text, x, y, width, color)

inline fun GuiGraphics.textWithWordWrap(
    font: Font, text: FormattedText, x: Int, y: Int, width: Int, color: Int, shadow: Boolean
) = drawWordWrap(font, text, x, y, width, color, shadow)

// textWithBackdrop (26.1.2 :310) = drawStringWithBackdrop (1.21.11 :282)
inline fun GuiGraphics.textWithBackdrop(font: Font, text: Component, x: Int, y: Int, width: Int, color: Int) =
    drawStringWithBackdrop(font, text, x, y, width, color)

// horizontalLine / verticalLine / outline (26.1.2 :177, :187, :225) = hLine / vLine / renderOutline
inline fun GuiGraphics.horizontalLine(x0: Int, x1: Int, y: Int, color: Int) = hLine(x0, x1, y, color)

inline fun GuiGraphics.verticalLine(x: Int, y0: Int, y1: Int, color: Int) = vLine(x, y0, y1, color)

inline fun GuiGraphics.outline(x: Int, y: Int, width: Int, height: Int, color: Int) =
    renderOutline(x, y, width, height, color)

// item / fakeItem / itemDecorations (26.1.2 :881-923) = renderItem / renderFakeItem / renderItemDecorations
inline fun GuiGraphics.item(stack: ItemStack, x: Int, y: Int) = renderItem(stack, x, y)

inline fun GuiGraphics.item(stack: ItemStack, x: Int, y: Int, seed: Int) = renderItem(stack, x, y, seed)

inline fun GuiGraphics.item(entity: LivingEntity, stack: ItemStack, x: Int, y: Int, seed: Int) =
    renderItem(entity, stack, x, y, seed)

inline fun GuiGraphics.fakeItem(stack: ItemStack, x: Int, y: Int) = renderFakeItem(stack, x, y)

inline fun GuiGraphics.fakeItem(stack: ItemStack, x: Int, y: Int, seed: Int) = renderFakeItem(stack, x, y, seed)

inline fun GuiGraphics.itemDecorations(font: Font, stack: ItemStack, x: Int, y: Int) =
    renderItemDecorations(font, stack, x, y)

inline fun GuiGraphics.itemDecorations(font: Font, stack: ItemStack, x: Int, y: Int, countText: String?) =
    renderItemDecorations(font, stack, x, y, countText)

// GuiRenderState.add* (26.1.2 GuiRenderState :59-160) = submit* (1.21.11 GuiRenderState :55-158)
inline fun GuiRenderState.addGuiElement(state: GuiElementRenderState) = submitGuiElement(state)

inline fun GuiRenderState.addItem(state: GuiItemRenderState) = submitItem(state)

inline fun GuiRenderState.addText(state: GuiTextRenderState) = submitText(state)

inline fun GuiRenderState.addPicturesInPictureState(state: PictureInPictureRenderState) =
    submitPicturesInPictureState(state)

inline fun GuiRenderState.addBlitToCurrentLayer(state: BlitRenderState) = submitBlitToCurrentLayer(state)

inline fun GuiRenderState.addGlyphToCurrentLayer(state: GuiElementRenderState) = submitGlyphToCurrentLayer(state)
