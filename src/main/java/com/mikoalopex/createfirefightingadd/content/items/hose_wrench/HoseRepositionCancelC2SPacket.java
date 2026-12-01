package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client-initiated cancellation for gestures that have no block hit, such as
 * scrolling to another mode, switching away from the wrench, or opening a
 * screen. Cancelling never changes the world.
 */
public record HoseRepositionCancelC2SPacket() implements CustomPacketPayload {
    public static final Type<HoseRepositionCancelC2SPacket> TYPE =
        new Type<>(CreateFireFightingAdd.path("hose_reposition_cancel"));

    public static final StreamCodec<RegistryFriendlyByteBuf, HoseRepositionCancelC2SPacket> STREAM_CODEC =
        StreamCodec.unit(new HoseRepositionCancelC2SPacket());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
