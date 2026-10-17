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

import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.platform.DepthTestFunction
import java.util.Optional

/*
 * 1.21.11 only. 26.1 replaced the separate blend / colour-write / depth calls of RenderPipeline.Builder
 * with two records (com.mojang.blaze3d.pipeline.ColorTargetState and DepthStencilState, 26.1.2
 * RenderPipeline.java:262-275). src/main is written against those; on 1.21.11 the imports of the three
 * 26.1 classes are pointed here (stonecutter.gradle.kts, movedClasses) and the builder calls below turn
 * them back into the 1.21.11 builder calls (1.21.11 RenderPipeline.java:303-359).
 */

/** Mirror of 26.1.2 `com.mojang.blaze3d.platform.CompareOp`. */
enum class CompareOp {
    ALWAYS_PASS,
    LESS_THAN,
    LESS_THAN_OR_EQUAL,
    EQUAL,
    NOT_EQUAL,
    GREATER_THAN_OR_EQUAL,
    GREATER_THAN,
    NEVER_PASS;

    /**
     * 1.21.11 knows five depth functions (DepthTestFunction.java). ALWAYS_PASS maps to NO_DEPTH_TEST, which
     * also stops depth writes on 1.21.11 (GL writes depth only with the test enabled) - see
     * [withDepthStencilState]. NOT_EQUAL, GREATER_THAN_OR_EQUAL and NEVER_PASS have no 1.21.11 counterpart.
     */
    fun toDepthTestFunction(): DepthTestFunction = when (this) {
        ALWAYS_PASS -> DepthTestFunction.NO_DEPTH_TEST
        LESS_THAN -> DepthTestFunction.LESS_DEPTH_TEST
        LESS_THAN_OR_EQUAL -> DepthTestFunction.LEQUAL_DEPTH_TEST
        EQUAL -> DepthTestFunction.EQUAL_DEPTH_TEST
        GREATER_THAN -> DepthTestFunction.GREATER_DEPTH_TEST
        NOT_EQUAL, GREATER_THAN_OR_EQUAL, NEVER_PASS ->
            error("CompareOp.$this has no depth test function on Minecraft 1.21.11")
    }
}

/** Mirror of 26.1.2 `com.mojang.blaze3d.pipeline.ColorTargetState` (record). */
@JvmRecord
data class ColorTargetState(val blendFunction: Optional<BlendFunction>, val writeMask: Int) {
    constructor(blendFunction: BlendFunction) : this(Optional.of(blendFunction), WRITE_ALL)

    fun writeRed() = writeMask and WRITE_RED != 0
    fun writeGreen() = writeMask and WRITE_GREEN != 0
    fun writeBlue() = writeMask and WRITE_BLUE != 0
    fun writeAlpha() = writeMask and WRITE_ALPHA != 0

    companion object {
        const val WRITE_RED = 1
        const val WRITE_GREEN = 2
        const val WRITE_BLUE = 4
        const val WRITE_ALPHA = 8
        const val WRITE_COLOR = 7
        const val WRITE_ALL = 15
        const val WRITE_NONE = 0

        @JvmField
        val DEFAULT = ColorTargetState(Optional.empty(), WRITE_ALL)
    }
}

/** Mirror of 26.1.2 `com.mojang.blaze3d.pipeline.DepthStencilState` (record). */
@JvmRecord
data class DepthStencilState(
    val depthTest: CompareOp,
    val writeDepth: Boolean,
    val depthBiasScaleFactor: Float,
    val depthBiasConstant: Float,
) {
    constructor(depthTest: CompareOp, depthWrite: Boolean) : this(depthTest, depthWrite, 0.0F, 0.0F)

    companion object {
        @JvmField
        val DEFAULT = DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true)
    }
}

/**
 * 26.1.2 `withColorTargetState`. 1.21.11 writes the colour channels as one switch (RGB) plus alpha
 * (`withColorWrite(color, alpha)`), so a mask that splits R, G and B cannot be expressed.
 */
fun RenderPipeline.Builder.withColorTargetState(state: ColorTargetState): RenderPipeline.Builder {
    state.blendFunction.ifPresentOrElse({ withBlend(it) }, { withoutBlend() })
    val rgb = state.writeMask and ColorTargetState.WRITE_COLOR
    require(rgb == 0 || rgb == ColorTargetState.WRITE_COLOR) {
        "Colour write mask ${state.writeMask} splits RGB, which Minecraft 1.21.11 cannot express"
    }
    return withColorWrite(rgb != 0, state.writeAlpha())
}

/**
 * 26.1.2 `withDepthStencilState(DepthStencilState)`. ALWAYS_PASS with depth writes has no 1.21.11 form (26.1 writes
 * with GL_ALWAYS; 1.21.11's NO_DEPTH_TEST disables the test and with it the writes), so it fails at build time
 * instead of drawing differently.
 */
fun RenderPipeline.Builder.withDepthStencilState(state: DepthStencilState): RenderPipeline.Builder {
    require(!(state.depthTest == CompareOp.ALWAYS_PASS && state.writeDepth)) {
        "Depth test ALWAYS_PASS with depth writes cannot be expressed on Minecraft 1.21.11"
    }
    withDepthTestFunction(state.depthTest.toDepthTestFunction())
    withDepthWrite(state.writeDepth)
    return withDepthBias(state.depthBiasScaleFactor, state.depthBiasConstant)
}

/**
 * 26.1.2 `withDepthStencilState(Optional)`. Empty = no depth state at all on 26.1 (no test, no write,
 * RenderPipeline.java:383 builds it as null); on 1.21.11 that is NO_DEPTH_TEST without depth writes.
 */
fun RenderPipeline.Builder.withDepthStencilState(state: Optional<DepthStencilState>): RenderPipeline.Builder =
    state.map { withDepthStencilState(it) }.orElseGet {
        withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
        withDepthWrite(false)
    }

/**
 * Gives a pipeline that never got a depth state - not from a snippet, not from its own builder calls - the 26.1
 * meaning of that: no depth test and no depth writes (26.1.2 RenderPipeline.java:383 builds it as null). 1.21.11
 * would otherwise build it with LEQUAL and depth writes (1.21.11 RenderPipeline.java:479, :484). A depth setting
 * that is present (also only the write flag, as in 1.21.11's DEBUG_FILLED_SNIPPET) is left alone. The two Optionals
 * are widened for this (access widener, 1.21.11).
 *
 * TRAP: on 26.1 `RenderPipelines.ENTITY_SNIPPET` and `LINES_SNIPPET` carry `DepthStencilState.DEFAULT` (LEQUAL, writes;
 * 26.1.2 RenderPipelines.java:88, :162), on 1.21.11 they carry no depth state at all. A pipeline built on them that
 * sets no depth of its own therefore gets NO depth here, unlike on 26.1. Every current one sets it explicitly
 * (ModuleChams, LinesWithWidth); a new one must too.
 */
fun RenderPipeline.Builder.noDepthUnlessSet(): RenderPipeline.Builder {
    if (depthTestFunction.isEmpty && writeDepth.isEmpty) {
        withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
        withDepthWrite(false)
    }
    return this
}
