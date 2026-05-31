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
package net.ccbluex.liquidbounce.integration.theme.hawen.render

/**
 * Lazy registry of hawen shader programs. First touch on the render thread compiles
 * everything; subsequent calls reuse the cached programs.
 */
object HawenShaders {

    val rounded: HawenShader by lazy {
        HawenShader.load("rounded", "hawen_quad", "rounded", HawenQuad.attributeBindings)
    }

    val roundedOutline: HawenShader by lazy {
        HawenShader.load("roundedOutline", "hawen_quad", "rounded_outline", HawenQuad.attributeBindings)
    }

    val roundedTexture: HawenShader by lazy {
        HawenShader.load("roundedTexture", "hawen_quad", "rounded_texture", HawenQuad.attributeBindings)
    }
}
