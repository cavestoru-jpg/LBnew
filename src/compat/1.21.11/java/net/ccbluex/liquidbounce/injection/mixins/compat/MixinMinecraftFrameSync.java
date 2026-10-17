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
package net.ccbluex.liquidbounce.injection.mixins.compat;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFrameSync;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 1.21.11 only: where FrameSync decides the frame, in place of 26.1's {@code GameRenderer.extract} HEAD hook.
 * <p>
 * On 26.1 the main target is cleared INSIDE {@code GameRenderer.render} (26.1.2 GameRenderer.java:448-453), so
 * cancelling {@code render} also skips the clear and the loop blits the previous frame again. 1.21.11 clears it in
 * {@code Minecraft.runTick} before calling {@code render} (1.21.11 Minecraft.java:1317-1318, the only
 * {@code clearColorAndDepthTextures} in runTick; render :1321, blitToScreen :1326), so a skipped frame would be blitted
 * as a cleared, black one. The frame is therefore decided at that clear, which is skipped together with
 * {@code render} ({@code MixinGameRenderer.hookGameRender} reads {@link ModuleFrameSync#isFrameSkipped()} as on 26.1).
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftFrameSync {

    @WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;ILcom/mojang/blaze3d/textures/GpuTexture;D)V"))
    private boolean hookFrameSyncClear(CommandEncoder encoder, GpuTexture colorTexture, int clearColor, GpuTexture depthTexture, double clearDepth) {
        return !ModuleFrameSync.INSTANCE.startFrame();
    }

}
