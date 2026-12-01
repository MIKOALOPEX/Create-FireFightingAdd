package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseBlock;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseBlockEntity;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseConnections;
import com.mikoalopex.createfirefightingadd.content.blocks.fire_hose.FireHoseItemHandler;
import com.simibubi.create.content.equipment.wrench.WrenchItem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Client presentation and input suppression for the waiting state.
 *
 * <p>The waiting state reuses the shapes of the original hose-placement
 * preview from {@link FireHoseItemHandler}, but the roles are explicit: the
 * selected source keeps a red anchor box and the hovered target gets the same
 * dust trail and a green box while the target is valid (red while invalid).
 * Only a red cancel line is drawn by the HUD while waiting.</p>
 */
@EventBusSubscriber(modid = CreateFireFightingAdd.MODID, value = Dist.CLIENT)
public final class HoseRepositionClient {
    private HoseRepositionClient() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!HoseRepositionClientState.active())
            return;

        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            HoseRepositionClientState.reset();
            return;
        }

        // The shared NBT value is authoritative for the selected mode.
        HoseWrenchClientState.refreshMode(player);
        if (HoseWrenchClientState.mode() != HoseWrenchMode.REPOSITION
            || wrenchHand(player) == null) {
            cancelAndNotify();
            return;
        }

        Level level = minecraft.level;
        BlockPos sourcePos = HoseRepositionClientState.sourcePos();
        if (!level.isLoaded(sourcePos))
            return;
        if (!(level.getBlockEntity(sourcePos) instanceof FireHoseBlockEntity source)
            || !HoseWrenchTargets.isHosePort(level.getBlockState(sourcePos))) {
            cancelAndNotify();
            return;
        }
        if (minecraft.screen != null)
            return;

        Direction sourceFacing = level.getBlockState(sourcePos).getValue(FireHoseBlock.FACING);
        FireHoseItemHandler.renderAnchor(level, sourcePos, sourceFacing,
            FireHoseItemHandler.repositionSourceColor());

        BlockHitResult hit = blockHit(minecraft);
        if (hit == null)
            return;

        BlockPos clickedPos = hit.getBlockPos();
        Direction face = hit.getDirection();
        boolean targetIsEndpoint = level.getBlockEntity(clickedPos) instanceof FireHoseBlockEntity
            || level.getBlockState(clickedPos).getBlock() instanceof FireHoseBlock;
        BlockPos targetPos = targetIsEndpoint ? clickedPos : clickedPos.relative(face);

        int color = FireHoseItemHandler.repositionTargetColor(
            targetIsValid(level, source, sourcePos, targetPos, targetIsEndpoint));
        FireHoseItemHandler.renderLinkTarget(level, sourcePos, sourceFacing, hit, targetIsEndpoint, color);
    }

    /**
     * Cancels the prediction only. The native use packet is still sent, so the
     * server can select, confirm, or cancel with its own hit vector.
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof LocalPlayer player))
            return;
        if (player.isSpectator() || !player.mayBuild())
            return;

        // While waiting, every block click is consumed even if the player
        // switched to another item; the server clears the pending source in
        // that case instead of letting the item change the world.
        if (HoseRepositionClientState.active()) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        if (!(event.getItemStack().getItem() instanceof WrenchItem))
            return;
        // The mode may have been chosen or shared by the other hose-wrench mod.
        HoseWrenchClientState.refreshMode(player);
        if (HoseWrenchClientState.mode() != HoseWrenchMode.REPOSITION || player.isShiftKeyDown())
            return;
        BlockState state = event.getLevel().getBlockState(event.getPos());
        if (!HoseWrenchTargets.isHosePort(state))
            return;
        // Selecting a source must not let Create rotate or recover materials.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (!(event.getEntity() instanceof LocalPlayer player))
            return;
        if (!HoseRepositionClientState.active())
            return;
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        // Shift + use in the air has no block event; send the server cancel
        // explicitly so the waiting state clears as it does on a block.
        if (player.isShiftKeyDown())
            cancelAndNotify();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onUseItemKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isUseItem() || event.isCanceled() || !HoseRepositionClientState.active())
            return;
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.screen != null)
            return;
        if (player.isShiftKeyDown()) {
            cancelAndNotify();
            event.setCanceled(true);
        }
    }

    /** Sends one cancel request; the state is cleared first so it cannot repeat. */
    public static void cancelAndNotify() {
        if (!HoseRepositionClientState.active())
            return;
        HoseRepositionClientState.reset();
        if (Minecraft.getInstance().getConnection() != null)
            PacketDistributor.sendToServer(new HoseRepositionCancelC2SPacket());
    }

    private static boolean targetIsValid(Level level, FireHoseBlockEntity source,
            BlockPos sourcePos, BlockPos targetPos, boolean targetIsEndpoint) {
        if (targetIsEndpoint || targetPos.equals(sourcePos))
            return false;
        if (!level.isInWorldBounds(targetPos) || !level.isLoaded(targetPos))
            return false;
        if (level.getBlockState(targetPos).getBlock() instanceof FireHoseBlock)
            return false;
        if (!level.getBlockState(targetPos).canBeReplaced())
            return false;
        FireHoseBlockEntity partner = source.getPairedHose();
        if (source.getFireHosePartnerPos() != null) {
            if (partner == null)
                return false;
            if (partner.getBlockPos().equals(targetPos))
                return false;
            return FireHoseConnections.isWithinRangeFrom(level, targetPos, partner);
        }
        return true;
    }

    private static BlockHitResult blockHit(Minecraft minecraft) {
        if (!(minecraft.hitResult instanceof BlockHitResult hit)
            || hit.getType() != HitResult.Type.BLOCK)
            return null;
        return hit;
    }

    private static InteractionHand wrenchHand(Player player) {
        if (player.getMainHandItem().getItem() instanceof WrenchItem)
            return InteractionHand.MAIN_HAND;
        if (player.getOffhandItem().getItem() instanceof WrenchItem)
            return InteractionHand.OFF_HAND;
        return null;
    }
}
