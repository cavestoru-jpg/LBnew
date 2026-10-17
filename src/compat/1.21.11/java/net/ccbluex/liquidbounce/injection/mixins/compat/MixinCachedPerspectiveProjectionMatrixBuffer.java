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

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleAspect;
import net.minecraft.client.renderer.CachedPerspectiveProjectionMatrixBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 1.21.11 only: the part of 26.1's {@code MixinProjection} (ModuleAspect) that is not the world projection.
 * <p>
 * On 26.1 that mixin divides the {@code width} handed to every {@code Projection.setupPerspective}; its callers in
 * 26.1.2 are the world camera (Camera.java:112), the hand (GameRenderer.java:755) and the title-screen panorama
 * (CubeMap.java:52). 1.21.11 has no {@code Projection}. Its world projection is {@code GameRenderer.getProjectionMatrix}
 * (hooked in MixinGameRenderer's 1.21.11 branch); the hand and the panorama both build theirs here:
 * GameRenderer's {@code hud3dProjectionMatrixBuffer} (1.21.11 GameRenderer.java:150, used at :796-800) and CubeMap's
 * {@code projectionMatrixUbo} (1.21.11 CubeMap.java:39, :45). Those are the only two instances in the 1.21.11 sources.
 * <p>
 * {@code getBuffer} rebuilds the matrix only when width, height or fov change (CachedPerspectiveProjectionMatrixBuffer.java:33),
 * so a new aspect divisor alone would never reach the GPU. 26.1's {@code Projection.setupPerspective} compares the
 * already divided width (Projection.java:22-36) and does rebuild, so the cached width is invalidated here when the
 * divisor changes.
 */
@Mixin(CachedPerspectiveProjectionMatrixBuffer.class)
public abstract class MixinCachedPerspectiveProjectionMatrixBuffer {

    @Shadow
    private int width;

    /**
     * The divisor the cached matrix was built with; 0 until the first {@code getBuffer} (ModuleAspect's multiplier is
     * at least 0.01, so 0 never matches).
     */
    @Unique
    private float liquidbounce$aspectDivisor;

    @Inject(method = "getBuffer", at = @At("HEAD"))
    private void liquidbounce$invalidateOnAspectChange(int windowWidth, int windowHeight, float fov,
                                                      CallbackInfoReturnable<GpuBufferSlice> cir) {
        float divisor = ModuleAspect.INSTANCE.getRunning() ? ModuleAspect.getRatioMultiplier() : 1.0F;
        if (divisor != this.liquidbounce$aspectDivisor) {
            this.liquidbounce$aspectDivisor = divisor;
            // forces createProjectionMatrix on this call (CachedPerspectiveProjectionMatrixBuffer.java:33-34)
            this.width = -1;
        }
    }

    /**
     * The aspect argument of {@code createProjectionMatrix}'s single {@code Matrix4f.perspective(FFFF)}
     * (CachedPerspectiveProjectionMatrixBuffer.java:50, bc @24). Dividing it equals 26.1's division of the width.
     */
    @ModifyArg(method = "createProjectionMatrix", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;", remap = false), index = 1)
    private float liquidbounce$hookAspectRatio(float aspectRatio) {
        return aspectRatio / this.liquidbounce$aspectDivisor;
    }

}
