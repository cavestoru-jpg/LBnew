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

import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.io.resourceToString
import org.lwjgl.opengl.GL20

/**
 * Hawen-style raw GL program. Loads VSH+FSH from resources, compiles and links once,
 * exposes setUniform helpers. Lives outside the mc/blaze3d render engine on purpose -
 * we want hawen's exact pixel output, not LB's rounded-rect pipeline.
 */
@Suppress("TooManyFunctions")
class HawenShader private constructor(
    val name: String,
    val programId: Int,
    private val attributeLocations: Map<String, Int>,
) {
    private val uniformCache = HashMap<String, Int>()

    fun bind() {
        GL20.glUseProgram(programId)
    }

    fun unbind() {
        GL20.glUseProgram(0)
    }

    fun attribute(attr: String): Int =
        attributeLocations[attr]
            ?: error("Shader '$name' has no attribute '$attr' (have: ${attributeLocations.keys})")

    private fun loc(name: String): Int =
        uniformCache.getOrPut(name) { GL20.glGetUniformLocation(programId, name) }

    fun setUniformf(name: String, x: Float): HawenShader {
        GL20.glUniform1f(loc(name), x); return this
    }

    fun setUniformf(name: String, x: Float, y: Float): HawenShader {
        GL20.glUniform2f(loc(name), x, y); return this
    }

    fun setUniformf(name: String, x: Float, y: Float, z: Float): HawenShader {
        GL20.glUniform3f(loc(name), x, y, z); return this
    }

    fun setUniformf(name: String, x: Float, y: Float, z: Float, w: Float): HawenShader {
        GL20.glUniform4f(loc(name), x, y, z, w); return this
    }

    fun setUniformf(name: String, vec: FloatArray): HawenShader {
        when (vec.size) {
            1 -> GL20.glUniform1f(loc(name), vec[0])
            2 -> GL20.glUniform2f(loc(name), vec[0], vec[1])
            3 -> GL20.glUniform3f(loc(name), vec[0], vec[1], vec[2])
            4 -> GL20.glUniform4f(loc(name), vec[0], vec[1], vec[2], vec[3])
            else -> error("Unsupported uniform vec size ${vec.size} for '$name'")
        }
        return this
    }

    fun setUniformi(name: String, x: Int): HawenShader {
        GL20.glUniform1i(loc(name), x); return this
    }

    fun setUniformb(name: String, value: Boolean): HawenShader {
        GL20.glUniform1i(loc(name), if (value) 1 else 0); return this
    }

    fun setUniformMat4(name: String, matrix: FloatArray): HawenShader {
        require(matrix.size == 16) { "mat4 uniform '$name' needs 16 floats, got ${matrix.size}" }
        GL20.glUniformMatrix4fv(loc(name), false, matrix)
        return this
    }

    fun delete() {
        GL20.glDeleteProgram(programId)
    }

    companion object {
        private const val SHADER_DIR = "/assets/liquidbounce/hawen/shaders"

        /**
         * Compile-and-link a hawen shader from `${SHADER_DIR}/${vshName}.vsh`
         * and `${SHADER_DIR}/${fshName}.fsh`.
         *
         * @param attributes attribute name -> bind location. Bound *before* link so
         *                   our VAO can use fixed slots.
         */
        fun load(name: String, vshName: String, fshName: String, attributes: Map<String, Int>): HawenShader {
            val vsh = compile("$SHADER_DIR/$vshName.vsh", GL20.GL_VERTEX_SHADER)
            val fsh = compile("$SHADER_DIR/$fshName.fsh", GL20.GL_FRAGMENT_SHADER)
            val program = GL20.glCreateProgram()
            GL20.glAttachShader(program, vsh)
            GL20.glAttachShader(program, fsh)

            for ((attr, idx) in attributes) {
                GL20.glBindAttribLocation(program, idx, attr)
            }

            GL20.glLinkProgram(program)
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0) {
                val log = GL20.glGetProgramInfoLog(program, 4096)
                GL20.glDeleteProgram(program)
                error("Hawen shader '$name' link failed:\n$log")
            }
            GL20.glDetachShader(program, vsh)
            GL20.glDetachShader(program, fsh)
            GL20.glDeleteShader(vsh)
            GL20.glDeleteShader(fsh)

            logger.info("Hawen shader '$name' compiled (program=$program)")
            return HawenShader(name, program, attributes)
        }

        private fun compile(resourcePath: String, type: Int): Int {
            val source = resourceToString(resourcePath)
            val shader = GL20.glCreateShader(type)
            GL20.glShaderSource(shader, source)
            GL20.glCompileShader(shader)
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
                val log = GL20.glGetShaderInfoLog(shader, 4096)
                GL20.glDeleteShader(shader)
                error("Hawen shader compile failed for $resourcePath:\n$log")
            }
            return shader
        }
    }
}
