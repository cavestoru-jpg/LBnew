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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.render.entity.layers;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleNebulaChams;
import net.ccbluex.liquidbounce.interfaces.EntityRenderStateAddition;
import net.ccbluex.liquidbounce.utils.combat.CombatExtensionsKt;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * NebulaChams armor support: substitutes the armor {@code armorCutoutNoCull} render type with the
 * nebula render type so the worn equipment is filled with the same model-space nebula as the body.
 * Armor uses {@code DefaultVertexFormat.ENTITY}, so the entity-based pipeline is reused as-is.
 */
@Mixin(targets = "net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer")
public abstract class MixinEquipmentLayerRenderer {

    @WrapOperation(
        method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/rendertype/RenderTypes;armorCutoutNoCull(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;"
        )
    )
    private RenderType nebulaChamsArmor(
        Identifier texture, Operation<RenderType> original,
        @Local(argsOnly = true, ordinal = 0) Object renderState
    ) {
        if (ModuleNebulaChams.INSTANCE.getRunning() && ModuleNebulaChams.INSTANCE.getTargetArmor()
                && renderState instanceof EntityRenderStateAddition addition) {
            Entity entity = addition.liquid_bounce$getEntity();
            if (CombatExtensionsKt.shouldBeShown(entity)) {
                return ModuleNebulaChams.armor(texture);
            }
        }

        return original.call(texture);
    }

}
