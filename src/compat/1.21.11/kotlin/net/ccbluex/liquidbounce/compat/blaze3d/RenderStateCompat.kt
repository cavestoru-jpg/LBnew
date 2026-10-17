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

package net.ccbluex.liquidbounce.compat.blaze3d

import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.buffers.Std140Builder
import com.mojang.blaze3d.systems.GpuDevice
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.OutlineBufferSource
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.client.renderer.state.LevelRenderState
import net.minecraft.client.resources.model.AtlasManager
import net.minecraft.client.resources.model.ModelManager
import org.joml.Matrix4f
import org.lwjgl.system.MemoryStack

/*
 * 1.21.11 only: 26.1 render-state API src/main uses. 26.1 moved the projection out of the cached
 * Cached{Ortho,Perspective}ProjectionMatrixBuffer pair into Projection + ProjectionMatrixBuffer, and bundled the
 * per-frame states into GameRenderState; the 1.21.11 equivalents are built on the same GPU calls.
 */

/**
 * 26.1.2 `GpuDevice.isZZeroToOne` (GpuDevice.java:212). 1.21.11 has no backend switch and never enables
 * glClipControl (not called anywhere in its sources), so clip-space depth is OpenGL's default -1..1.
 */
val GpuDevice.isZZeroToOne: Boolean
    get() = false

/**
 * The part of 26.1.2 `GameRenderState` (state/GameRenderState.java:11) src/main reads. On 1.21.11 the level render
 * state is owned by GameRenderer itself (GameRenderer.java:140, :209).
 */
class GameRenderState(@JvmField val levelRenderState: LevelRenderState)

/** 26.1.2 `GameRenderer.getGameRenderState()` (GameRenderer.java:205). */
val GameRenderer.gameRenderState: GameRenderState
    get() = GameRenderState(levelRenderState)

/**
 * 26.1.2 `FeatureRenderDispatcher(storage, modelManager, buffers, atlases, outline, crumbling, font, gameRenderState)`.
 * 1.21.11 takes the block render dispatcher in the model manager's place and no game render state.
 */
fun FeatureRenderDispatcher(
    submitNodeStorage: SubmitNodeStorage,
    modelManager: ModelManager,
    bufferSource: MultiBufferSource.BufferSource,
    atlasManager: AtlasManager,
    outlineBufferSource: OutlineBufferSource,
    crumblingBufferSource: MultiBufferSource.BufferSource,
    font: Font,
    gameRenderState: GameRenderState,
): FeatureRenderDispatcher = FeatureRenderDispatcher(
    submitNodeStorage,
    Minecraft.getInstance().blockRenderer,
    bufferSource,
    atlasManager,
    outlineBufferSource,
    crumblingBufferSource,
    font,
)

/** 26.1.2 `net.minecraft.client.renderer.Projection` (Projection.java), field for field. */
class Projection {
    private var projectionType = ProjectionType.PERSPECTIVE
    private var zNear = 0f
    private var zFar = 0f
    private var perspectiveFov = 0f
    private var width = 0f
    private var height = 0f
    private var orthoInvertY = false
    private var isMatrixDirty = false
    private val matrix = Matrix4f()
    private var matrixVersion = -1L

    fun setupPerspective(zNear: Float, zFar: Float, fov: Float, width: Float, height: Float) {
        if (projectionType != ProjectionType.PERSPECTIVE || this.zNear != zNear || this.zFar != zFar ||
            perspectiveFov != fov || this.width != width || this.height != height
        ) {
            isMatrixDirty = true
            projectionType = ProjectionType.PERSPECTIVE
            this.zNear = zNear
            this.zFar = zFar
            perspectiveFov = fov
            this.width = width
            this.height = height
        }
    }

    fun setupOrtho(zNear: Float, zFar: Float, width: Float, height: Float, invertY: Boolean) {
        if (projectionType != ProjectionType.ORTHOGRAPHIC || this.zNear != zNear || this.zFar != zFar ||
            this.width != width || this.height != height || orthoInvertY != invertY
        ) {
            isMatrixDirty = true
            projectionType = ProjectionType.ORTHOGRAPHIC
            this.zNear = zNear
            this.zFar = zFar
            perspectiveFov = 0f
            this.width = width
            this.height = height
            orthoInvertY = invertY
        }
    }

    fun setSize(width: Float, height: Float) {
        isMatrixDirty = true
        this.width = width
        this.height = height
    }

    fun getMatrix(dest: Matrix4f): Matrix4f {
        if (!isMatrixDirty) {
            return dest.set(matrix)
        }
        isMatrixDirty = false
        matrixVersion++
        val zZeroToOne = RenderSystem.getDevice().isZZeroToOne
        return if (projectionType == ProjectionType.PERSPECTIVE) {
            dest.set(matrix.setPerspective(perspectiveFov * (Math.PI / 180.0).toFloat(), width / height, zNear, zFar, zZeroToOne))
        } else {
            dest.set(
                matrix.setOrtho(
                    0f, width,
                    if (orthoInvertY) height else 0f,
                    if (orthoInvertY) 0f else height,
                    zNear, zFar, zZeroToOne
                )
            )
        }
    }

    fun getMatrixVersion(): Long = if (isMatrixDirty) matrixVersion + 1L else matrixVersion

    fun zNear() = zNear
    fun zFar() = zFar
    fun width() = width
    fun height() = height
    fun fov() = perspectiveFov
    fun invertY() = orthoInvertY
}

/**
 * 26.1.2 `net.minecraft.client.renderer.ProjectionMatrixBuffer` (ProjectionMatrixBuffer.java), on the same GPU calls
 * 1.21.11's CachedOrthoProjectionMatrixBuffer makes (buffer usage 136, PROJECTION_MATRIX_UBO_SIZE, Std140).
 */
class ProjectionMatrixBuffer(name: String) : AutoCloseable {
    private val buffer: GpuBuffer = RenderSystem.getDevice()
        .createBuffer({ "Camera projection matrix UBO $name" }, 136, RenderSystem.PROJECTION_MATRIX_UBO_SIZE.toLong())
    private val bufferSlice: GpuBufferSlice = buffer.slice(0L, RenderSystem.PROJECTION_MATRIX_UBO_SIZE.toLong())
    private var lastUploadedProjection: Projection? = null
    private var projectionMatrixVersion = -1L
    private val tempMatrix = Matrix4f()

    fun getBuffer(projection: Projection): GpuBufferSlice {
        if (lastUploadedProjection === projection && projection.getMatrixVersion() == projectionMatrixVersion) {
            return bufferSlice
        }
        lastUploadedProjection = projection
        projectionMatrixVersion = projection.getMatrixVersion()
        return writeBuffer(projection.getMatrix(tempMatrix))
    }

    fun getBuffer(projectionMatrix: Matrix4f): GpuBufferSlice {
        lastUploadedProjection = null
        projectionMatrixVersion = -1L
        return writeBuffer(projectionMatrix)
    }

    private fun writeBuffer(projectionMatrix: Matrix4f): GpuBufferSlice {
        MemoryStack.stackPush().use { stack ->
            val bytes = Std140Builder.onStack(stack, RenderSystem.PROJECTION_MATRIX_UBO_SIZE).putMat4f(projectionMatrix).get()
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), bytes)
        }
        return bufferSlice
    }

    override fun close() {
        buffer.close()
    }
}
