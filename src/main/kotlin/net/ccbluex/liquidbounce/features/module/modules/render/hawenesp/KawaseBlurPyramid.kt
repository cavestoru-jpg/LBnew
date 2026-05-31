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
package net.ccbluex.liquidbounce.features.module.modules.render.hawenesp

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import net.ccbluex.liquidbounce.utils.render.clearColor

/**
 * Holds a stack of progressively-halved framebuffers for the Kawase dual-filter
 * blur pipeline. Level 0 is base/2; each subsequent level halves again.
 *
 * Recreates the underlying targets when the base size or required level count
 * changes; otherwise reuses them across frames.
 */
class KawaseBlurPyramid(
    private val baseName: String,
) : AutoCloseable {

    private val targets = ArrayList<RenderTarget>()
    private var baseWidth = 0
    private var baseHeight = 0

    fun configure(baseWidth: Int, baseHeight: Int, levels: Int): Int {
        val want = levels.coerceAtLeast(1)
        val needRealloc = baseWidth != this.baseWidth ||
            baseHeight != this.baseHeight ||
            targets.size != want

        if (needRealloc) {
            close()
            this.baseWidth = baseWidth
            this.baseHeight = baseHeight
            for (i in 0 until want) {
                val w = (baseWidth shr (i + 1)).coerceAtLeast(1)
                val h = (baseHeight shr (i + 1)).coerceAtLeast(1)
                targets.add(TextureTarget("$baseName-L$i", w, h, false))
            }
        } else {
            for (t in targets) t.colorTexture?.clearColor(0)
        }
        return targets.size
    }

    fun level(i: Int): RenderTarget = targets[i]

    val size: Int get() = targets.size

    override fun close() {
        for (t in targets) {
            t.destroyBuffers()
        }
        targets.clear()
        baseWidth = 0
        baseHeight = 0
    }
}
