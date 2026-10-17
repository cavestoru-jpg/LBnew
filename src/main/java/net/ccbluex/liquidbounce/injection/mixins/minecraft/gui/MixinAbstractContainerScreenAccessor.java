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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The container's geometry, all `protected` with no getter. An accessor rather than reflection by name: on
 * Minecraft 1.21.11 the production fields carry intermediary names, so `getDeclaredField("leftPos")` finds nothing
 * there, while an accessor is remapped with the rest of the mixins.
 */
@Mixin(AbstractContainerScreen.class)
public interface MixinAbstractContainerScreenAccessor {

    @Accessor("leftPos")
    int liquid_bounce$getLeftPos();

    @Accessor("topPos")
    int liquid_bounce$getTopPos();

    @Accessor("imageWidth")
    int liquid_bounce$getImageWidth();

    @Accessor("imageHeight")
    int liquid_bounce$getImageHeight();

}
