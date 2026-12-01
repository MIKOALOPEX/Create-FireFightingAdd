package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;
import com.simibubi.create.content.equipment.wrench.WrenchItem;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Server authority for the hose-port toolbar.
 *
 * <p>Rotation is deliberately absent here. It stays on the ordinary Create
 * wrench path, so {@code onWrenched} runs exactly once and keeps Create's
 * copycat-removal ordering. The thickness action is taken from the native
 * {@link PlayerInteractEvent.RightClickBlock}: the event's own hit vector is
 * passed to {@code cycleSize}, which preserves Sable sub-level coordinates and
 * avoids a second, custom raycast.</p>
 */
@EventBusSubscriber(modid = CreateFireFightingAdd.MODID)
public final class HoseWrenchServer {
    private HoseWrenchServer() {
    }

    public static void onMode(ServerPlayer player, int modeId) {
        if (!HoseWrenchMode.isValid(modeId)) {
            sync(player);
            return;
        }
        HoseWrenchMode mode = HoseWrenchMode.byId(modeId);
        HoseWrenchState.set(player, mode);
        HoseRepositionServer.onModeChanged(player, mode);
        sync(player);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (event.isCanceled()) {
            return;
        }
        // Reposition owns the click both while selecting and while waiting.
        // Its handler consumes the event so the native wrench and ordinary
        // block use never run in the same interaction.
        if (HoseRepositionServer.handleBlockUse(event, player)) {
            return;
        }
        if (player.isSpectator() || player.isShiftKeyDown() || !player.mayBuild()) {
            return;
        }
        if (!(event.getItemStack().getItem() instanceof WrenchItem)) {
            return;
        }
        if (HoseWrenchState.get(player) != HoseWrenchMode.SIZE) {
            return;
        }

        BlockState state = event.getLevel().getBlockState(event.getPos());
        if (!HoseWrenchTargets.isHosePort(state)) {
            return;
        }
        if (!(state.getBlock() instanceof HoseWrenchSizeCyclable cyclable)) {
            return;
        }

        // event.getHitVec() already contains the server-side hit for this
        // connection, including Sable's sub-level projection.
        UseOnContext context = new UseOnContext(player, event.getHand(), event.getHitVec());
        cyclable.cycleSize(state, context);

        // SIZE owns the click: never let the same click fall through to the
        // default wrench rotation.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    @SubscribeEvent
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (event.getEntity() instanceof ServerPlayer player && !event.isCanceled()) {
            HoseRepositionServer.handleAirUse(event, player);
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Pre event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HoseRepositionServer.onPlayerTick(player);
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HoseRepositionServer.onLogin(player);
            sync(player);
        }
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HoseRepositionServer.onRespawn(player);
            sync(player);
        }
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HoseWrenchState.set(player, HoseWrenchState.get(event.getOriginal()));
            HoseRepositionServer.onClone(player, event.getOriginal());
        }
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            // A pending source belongs to the old dimension; keep the server
            // and client from showing a target preview in the new one.
            HoseRepositionServer.onRespawn(player);
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HoseRepositionServer.onLogout(player);
        }
    }

    private static void sync(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player,
            new HoseWrenchModeS2CPacket(HoseWrenchState.get(player).ordinal()));
    }
}
