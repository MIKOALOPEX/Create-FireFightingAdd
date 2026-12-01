package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import org.jetbrains.annotations.Nullable;

import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseBlock;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseBlockEntity;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseRelocation;
import com.simibubi.create.content.equipment.wrench.WrenchItem;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Waiting-state authority for the reposition wrench mode.
 *
 * <p>All transitions stay on the server: a right-click selects a port, a
 * right-click on a free target confirms the move, Shift + use or a mode change
 * cancels. While waiting, the native wrench and ordinary block use are both
 * consumed, so no rotation, copycat recovery or other block interaction can
 * run before the move.</p>
 *
 * <p>The shared {@code CreateAddHoseRelocationOwner} persistent-data marker is
 * the cross-mod mutex. Create: Powertrain reads the same key and value, so only
 * one mod can hold a pending relocation at a time.</p>
 */
public final class HoseRepositionServer {
    private static final HoseRepositionTracker TRACKER = new HoseRepositionTracker();

    private HoseRepositionServer() {
    }

    /**
     * @return {@code true} when the click belongs to the reposition flow and
     *         must not fall through to the native wrench or block interaction
     */
    public static boolean handleBlockUse(PlayerInteractEvent.RightClickBlock event, ServerPlayer player) {
        // A foreign owner means the other hose-wrench mod owns the gesture.
        // Drop our stale mirror without touching that mod's marker, and only
        // consume clicks on our own ports so the other mod's port stays usable.
        if (HoseRelocationOwnership.isOwnedByOther(player)) {
            if (TRACKER.isWaiting(player.getUUID()))
                cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
            return consumeOurPortClick(event, player);
        }

        HoseRepositionTracker.Pending pending = TRACKER.get(player.getUUID());
        if (pending != null) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            // The interacting stack must still be the wrench. Using another
            // item consumes the click and leaves the relocation flow instead
            // of silently moving a port.
            if (!(event.getItemStack().getItem() instanceof WrenchItem)) {
                cancel(player, HoseRepositionTracker.CancelReason.WRENCH_REMOVED, true);
                return true;
            }
            if (shouldCancel(player, pending, event.getLevel())
                || !HoseRelocationOwnership.claim(player)) {
                cancel(player, HoseRepositionTracker.CancelReason.SHIFT_USE, true);
                return true;
            }

            Level level = event.getLevel();
            BlockState clickedState = level.getBlockState(event.getPos());
            // Re-clicking a port, including the selected one, never confirms:
            // a second endpoint must not be overwritten by accident.
            if (clickedState.getBlock() instanceof FireHoseBlock)
                return true;

            Direction face = event.getFace();
            if (face == null)
                return true;

            FireHoseRelocation.Result result =
                FireHoseRelocation.relocate(player, level, pending, event.getPos(), face);
            if (result == FireHoseRelocation.Result.SUCCESS)
                cancel(player, HoseRepositionTracker.CancelReason.TARGET_CONFIRMED, true);
            else if (isTerminal(result))
                cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
            return true;
        }

        if (HoseWrenchState.get(player) != HoseWrenchMode.REPOSITION)
            return false;
        if (player.isShiftKeyDown() || player.isSpectator() || !player.mayBuild())
            return false;
        if (!(event.getItemStack().getItem() instanceof WrenchItem))
            return false;

        BlockState state = event.getLevel().getBlockState(event.getPos());
        if (!HoseWrenchTargets.isHosePort(state))
            return false;

        // The mode owns the click even when the source is not movable yet;
        // otherwise a rejected selection would rotate the port unexpectedly.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);

        FireHoseRelocation.Result result =
            FireHoseRelocation.canSelect(player, event.getLevel(), event.getPos());
        if (result != FireHoseRelocation.Result.SUCCESS)
            return true;

        if (!(event.getLevel().getBlockEntity(event.getPos()) instanceof FireHoseBlockEntity source))
            return true;
        // Claim only after every source rule passed, so a rejected selection
        // never blocks the other mod's pending relocation.
        if (!HoseRelocationOwnership.claim(player))
            return true;

        HoseRepositionTracker.Pending selected = new HoseRepositionTracker.Pending(
            event.getLevel().dimension(),
            event.getPos().immutable(),
            source.getFireHoseEndpointId(),
            source.getFireHosePartnerEndpointId(),
            source.getFireHosePartnerPos() != null);
        TRACKER.begin(player.getUUID(), selected);
        sendState(player, true, event.getPos());
        return true;
    }

    /**
     * Intercepts a right-click that has no block target. Shift + use cancels;
     * an ordinary air click is consumed but keeps waiting for a real target.
     */
    public static boolean handleAirUse(PlayerInteractEvent.RightClickItem event, ServerPlayer player) {
        HoseRepositionTracker.Pending pending = TRACKER.get(player.getUUID());
        if (pending == null)
            return false;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        if (HoseRelocationOwnership.isOwnedByOther(player)) {
            cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
            return true;
        }
        if (!(event.getItemStack().getItem() instanceof WrenchItem)) {
            cancel(player, HoseRepositionTracker.CancelReason.WRENCH_REMOVED, true);
            return true;
        }
        if (shouldCancel(player, pending, player.level()))
            cancel(player, HoseRepositionTracker.CancelReason.SHIFT_USE, true);
        return true;
    }

    /**
     * Server-side validity sweep. A pending source, and therefore the shared
     * owner marker, is dropped when the player changes mode, drops the wrench,
     * changes dimension, or the source stops being a valid port.
     *
     * <p>Source interaction distance is deliberately not checked here. After
     * selecting a port the player may walk to the destination; the target's
     * own interaction distance, build permission and the hose length limit are
     * still enforced when the confirmation is applied.</p>
     */
    public static void onPlayerTick(ServerPlayer player) {
        HoseRepositionTracker.Pending pending = TRACKER.get(player.getUUID());
        if (pending == null)
            return;

        if (HoseRelocationOwnership.isOwnedByOther(player)) {
            // The other mod took ownership; drop our mirror, never its marker.
            cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
            return;
        }
        // A marker lost while our session is live is re-claimed as ours.
        if (!HoseRelocationOwnership.claim(player)) {
            cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
            return;
        }

        Level level = player.level();
        boolean sourceLoaded = level.isLoaded(pending.sourcePos());
        FireHoseBlockEntity source = sourceLoaded
            && level.getBlockEntity(pending.sourcePos()) instanceof FireHoseBlockEntity hose
            ? hose : null;
        boolean valid = isSourceStillValid(
            player.isSpectator(),
            player.mayBuild(),
            holdsWrench(player),
            HoseWrenchState.get(player),
            level.dimension().equals(pending.dimension()),
            sourceLoaded,
            source != null,
            source != null && source.getFireHoseEndpointId().equals(pending.endpointId()),
            source != null && HoseWrenchTargets.isHosePort(level.getBlockState(pending.sourcePos())));
        if (!valid)
            cancel(player, HoseRepositionTracker.CancelReason.SOURCE_INVALID, true);
    }

    /**
     * Pure waiting-state source rule shared by the live tick and the
     * standalone regression check.
     *
     * <p>It intentionally has no player-distance input: the player may move
     * away from the selected source, so distance must never cancel the
     * pending relocation. The source still has to exist, stay loaded, keep its
     * endpoint identity and remain a hose port; target reach, build permission
     * and the hose length limit are enforced on confirmation.</p>
     */
    public static boolean isSourceStillValid(boolean spectator, boolean mayBuild,
            boolean holdingWrench, HoseWrenchMode mode, boolean sameDimension, boolean sourceLoaded,
            boolean sourcePresent, boolean endpointMatches, boolean sourceIsPort) {
        return !spectator
            && mayBuild
            && holdingWrench
            && mode == HoseWrenchMode.REPOSITION
            && sameDimension
            && sourceLoaded
            && sourcePresent
            && endpointMatches
            && sourceIsPort;
    }

    /** Packet-driven cancel for gestures without a use event. */
    public static void onClientCancel(ServerPlayer player) {
        cancel(player, HoseRepositionTracker.CancelReason.CLIENT_CANCEL, true);
    }

    public static void onModeChanged(ServerPlayer player, HoseWrenchMode mode) {
        if (mode != HoseWrenchMode.REPOSITION)
            cancel(player, HoseRepositionTracker.CancelReason.MODE_CHANGE, true);
    }

    public static void onLogin(ServerPlayer player) {
        TRACKER.cancel(player.getUUID(), HoseRepositionTracker.CancelReason.SERVER_RESET);
        HoseRelocationOwnership.release(player);
        // Always clear the client mirror; a reconnect must not resume a stale preview.
        sendState(player, false, BlockPos.ZERO);
    }

    public static void onRespawn(ServerPlayer player) {
        cancel(player, HoseRepositionTracker.CancelReason.SERVER_RESET, true);
    }

    public static void onClone(ServerPlayer player, Player original) {
        TRACKER.cancel(player.getUUID(), HoseRepositionTracker.CancelReason.SERVER_RESET);
        if (original != null)
            TRACKER.cancel(original.getUUID(), HoseRepositionTracker.CancelReason.SERVER_RESET);
        HoseRelocationOwnership.release(player);
        if (original != null)
            HoseRelocationOwnership.release(original);
    }

    public static void onLogout(ServerPlayer player) {
        TRACKER.cancel(player.getUUID(), HoseRepositionTracker.CancelReason.PLAYER_LOGOUT);
        // Logout must free the shared marker, but only when this mod owns it.
        HoseRelocationOwnership.release(player);
    }

    /**
     * Pure cancellation predicate shared by the live handler and the
     * standalone regression check. Every true branch only forgets the waiting
     * entry; no world state is passed in or changed here.
     */
    public static boolean shouldCancelForInput(boolean shiftDown, boolean spectator, boolean mayBuild,
            HoseWrenchMode mode, boolean holdingWrench, boolean sameDimension) {
        return shiftDown
            || spectator
            || !mayBuild
            || mode != HoseWrenchMode.REPOSITION
            || !holdingWrench
            || !sameDimension;
    }

    private static boolean shouldCancel(ServerPlayer player, HoseRepositionTracker.Pending pending,
            Level level) {
        return shouldCancelForInput(
            player.isShiftKeyDown(),
            player.isSpectator(),
            player.mayBuild(),
            HoseWrenchState.get(player),
            holdsWrench(player),
            level.dimension().equals(pending.dimension()));
    }

    private static boolean consumeOurPortClick(PlayerInteractEvent.RightClickBlock event,
            ServerPlayer player) {
        if (HoseWrenchState.get(player) != HoseWrenchMode.REPOSITION
            || player.isSpectator()
            || !player.mayBuild()
            || !(event.getItemStack().getItem() instanceof WrenchItem))
            return false;
        if (!HoseWrenchTargets.isHosePort(event.getLevel().getBlockState(event.getPos())))
            return false;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        return true;
    }

    private static boolean holdsWrench(ServerPlayer player) {
        ItemStack main = player.getMainHandItem();
        ItemStack off = player.getOffhandItem();
        return main.getItem() instanceof WrenchItem || off.getItem() instanceof WrenchItem;
    }

    /**
     * Terminal failures cannot be retried against the same source. Target
     * failures keep the waiting state so the player can pick another face.
     */
    private static boolean isTerminal(FireHoseRelocation.Result result) {
        return switch (result) {
            case FORBIDDEN, DIMENSION_MISMATCH, SOURCE_MISSING, SOURCE_CHANGED, SOURCE_BUSY,
                SOURCE_MANAGED, PARTNER_MISSING, PARTNER_MOVING -> true;
            default -> false;
        };
    }

    private static void cancel(ServerPlayer player, HoseRepositionTracker.CancelReason reason,
            boolean notifyClient) {
        HoseRepositionTracker.Pending removed = TRACKER.cancel(player.getUUID(), reason);
        // The shared marker is released only when this mod owns it.
        HoseRelocationOwnership.release(player);
        if (removed != null && notifyClient)
            sendState(player, false, BlockPos.ZERO);
    }

    private static void sendState(ServerPlayer player, boolean active, @Nullable BlockPos sourcePos) {
        PacketDistributor.sendToPlayer(player, new HoseRepositionStateS2CPacket(
            active, active && sourcePos != null ? sourcePos : BlockPos.ZERO));
    }
}
