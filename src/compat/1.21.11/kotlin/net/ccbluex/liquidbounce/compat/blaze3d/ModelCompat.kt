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
@file:Suppress("unused")

package net.ccbluex.liquidbounce.compat.blaze3d

import net.minecraft.client.color.block.BlockColors
import net.minecraft.client.renderer.block.model.BakedQuad
import net.minecraft.client.renderer.block.model.BlockStateModel
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.client.resources.model.ModelManager
import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockAndTintGetter
import net.minecraft.world.level.block.state.BlockState
import org.joml.Vector3f
import org.joml.Vector3fc

/*
 * 1.21.11 only: the 26.1 block-model, tint and lightmap API src/main reads ("Even More Rendering Changes" in the
 * NeoForge 26.1 primer), on the 1.21.11 types.
 */

/** 26.1.2 `ModelManager.getBlockStateModelSet()` (ModelManager.java:99); 1.21.11 keeps the models in its shaper. */
class BlockStateModelSet internal constructor(private val modelManager: ModelManager) {
    fun get(state: BlockState): BlockStateModel = modelManager.blockModelShaper.getBlockModel(state)
}

val ModelManager.blockStateModelSet: BlockStateModelSet
    get() = BlockStateModelSet(this)

/** The two fields of 26.1.2 `BakedQuad.MaterialInfo` (geometry/BakedQuad.java:63) src/main reads. */
class QuadMaterialInfo(@JvmField val sprite: TextureAtlasSprite, @JvmField val tintIndex: Int)

/** 26.1.2 `BakedQuad.materialInfo`; 1.21.11 has the sprite and tint index on the quad itself. */
val BakedQuad.materialInfo: QuadMaterialInfo
    get() = QuadMaterialInfo(sprite(), tintIndex())

/** The field of 26.1.2 `Material.Baked` src/main reads. */
class ParticleMaterial(@JvmField val sprite: TextureAtlasSprite)

/** 26.1.2 `BlockStateModel.particleMaterial()` (dispatch/BlockStateModel.java:28) = 1.21.11 `particleIcon()`. */
fun BlockStateModel.particleMaterial(): ParticleMaterial = ParticleMaterial(particleIcon())

/** 26.1.2 `BlockTintSource`: one tint layer of a block. 1.21.11 resolves the colour by layer index directly. */
class BlockTintSource internal constructor(private val blockColors: BlockColors, private val layer: Int) {
    /** -1 without a colour provider for the block (1.21.11 BlockColors.getColor, :121-131), as on 26.1. */
    fun colorInWorld(state: BlockState, level: BlockAndTintGetter, pos: BlockPos): Int =
        blockColors.getColor(state, level, pos, layer)
}

/** 26.1.2 `BlockColors.getTintSource(state, layer)` (BlockColors.java:56). */
fun BlockColors.getTintSource(state: BlockState, layer: Int): BlockTintSource = BlockTintSource(this, layer)

/**
 * 26.1.2 `LightmapRenderState` (state/LightmapRenderState.java), the inputs of the 26.1 lightmap shader. The 1.21.11
 * lightmap is computed by a different shader with fewer inputs (LightTexture.updateLightTexture, :133-142): it has a
 * sky light colour and an ambient colour, but no block light tint and no night vision colour.
 */
class LightmapRenderState {
    @JvmField var needsUpdate = false
    @JvmField var blockFactor = 0f
    @JvmField var blockLightTint: Vector3fc = WHITE
    @JvmField var skyFactor = 0f
    @JvmField var skyLightColor: Vector3fc = WHITE
    @JvmField var ambientColor: Vector3fc = WHITE
    @JvmField var brightness = 0f
    @JvmField var darknessEffectScale = 0f
    @JvmField var nightVisionEffectIntensity = 0f
    @JvmField var nightVisionColor: Vector3fc = WHITE
    @JvmField var bossOverlayWorldDarkening = 0f

    companion object {
        @JvmField
        val WHITE: Vector3fc = Vector3f(1f, 1f, 1f)
    }
}
