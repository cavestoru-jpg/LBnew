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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.render.special;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleItemChams;
import net.ccbluex.liquidbounce.utils.render.FirstPersonShieldTint;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.ShieldSpecialRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
//? if >=26.1 {
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
//?} else {
/*import net.minecraft.client.model.geom.ModelPart;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ShieldSpecialRenderer.class)
public abstract class MixinShieldSpecialRenderer {

    //? if >=26.1 {
    @WrapOperation(method = "submit(Lnet/minecraft/core/component/DataComponentMap;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIZI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;IIILnet/minecraft/client/resources/model/sprite/SpriteId;Lnet/minecraft/client/resources/model/sprite/SpriteGetter;ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V"))
    private <S> void hookFirstPersonShieldBaseTint(
        SubmitNodeCollector instance, Model<S> model, S state, PoseStack poseStack, int lightCoords, int overlayCoords,
        int tintedColor, SpriteId sprite, SpriteGetter sprites, int outlineColor,
        ModelFeatureRenderer.CrumblingOverlay crumblingOverlay, Operation<Void> original
    ) {
        if (!FirstPersonShieldTint.isRendering()) {
            original.call(
                instance, model, state, poseStack, lightCoords, overlayCoords, tintedColor, sprite, sprites, outlineColor,
                crumblingOverlay
            );
            return;
        }

        int shieldTint = ModuleItemChams.Shield.INSTANCE.applyTint(tintedColor);
        if (ModuleItemChams.Shield.INSTANCE.usesTranslucentTint(tintedColor)) {
            instance.submitModel(
                model, state, poseStack, RenderTypes.entityTranslucentCullItemTarget(sprite.atlasLocation()),
                lightCoords, overlayCoords, shieldTint,
                sprites.get(sprite), outlineColor, crumblingOverlay
            );
            return;
        }

        original.call(
            instance, model, state, poseStack, lightCoords, overlayCoords, shieldTint, sprite, sprites, outlineColor,
            crumblingOverlay
        );
    }
    //?} else {
    /*// 1.21.11 has no SpriteId submitModel here: a plain shield is two model parts (handle, plate), and its foil is the
    // hasFoil flag of the plate, drawn with this same tint by ModelPartFeatureRenderer, so this hook covers both 26.1
    // hooks for a shield without patterns. The base and glint of a patterned shield go through BannerRenderer.submitPatterns.
    @WrapOperation(method = "submit(Lnet/minecraft/core/component/DataComponentMap;Lnet/minecraft/world/item/ItemDisplayContext;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIZI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModelPart(Lnet/minecraft/client/model/geom/ModelPart;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IILnet/minecraft/client/renderer/texture/TextureAtlasSprite;ZZILnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;I)V"))
    private void hookFirstPersonShieldBaseTint(
        SubmitNodeCollector instance, ModelPart modelPart, PoseStack poseStack, RenderType renderType, int lightCoords,
        int overlayCoords, TextureAtlasSprite sprite, boolean sheeted, boolean hasFoil, int tintedColor,
        ModelFeatureRenderer.CrumblingOverlay crumblingOverlay, int outlineColor, Operation<Void> original
    ) {
        if (FirstPersonShieldTint.isRendering()) {
            if (ModuleItemChams.Shield.INSTANCE.usesTranslucentTint(tintedColor)) {
                renderType = RenderTypes.itemEntityTranslucentCull(sprite.atlasLocation());
            }
            tintedColor = ModuleItemChams.Shield.INSTANCE.applyTint(tintedColor);
        }

        original.call(
            instance, modelPart, poseStack, renderType, lightCoords, overlayCoords, sprite, sheeted, hasFoil, tintedColor,
            crumblingOverlay, outlineColor
        );
    }
    *///?}

    //? if >=26.1 {
    @WrapOperation(method = "submit(Lnet/minecraft/core/component/DataComponentMap;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIZI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V"))
    private <S> void hookFirstPersonShieldGlintTint(
        SubmitNodeCollector instance, Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
        int lightCoords, int overlayCoords, int tintedColor, TextureAtlasSprite sprite, int outlineColor,
        ModelFeatureRenderer.CrumblingOverlay crumblingOverlay, Operation<Void> original
    ) {
        original.call(
            instance, model, state, poseStack, renderType, lightCoords, overlayCoords,
            FirstPersonShieldTint.isRendering()
                ? ModuleItemChams.Shield.INSTANCE.applyTint(tintedColor)
                : tintedColor,
            sprite, outlineColor, crumblingOverlay
        );
    }
    //?}

}
