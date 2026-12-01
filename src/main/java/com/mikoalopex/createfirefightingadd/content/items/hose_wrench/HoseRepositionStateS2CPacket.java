package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Authoritative waiting-state echo. {@code active} is false for a cleared or
 * rejected selection, in which case the position is {@link BlockPos#ZERO}.
 */
public record HoseRepositionStateS2CPacket(boolean active, BlockPos sourcePos) implements CustomPacketPayload {
    public static final Type<HoseRepositionStateS2CPacket> TYPE =
        new Type<>(CreateFireFightingAdd.path("hose_reposition_state"));

    public static final StreamCodec<RegistryFriendlyByteBuf, HoseRepositionStateS2CPacket> STREAM_CODEC =
        StreamCodec.composite(
            ByteBufCodecs.BOOL, HoseRepositionStateS2CPacket::active,
            BlockPos.STREAM_CODEC, HoseRepositionStateS2CPacket::sourcePos,
            HoseRepositionStateS2CPacket::new);

    public static HoseRepositionStateS2CPacket cleared() {
        return new HoseRepositionStateS2CPacket(false, BlockPos.ZERO);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
