/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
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

import net.ccbluex.liquidbounce.compat.core.TypedInstance;
import net.minecraft.core.Holder;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * 1.21.11 only: BlockState implements {@link TypedInstance} as it does on 26.1. {@code typeHolder()} is 1.21.11's
 * {@code getBlockHolder()} (1.21.11 BlockBehaviour.java:528).
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class MixinBlockStateBaseTypedInstance implements TypedInstance<Block> {
    @Shadow
    public abstract Holder<Block> getBlockHolder();

    @Override
    public Holder<Block> typeHolder() {
        return this.getBlockHolder();
    }
}
