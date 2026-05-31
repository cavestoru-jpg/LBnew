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

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30

/**
 * Singleton VAO+VBO for hawen quad submission.
 *
 * Each draw uploads four `(x, y, u, v)` vertices and emits TRIANGLE_STRIP. UV is fixed
 * at the standard `(0,0)-(1,1)` range; position is recomputed per call.
 *
 * Attribute slots match [HawenShader] bind locations: 0 = Position, 1 = UV.
 *
 * Lazily initialised on first draw - GL functions only work on the render thread, so
 * we avoid touching them at class init.
 */
object HawenQuad {

    private const val ATTR_POSITION = 0
    private const val ATTR_UV = 1
    private const val FLOATS_PER_VERTEX = 4 // x, y, u, v
    private const val VERTEX_COUNT = 4

    private var vao = 0
    private var vbo = 0
    private val buffer = BufferUtils.createFloatBuffer(VERTEX_COUNT * FLOATS_PER_VERTEX)

    private fun lazyInit() {
        if (vao != 0) return

        vao = GL30.glGenVertexArrays()
        vbo = GL15.glGenBuffers()

        GL30.glBindVertexArray(vao)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo)
        GL15.glBufferData(
            GL15.GL_ARRAY_BUFFER,
            (VERTEX_COUNT * FLOATS_PER_VERTEX * java.lang.Float.BYTES).toLong(),
            GL15.GL_DYNAMIC_DRAW,
        )

        val stride = FLOATS_PER_VERTEX * java.lang.Float.BYTES
        GL20.glVertexAttribPointer(ATTR_POSITION, 2, GL11.GL_FLOAT, false, stride, 0L)
        GL20.glEnableVertexAttribArray(ATTR_POSITION)
        GL20.glVertexAttribPointer(ATTR_UV, 2, GL11.GL_FLOAT, false, stride, (2L * java.lang.Float.BYTES))
        GL20.glEnableVertexAttribArray(ATTR_UV)

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL30.glBindVertexArray(0)
    }

    val attributeBindings: Map<String, Int> = mapOf(
        "Position" to ATTR_POSITION,
        "UV" to ATTR_UV,
    )

    /**
     * Draw a quad over `[x, y, x+w, y+h]` using the currently bound shader. Caller is
     * responsible for `bind()` + setting all uniforms before calling.
     *
     * Vertex order matches hawen `BUFFER.begin(GL_QUADS, POSITION_TEX)`:
     * `(x, y), (x, y+h), (x+w, y+h), (x+w, y)` -> emitted as TRIANGLE_STRIP
     * `tl, bl, tr, br` to keep winding consistent.
     */
    fun draw(shader: HawenShader, x: Float, y: Float, width: Float, height: Float) {
        lazyInit()

        shader.setUniformMat4("ProjMat", guiOrthoMatrix())
        shader.setUniformMat4("ModelViewMat", modelViewMatrix())

        buffer.clear()
        // top-left
        buffer.put(x).put(y).put(0f).put(0f)
        // bottom-left
        buffer.put(x).put(y + height).put(0f).put(1f)
        // top-right
        buffer.put(x + width).put(y).put(1f).put(0f)
        // bottom-right
        buffer.put(x + width).put(y + height).put(1f).put(1f)
        buffer.flip()

        val prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
        val prevVbo = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)

        GL30.glBindVertexArray(vao)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo)
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, buffer)

        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, VERTEX_COUNT)

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevVbo)
        GL30.glBindVertexArray(prevVao)
    }

    private val PROJ_SCRATCH = Matrix4f()
    private val MV_SCRATCH = Matrix4f()
    private val PROJ_BUFFER = FloatArray(16)
    private val MV_BUFFER = FloatArray(16)

    private fun guiOrthoMatrix(): FloatArray {
        val window = Minecraft.getInstance().window
        val w = window.guiScaledWidth.toFloat()
        val h = window.guiScaledHeight.toFloat()
        // mc GUI ortho: left=0, right=w, top=0, bottom=h, near=1000, far=21000
        PROJ_SCRATCH.identity().setOrtho(0f, w, h, 0f, 1000f, 21000f)
        PROJ_SCRATCH.get(PROJ_BUFFER)
        return PROJ_BUFFER
    }

    private fun modelViewMatrix(): FloatArray {
        val live = RenderSystem.getModelViewMatrix()
        if (live != null) {
            MV_SCRATCH.set(live)
        } else {
            MV_SCRATCH.identity()
        }
        MV_SCRATCH.translate(0f, 0f, -2000f)
        MV_SCRATCH.get(MV_BUFFER)
        return MV_BUFFER
    }
}
