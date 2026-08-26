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
package net.ccbluex.liquidbounce.features.module.modules.render.hudtest

import com.google.common.base.Suppliers
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.render.gui.ItemImageAtlas
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.awt.image.BufferedImage
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Item icons at an exact device-pixel size.
 *
 * A HUD that works in native pixels asks for icon sizes like 12 or 16 physical pixels, which are
 * rarely a whole multiple of the 16 px the vanilla item renderer produces. Whole multiples go
 * straight through the vanilla path (a pixel-exact texel copy, glint included); every other size
 * is resampled on the CPU from the 64 px [ItemImageAtlas] bake into a cached one-icon texture and
 * drawn 1:1 from there.
 *
 * The resample is a coverage average over a window that is deliberately **narrower** than a
 * destination pixel: wide enough to antialias a texel border across a fraction of a pixel, far too
 * narrow to smear a whole texel into its neighbours. That is what keeps a shrunk item sprite
 * reading like the original pixel art instead of a blurred smudge — Java2D's bilinear blit only
 * ever takes 2x2 taps and cannot do this.
 */
internal object HudTestItemIcons {

    /**
     * Half-width of the resample window as a fraction of a destination pixel. 1 would be a plain
     * box average, which softens the pixel art.
     */
    private const val SHARPNESS = 0.4f

    /** How many (item, size) icon textures stay resident before the least recent one is dropped. */
    private const val MAX_CACHED = 96

    private class Entry(val texture: DynamicTexture, val setup: TextureSetup) {
        var lastUsed = System.currentTimeMillis()
    }

    private val cache = HashMap<Long, Entry>()

    /**
     * Draws [stack] with its top-left corner at the gui-space point ([guiX], [guiY]) so it covers
     * exactly [deviceSize] physical pixels. Empty stacks and unavailable atlases draw nothing.
     */
    fun draw(ctx: GuiGraphicsExtractor, stack: ItemStack, guiX: Float, guiY: Float, deviceSize: Int) {
        if (stack.isEmpty || deviceSize <= 0) {
            return
        }
        val guiScale = mc.window.guiScale.toFloat().coerceAtLeast(1f)
        // Snapping the origin to the device grid is what keeps the texels square
        val x = (guiX * guiScale).roundToInt() / guiScale
        val y = (guiY * guiScale).roundToInt() / guiScale

        if (deviceSize % 16 == 0) {
            drawVanilla(ctx, stack, x, y, deviceSize / 16f / guiScale)
            return
        }

        val setup = setupFor(stack.item, deviceSize)
        if (setup == null) {
            // Atlas not baked yet: fall back to the nearest whole factor rather than nothing
            drawVanilla(ctx, stack, x, y, (deviceSize / 16f).roundToInt().coerceAtLeast(1) / guiScale)
            return
        }
        val size = deviceSize / guiScale
        ctx.hudTexturedQuad(setup, x, y, size, size, WHITE)
    }

    private fun drawVanilla(ctx: GuiGraphicsExtractor, stack: ItemStack, x: Float, y: Float, scale: Float) {
        ctx.pose().pushMatrix()
        ctx.pose().translate(x, y)
        ctx.pose().scale(scale, scale)
        ctx.item(stack, 0, 0)
        ctx.pose().popMatrix()
    }

    private fun setupFor(item: Item, deviceSize: Int): TextureSetup? {
        if (!ItemImageAtlas.isAtlasAvailable) {
            return null
        }
        val key = System.identityHashCode(item).toLong() shl 16 or deviceSize.toLong()
        cache[key]?.let {
            it.lastUsed = System.currentTimeMillis()
            return it.setup
        }

        return try {
            val source = ItemImageAtlas.getItemImage(item) ?: return null
            val entry = bake(source, deviceSize)
            cache[key] = entry
            evictStale()
            entry.setup
        } catch (e: Throwable) {
            logger.error("HudTest: failed to resample item icon at ${deviceSize}px", e)
            null
        }
    }

    private fun evictStale() {
        while (cache.size > MAX_CACHED) {
            val eldest = cache.minByOrNull { it.value.lastUsed } ?: return
            eldest.value.texture.close()
            cache.remove(eldest.key)
        }
    }

    private fun bake(source: BufferedImage, size: Int): Entry {
        val image = NativeImage(NativeImage.Format.RGBA, size, size, false)
        resampleInto(image, source, size)
        val texture = DynamicTexture(Suppliers.ofInstance("HudTest item ${size}px"), image)
        val setup = TextureSetup.singleTexture(
            texture.textureView,
            RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
        )
        return Entry(texture, setup)
    }

    private fun resampleInto(target: NativeImage, source: BufferedImage, size: Int) {
        val sourceWidth = source.width
        val sourceHeight = source.height
        val pixels = source.getRGB(0, 0, sourceWidth, sourceHeight, null, 0, sourceWidth)
        val scaleX = sourceWidth.toFloat() / size
        val scaleY = sourceHeight.toFloat() / size
        // Never below half a source pixel, or the window could fall between samples entirely
        val halfX = (scaleX * 0.5f * SHARPNESS).coerceAtLeast(0.5f)
        val halfY = (scaleY * 0.5f * SHARPNESS).coerceAtLeast(0.5f)

        for (dy in 0 until size) {
            val centerY = (dy + 0.5f) * scaleY
            for (dx in 0 until size) {
                val centerX = (dx + 0.5f) * scaleX
                target.setPixel(
                    dx, dy,
                    sample(
                        Source(pixels, sourceWidth, sourceHeight),
                        centerX - halfX, centerX + halfX,
                        centerY - halfY, centerY + halfY,
                    ),
                )
            }
        }
    }

    private class Source(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * One destination pixel: the average over its sample window, weighted by how much of each
     * source pixel the window covers. The average runs in premultiplied alpha, otherwise
     * transparent pixels drag a dark fringe into the sprite's edges.
     */
    @Suppress("LongParameterList")
    private fun sample(source: Source, left: Float, right: Float, top: Float, bottom: Float): Int {
        var weightSum = 0f
        var alphaSum = 0f
        var redSum = 0f
        var greenSum = 0f
        var blueSum = 0f

        val firstRow = top.toInt().coerceAtLeast(0)
        val lastRow = ceil(bottom).toInt().coerceAtMost(source.height)
        val firstColumn = left.toInt().coerceAtLeast(0)
        val lastColumn = ceil(right).toInt().coerceAtMost(source.width)

        for (sy in firstRow until lastRow) {
            val weightY = minOf(bottom, sy + 1f) - maxOf(top, sy.toFloat())
            if (weightY <= 0f) {
                continue
            }
            val rowOffset = sy * source.width
            for (sx in firstColumn until lastColumn) {
                val weightX = minOf(right, sx + 1f) - maxOf(left, sx.toFloat())
                if (weightX <= 0f) {
                    continue
                }
                val weight = weightX * weightY
                val argb = source.pixels[rowOffset + sx]
                val alpha = (argb ushr 24 and 0xFF) * weight
                weightSum += weight
                alphaSum += alpha
                redSum += alpha * (argb ushr 16 and 0xFF)
                greenSum += alpha * (argb ushr 8 and 0xFF)
                blueSum += alpha * (argb and 0xFF)
            }
        }

        if (alphaSum <= 0f || weightSum <= 0f) {
            return 0
        }
        val alpha = (alphaSum / weightSum).roundToInt().coerceIn(0, 255)
        val red = (redSum / alphaSum).roundToInt().coerceIn(0, 255)
        val green = (greenSum / alphaSum).roundToInt().coerceIn(0, 255)
        val blue = (blueSum / alphaSum).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }

    private const val WHITE = -1
}
