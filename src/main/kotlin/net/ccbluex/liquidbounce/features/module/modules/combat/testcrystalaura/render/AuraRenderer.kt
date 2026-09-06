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
package net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.render

import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.RenderSettings
import net.ccbluex.liquidbounce.render.FULL_BOX
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * World overlay of TestCrystalAura's current plan: the block the next crystal will be placed on, the block
 * an obsidian base will be placed at and the hitbox of the crystal that will be attacked.
 *
 * Pure rendering, mirrors no vanilla logic. Block boxes follow the ModuleAirPlace idiom
 * (`ModuleAirPlace.kt:139-147`); the world-space attack box is anchored at its min corner so the vertex
 * coordinates stay float-precise far from the origin (`ModuleItemRadius.kt:676-684`).
 */
object AuraRenderer {

    /**
     * Draws the planned placement block, the planned base block and the attack target box (all nullable).
     * Does nothing when [RenderSettings.box] is off or nothing is planned.
     */
    fun render(
        event: WorldRenderEvent,
        placePos: BlockPos?,
        basePos: BlockPos?,
        attackBox: AABB?,
        settings: RenderSettings,
    ) {
        if (!settings.box) return
        if (placePos == null && basePos == null && attackBox == null) return

        val fill = settings.fillColor
        val outline = settings.outlineColor
        renderEnvironmentForWorld(event.matrixStack) {
            if (placePos != null) {
                drawBlock(placePos, fill, outline)
            }
            if (basePos != null) {
                drawBlock(basePos, fill.alpha(fill.a / 2), outline)
            }
            if (attackBox != null) {
                drawWorldBox(attackBox, outline)
            }
        }
    }

    /** Full block cube at [pos] with the given face and outline colours. */
    private fun WorldRenderEnvironment.drawBlock(pos: BlockPos, fill: Color4b, outline: Color4b) {
        withPositionRelativeToCamera(pos) {
            drawBox(FULL_BOX, faceColor = fill, outlineColor = outline)
        }
    }

    /** Outline of a world-space [box], translated so its min corner is the local origin. */
    private fun WorldRenderEnvironment.drawWorldBox(box: AABB, outline: Color4b) {
        val origin = Vec3(box.minX, box.minY, box.minZ)
        withPositionRelativeToCamera(origin) {
            drawBox(box.move(-origin.x, -origin.y, -origin.z), faceColor = null, outlineColor = outline)
        }
    }
}
