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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.network;

import io.netty.handler.codec.DecoderException;
import net.ccbluex.liquidbounce.LiquidBounce;
import net.ccbluex.liquidbounce.interfaces.DiscardedPayloadAddition;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(DiscardedPayload.class)
public abstract class MixinDiscardedPayload implements DiscardedPayloadAddition {

    @Unique
    private byte @Nullable [] liquid_bounce$capturedData;

    @Override
    public byte @Nullable [] liquid_bounce$getCapturedData() {
        return liquid_bounce$capturedData;
    }

    @Override
    public void liquid_bounce$setCapturedData(byte @Nullable [] data) {
        this.liquid_bounce$capturedData = data;
    }

    /**
     * For any plugin channel in the {@code figura} namespace, replace the default "skip bytes" codec
     * with one that copies the payload bytes onto the {@link DiscardedPayloadAddition} so that
     * client-side listeners (e.g. {@code ModuleFiguraSnooper}) can decode them.
     *
     * Encoding is symmetric: when a caller stages bytes via {@code liquid_bounce$setCapturedData} and
     * sends a {@code DiscardedPayload} of a {@code figura:*} channel, the codec writes those bytes
     * out, enabling C2S Figura plugin packets to be emitted without registering a typed payload.
     */
    @Inject(method = "codec", at = @At("HEAD"), cancellable = true)
    private static void liquid_bounce$wrapForFigura(Identifier id, int maxLength,
                                                    CallbackInfoReturnable<StreamCodec<FriendlyByteBuf, DiscardedPayload>> cir) {
        if (!"figura".equals(id.getNamespace())) return;
        LiquidBounce.INSTANCE.getLogger().info(
            "[FiguraSnoop][mixin] codec() installed for channel {} maxLength={}", id, maxLength);
        cir.setReturnValue(new StreamCodec<FriendlyByteBuf, DiscardedPayload>() {
            @Override
            public DiscardedPayload decode(FriendlyByteBuf buf) {
                int n = buf.readableBytes();
                LiquidBounce.INSTANCE.getLogger().info(
                    "[FiguraSnoop][mixin] decode {} readableBytes={} maxLength={}", id, n, maxLength);
                if (n < 0 || n > maxLength) {
                    throw new DecoderException("Payload may not be larger than " + maxLength + " bytes");
                }
                byte[] data = new byte[n];
                buf.readBytes(data);
                DiscardedPayload payload = new DiscardedPayload(id);
                ((DiscardedPayloadAddition) (Object) payload).liquid_bounce$setCapturedData(data);
                return payload;
            }

            @Override
            public void encode(FriendlyByteBuf buf, DiscardedPayload payload) {
                byte[] data = ((DiscardedPayloadAddition) (Object) payload).liquid_bounce$getCapturedData();
                int written = (data != null) ? data.length : 0;
                LiquidBounce.INSTANCE.getLogger().info(
                    "[FiguraSnoop][mixin] encode {} writingBytes={}", id, written);
                if (data != null) {
                    buf.writeBytes(data);
                }
            }
        });
    }
}
