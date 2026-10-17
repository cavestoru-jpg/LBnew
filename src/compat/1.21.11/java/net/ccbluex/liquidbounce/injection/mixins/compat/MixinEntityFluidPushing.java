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
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.PlayerFluidCollisionCheckEvent;
import net.ccbluex.liquidbounce.features.module.modules.movement.ModuleNoPush;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 1.21.11 only: the two hooks of the 26.1-only {@code MixinEntityFluidInteraction}. 1.21.11 has no
 * {@code EntityFluidInteraction}; its whole per-fluid pass is
 * {@code Entity.updateFluidHeightAndDoFluidPushing(TagKey, double)} (1.21.11 Entity.java:3559-3624), called once for
 * WATER (:1527) and once for LAVA (:1520). It measures the height, accumulates the current from
 * {@code FluidState.getFlow} (:3588, the only call in the method) and applies it through the only
 * {@code setDeltaMovement} call in the method (:3618), then stores the height (:3621).
 * <p>
 * Upstream's 1.21.11 form cancelled the whole method at HEAD and returned false; that also skipped the height
 * ({@code fluidHeight.put}, :3621) and the in-fluid result, so the player was not in the fluid at all. 26.1 skips
 * only the push ({@code EntityFluidInteraction.applyCurrentTo}), and so does the condition here.
 */
@Mixin(Entity.class)
public abstract class MixinEntityFluidPushing {

    /**
     * 26.1: {@code applyCurrentTo} HEAD cancel. NoSlow Fluid cancels {@link PlayerFluidCollisionCheckEvent} to drop
     * the current's push on the local player; the height, the in-fluid state and swimming are untouched.
     * <p>
     * Unlike 26.1 the event is posted only when there is a push to apply ({@code vec3.length() > 0.0}, :3602), not
     * on every in-fluid tick; its only listener ({@code NoSlowFluid}) is stateless.
     */
    @WrapWithCondition(method = "updateFluidHeightAndDoFluidPushing", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
    private boolean hookFluidMovement(Entity instance, Vec3 deltaMovement, @Local(argsOnly = true) TagKey<Fluid> fluid) {
        if ((Object) this != Minecraft.getInstance().player) {
            return true;
        }

        var event = EventManager.INSTANCE.callEvent(new PlayerFluidCollisionCheckEvent(fluid));
        return !event.isCancelled();
    }

    /**
     * NoPush Liquids: the local player's current is catlean's flow (vanilla's minus the horizontal part, the
     * falling-column pull kept), see {@link ModuleNoPush#liquidFlow}. Only this entity's own pass is touched, never
     * the shared {@code getFlow}.
     */
    @WrapOperation(method = "updateFluidHeightAndDoFluidPushing", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/material/FluidState;getFlow(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 hookNoPushInLiquids(FluidState instance, BlockGetter level, BlockPos pos, Operation<Vec3> original) {
        if ((Object) this != Minecraft.getInstance().player || !ModuleNoPush.ignoresLiquids()) {
            return original.call(instance, level, pos);
        }

        Vec3 flow = ModuleNoPush.liquidFlow(level, pos, instance);
        return flow != null ? flow : original.call(instance, level, pos);
    }

}
