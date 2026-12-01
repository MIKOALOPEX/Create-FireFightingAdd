package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Server-owned waiting state for one selected hose port per player.
 *
 * <p>This class deliberately has no level or block references. Cancelling can
 * therefore only forget the pending entry; it cannot mutate the world. The
 * relocation itself is performed by {@code FireHoseRelocation} and runs only
 * after an explicit target confirmation.</p>
 */
public final class HoseRepositionTracker {
    public enum CancelReason {
        SHIFT_USE,
        MODE_CHANGE,
        WRENCH_REMOVED,
        PLAYER_LOGOUT,
        SOURCE_INVALID,
        SERVER_RESET,
        CLIENT_CANCEL,
        TARGET_CONFIRMED
    }

    /**
     * @param connected          whether the source had a partner when selected
     * @param partnerEndpointId  the partner identity at selection time, for change detection
     */
    public record Pending(ResourceKey<Level> dimension, BlockPos sourcePos, UUID endpointId,
                          @Nullable UUID partnerEndpointId, boolean connected) {
        public Pending {
            if (dimension == null || sourcePos == null || endpointId == null)
                throw new IllegalArgumentException("A pending relocation needs a dimension, position and endpoint");
        }
    }

    private final Map<UUID, Pending> pending = new HashMap<>();

    public void begin(UUID playerId, Pending value) {
        if (playerId == null || value == null)
            return;
        pending.put(playerId, value);
    }

    @Nullable
    public Pending get(UUID playerId) {
        return playerId == null ? null : pending.get(playerId);
    }

    public boolean isWaiting(UUID playerId) {
        return get(playerId) != null;
    }

    /**
     * Forgets the waiting state. The reason is recorded for callers that want
     * diagnostics; the method never performs a world action.
     *
     * @return the removed entry, or {@code null} when nothing was waiting
     */
    @Nullable
    public Pending cancel(UUID playerId, CancelReason reason) {
        if (playerId == null)
            return null;
        return pending.remove(playerId);
    }

    public void clear() {
        pending.clear();
    }
}
