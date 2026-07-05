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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.render.feature;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHandChams;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleNebulaChams;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.render.MixinRenderSetupAccessor;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.render.MixinRenderTypeAccessor;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.render.MixinTextureBindingAccessor;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

/**
 * NebulaChams (third-person, held by entities) and HandChams (first-person hand) item support:
 * substitutes the per-quad item render type with a custom shader render type, keyed by the item's
 * atlas texture (so the alpha cutout keeps the item silhouette).
 */
@Mixin(targets = "net.minecraft.client.renderer.feature.ItemFeatureRenderer")
public abstract class MixinItemFeatureRenderer {

    @ModifyExpressionValue(
        method = "renderItem(Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/OutlineBufferSource;Lnet/minecraft/client/renderer/SubmitNodeStorage$ItemSubmit;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo;itemRenderType()Lnet/minecraft/client/renderer/rendertype/RenderType;"
        )
    )
    private RenderType nebulaChamsItem(
        RenderType original,
        @Local(argsOnly = true, ordinal = 0) SubmitNodeStorage.ItemSubmit submit
    ) {
        if (original == null) {
            return original;
        }

        ItemDisplayContext ctx = submit.displayContext();
        boolean firstPerson = ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || ctx == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
        boolean thirdPerson = ctx == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                || ctx == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;

        boolean hand = firstPerson && ModuleHandChams.INSTANCE.getRunning();
        boolean nebula = thirdPerson && ModuleNebulaChams.INSTANCE.getRunning()
                && ModuleNebulaChams.INSTANCE.getTargetItems();
        if (!hand && !nebula) {
            return original;
        }

        // Resolve the item's atlas texture (Sampler0) from the original render type so the cutout matches.
        RenderSetup setup = ((MixinRenderTypeAccessor) original).getState();
        Map<String, Object> bindings = ((MixinRenderSetupAccessor) (Object) setup).liquid_bounce$getTextureBindings();
        Object binding = bindings.get("Sampler0");
        if (binding == null) {
            return original;
        }

        @Nullable Identifier texture = ((MixinTextureBindingAccessor) binding).liquid_bounce$getLocation();
        if (texture == null) {
            return original;
        }

        return hand ? ModuleHandChams.item(texture) : ModuleNebulaChams.item(texture);
    }

}
