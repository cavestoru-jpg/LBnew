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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.render;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@NullMarked
@Mixin(RenderSetup.class)
public interface MixinRenderSetupAccessor {

    @Accessor
    RenderSetup.OutlineProperty getOutlineProperty();

    /**
     * The internal `Map<String, TextureBinding>` (TextureBinding is package-private). Values can be cast
     * to {@link MixinTextureBindingAccessor} to read the bound texture {@code location()} Identifier -
     * used by NebulaChams to rebuild an item render type from the original's atlas texture.
     */
    @Accessor("textures")
    Map<String, Object> liquid_bounce$getTextureBindings();

}
