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
package net.ccbluex.liquidbounce.compat.blaze3d;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import org.jspecify.annotations.Nullable;

/**
 * 1.21.11 only. 26.1 lights the GUI with its own white 1x1 {@code UiLightmap} (26.1.2 UiLightmap.java,
 * {@code setPixel(0, 0, -1)}; GameRenderer {@code useUiLightmap} around the GUI pass), so CustomLightmap's
 * {@code SingleColor}, which clears the WORLD lightmap to one colour, never reaches GUI text or items there. 1.21.11
 * has one {@code LightTexture} for both (TextureSetup / RenderSetup bind it for GUI text and items). So when the
 * compat {@code MixinLightTextureLightmap} has cleared it for the world, the compat {@code MixinGameRendererUiLightmap}
 * clears it to white once the level is drawn and before the GUI is; the next frame's {@code updateLightTexture}
 * clears it to the colour again before the world samples it.
 */
public final class UiLightmapReset {

    private static @Nullable GpuTexture pending;

    private UiLightmapReset() {
    }

    /** The world lightmap was cleared to a custom colour this frame. */
    public static void markCustomCleared(GpuTexture lightmap) {
        pending = lightmap;
    }

    /** After the level pass: give the GUI the white lightmap 26.1's UiLightmap is. */
    public static void restoreForGui() {
        GpuTexture lightmap = pending;
        if (lightmap == null) {
            return;
        }
        pending = null;
        if (!lightmap.isClosed()) {
            RenderSystem.getDevice().createCommandEncoder().clearColorTexture(lightmap, -1);
        }
    }

}
