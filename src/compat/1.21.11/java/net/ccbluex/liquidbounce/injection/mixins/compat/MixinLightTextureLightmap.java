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

import com.mojang.blaze3d.textures.GpuTexture;
import net.ccbluex.liquidbounce.compat.blaze3d.LightmapRenderState;
import net.ccbluex.liquidbounce.compat.blaze3d.UiLightmapReset;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleCustomAmbience;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Vector3fc;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 1.21.11 only: what 26.1's {@code MixinLightmap} does to {@code net.minecraft.client.renderer.Lightmap}, done to
 * 1.21.11's {@code LightTexture} (26.1 split it into Lightmap + LightmapRenderStateExtractor; 1.21.11 has the one class).
 * <ul>
 *     <li>The lightmap texture is created copiable, for ModuleItemChams.Lightmap (1.21.11 LightTexture.java:60, bc @40,
 *     the same {@code GpuDevice.createTexture(String, int, ...)} descriptor as 26.1's Lightmap.java:43).</li>
 *     <li>{@code CustomLightmap}'s editor runs before the dirty check, like 26.1's injection before the
 *     {@code needsUpdate} read (here the {@code updateLightTexture} field read, LightTexture.java:89, bc @1).
 *     {@code SingleColor} clears the texture and cancels the update, as on 26.1.</li>
 *     <li>{@code Custom} edits a {@code LightmapRenderState} on 26.1, the inputs of the 26.1 lightmap shader
 *     (BlockLightTint, SkyLightColor, AmbientColor, NightVisionColor). The 1.21.11 shader has only SkyLightColor and
 *     AmbientColor (the 8th and 9th std140 values, LightTexture.java:141-142, bc @466 / @471), so those two are applied
 *     by replacing the argument of the matching {@code putVec3} when the editor set them. BlockLightTint and
 *     NightVisionColor have no 1.21.11 input and are dropped. AmbientColor also means something else there: 26.1's
 *     shader adds it as the base colour, 1.21.11's mixes towards it by the dimension's ambient light factor (0 in the
 *     overworld) and vanilla feeds it the End flash tint.</li>
 * </ul>
 * The editor gets a scratch {@code LightmapRenderState} (the compat class): {@code Custom} only writes it, and a field
 * still holding the {@link LightmapRenderState#WHITE} instance afterwards counts as "not set" ({@code Custom} assigns
 * fresh vectors, ModuleCustomAmbience.kt).
 */
@NullMarked
@Mixin(LightTexture.class)
public abstract class MixinLightTextureLightmap {

    @Shadow
    @Final
    private GpuTexture texture;

    @Unique
    private @Nullable LightmapRenderState liquidbounce$editorState;

    @Unique
    private @Nullable Vector3fc liquidbounce$skyLightColor;

    @Unique
    private @Nullable Vector3fc liquidbounce$ambientColor;

    /**
     * @see net.ccbluex.liquidbounce.features.module.modules.render.ModuleItemChams.Lightmap
     */
    @ModifyArg(
        method = "<init>",
        at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/GpuDevice;createTexture(Ljava/lang/String;ILcom/mojang/blaze3d/textures/TextureFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;"),
        index = 1
    )
    private int makeTextureCopiable(int usage) {
        return usage | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;
    }

    @Inject(
        method = "updateLightTexture(F)V",
        at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/LightTexture;updateLightTexture:Z", opcode = Opcodes.GETFIELD),
        cancellable = true
    )
    private void injectCustomClearColor(float partialTicks, CallbackInfo ci) {
        this.liquidbounce$skyLightColor = null;
        this.liquidbounce$ambientColor = null;

        ModuleCustomAmbience.CustomLightmap customLightmap = ModuleCustomAmbience.CustomLightmap.INSTANCE;
        if (!customLightmap.getRunning()) {
            return;
        }

        LightmapRenderState state = this.liquidbounce$editorState;
        if (state == null) {
            state = new LightmapRenderState();
            this.liquidbounce$editorState = state;
        }
        state.skyLightColor = LightmapRenderState.WHITE;
        state.ambientColor = LightmapRenderState.WHITE;

        if (customLightmap.getMode().getActiveMode().edit(this.texture, state)) {
            // the texture now holds the custom colour; the GUI gets white again after the level pass
            UiLightmapReset.markCustomCleared(this.texture);
            ci.cancel();
            return;
        }

        if (state.skyLightColor != LightmapRenderState.WHITE) {
            this.liquidbounce$skyLightColor = state.skyLightColor;
        }
        if (state.ambientColor != LightmapRenderState.WHITE) {
            this.liquidbounce$ambientColor = state.ambientColor;
        }
    }

    /** SkyLightColor, the first {@code putVec3} of updateLightTexture (LightTexture.java:141, bc @466). */
    @ModifyArg(
        method = "updateLightTexture(F)V",
        at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/buffers/Std140Builder;putVec3(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/buffers/Std140Builder;", ordinal = 0),
        index = 0
    )
    private Vector3fc customSkyLightColor(Vector3fc original) {
        Vector3fc color = this.liquidbounce$skyLightColor;
        return color != null ? color : original;
    }

    /** AmbientColor, the second {@code putVec3} of updateLightTexture (LightTexture.java:142, bc @471). */
    @ModifyArg(
        method = "updateLightTexture(F)V",
        at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/buffers/Std140Builder;putVec3(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/buffers/Std140Builder;", ordinal = 1),
        index = 0
    )
    private Vector3fc customAmbientColor(Vector3fc original) {
        Vector3fc color = this.liquidbounce$ambientColor;
        return color != null ? color : original;
    }

}
