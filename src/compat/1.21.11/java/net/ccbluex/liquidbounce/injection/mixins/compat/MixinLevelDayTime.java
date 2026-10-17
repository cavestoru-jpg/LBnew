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

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleCustomAmbience;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 1.21.11 only: CustomAmbience's Time override, in place of the 26.1-only {@code MixinClientClockManager}. 1.21.11
 * has no world clocks ({@code net.minecraft.world.clock} and {@code ClientClockManager} are 26.1-only); its one day
 * time per level is {@code Level.getDayTime()} (1.21.11 Level.java:793-795, {@code return this.levelData.getDayTime();}).
 * <p>
 * Hooked on {@code Level.getDayTime()} limited to the client level, not on {@code ClientLevel.ClientLevelData.getDayTime()}:
 * {@code ClientLevel.tickTime} advances the stored day time through the latter
 * ({@code this.clientLevelData.setDayTime(this.clientLevelData.getDayTime() + 1L)}, ClientLevel.java:333), so a hook
 * there would write the overridden value back into the level data every tick and the real time would be lost after
 * the module is switched off. {@code ClientLevel} does not override {@code getDayTime()}. What reads the time on the
 * client goes through {@code Level.getDayTime()}: the environment attribute timelines are sampled from
 * {@code level::getDayTime} (EnvironmentAttributeSystem.java:58, :61; Timeline.java:76), and the sky reads sun angle,
 * star brightness, moon phase and sky colour from those attributes (SkyRenderer.java:292-299).
 * <p>
 * 26.1 overrides only the overworld clock, read in every dimension; 1.21.11 has a single day time per level (the
 * other dimensions get the overworld's from the server), so the override applies to whichever client level reads it.
 * The value is the same as 26.1's: {@link ModuleCustomAmbience#getWorldClockTime(long)} of the original.
 */
@Mixin(Level.class)
public abstract class MixinLevelDayTime {

    @ModifyReturnValue(method = "getDayTime", at = @At("RETURN"))
    private long injectOverrideDayTime(long original) {
        if (!((Object) this instanceof ClientLevel)) {
            return original;
        }

        return ModuleCustomAmbience.getWorldClockTime(original);
    }

}
