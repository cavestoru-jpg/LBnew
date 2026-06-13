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

package net.ccbluex.liquidbounce.render.hud

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.render.drawTexQuad
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.asTexture
import net.ccbluex.liquidbounce.utils.render.readNativeImage
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.render.TextureSetup

/**
 * The standard LiquidBounce logo, loaded once (lazily, on the render thread) from the packaged
 * `icon_64x64.png` and drawn as a linear-filtered quad. Used as the watermark badge.
 */
object HudLogo {

    private var setup: TextureSetup? = null
    private var failed = false

    private fun ensureSetup(): TextureSetup? {
        setup?.let { return it }
        if (failed) {
            return null
        }
        return try {
            val image = LiquidBounce.resource("icon_64x64.png").readNativeImage()
            val texture = image.asTexture { "HudLogo" }
            TextureSetup.singleTexture(
                texture.textureView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
            ).also { setup = it }
        } catch (e: Throwable) {
            failed = true
            logger.error("HudLogo: failed to load logo texture", e)
            null
        }
    }

    /** Draws the logo as a [size]×[size] square with its top-left at ([x], [y]). */
    context(ctx: GuiGraphicsExtractor)
    fun draw(x: Float, y: Float, size: Float, color: Color4b = Color4b.WHITE) {
        val textureSetup = ensureSetup() ?: return
        ctx.drawTexQuad(textureSetup, x, y, x + size, y + size, argb = color.argb)
    }
}
