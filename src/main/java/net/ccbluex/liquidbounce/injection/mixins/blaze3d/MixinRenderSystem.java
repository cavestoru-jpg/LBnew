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

package net.ccbluex.liquidbounce.injection.mixins.blaze3d;

import com.mojang.blaze3d.TracyFrameCapture;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHandChams;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleNebulaChams;
import net.ccbluex.liquidbounce.render.ClientTesselator;
import net.ccbluex.liquidbounce.render.GrowableMappableRingBuffer;
import net.ccbluex.liquidbounce.render.utils.RenderingDebug;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public abstract class MixinRenderSystem {

    @Inject(method = "flipFrame", at = @At("RETURN"))
    private static void onFlipFrame(TracyFrameCapture tracyFrameCapture, CallbackInfo ci) {
        RenderingDebug.flipFrame();
        ClientTesselator.Shared.clear();
        GrowableMappableRingBuffer.cleanup();

        // Safe point (no active render pass) to (re)write the chams UBOs.
        ModuleNebulaChams.updateNebulaUbo();
        ModuleHandChams.updateHandUbo();
    }

    /**
     * Binds the chams custom UBOs onto every render pass that declares them. The entity/item batch
     * renderer only binds a fixed set of default uniforms, so this is how the custom uniforms reach
     * the deferred draws. Pipelines that don't declare a uniform ignore it. Only binds (never writes)
     * - the buffers are written in {@link #onFlipFrame} outside of any pass.
     */
    @Inject(method = "bindDefaultUniforms", at = @At("TAIL"))
    private static void bindChamsUniforms(RenderPass renderPass, CallbackInfo ci) {
        if (ModuleNebulaChams.INSTANCE.getRunning()) {
            GpuBufferSlice slice = ModuleNebulaChams.nebulaUboSlice();
            if (slice != null) {
                renderPass.setUniform("NebulaChamsData", slice);
            }
        }
        if (ModuleHandChams.INSTANCE.getRunning()) {
            GpuBufferSlice slice = ModuleHandChams.handUboSlice();
            if (slice != null) {
                renderPass.setUniform("HandChamsData", slice);
            }
        }
    }

}
