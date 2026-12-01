package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import net.minecraft.core.BlockPos;

/**
 * Client mirror of the server's pending relocation.
 *
 * <p>The server owns the decision. The client only renders the waiting state
 * after the server acknowledges a selected source, so a rejected selection
 * never leaves a stray preview or suppresses a normal wrench click.</p>
 */
public final class HoseRepositionClientState {
    private static boolean active;
    private static BlockPos sourcePos = BlockPos.ZERO;

    private HoseRepositionClientState() {
    }

    public static void acceptServerState(boolean serverActive, BlockPos serverSourcePos) {
        active = serverActive && serverSourcePos != null;
        sourcePos = active ? serverSourcePos.immutable() : BlockPos.ZERO;
    }

    public static void reset() {
        active = false;
        sourcePos = BlockPos.ZERO;
    }

    public static boolean active() {
        return active;
    }

    public static BlockPos sourcePos() {
        return sourcePos;
    }
}
