/*
 * Copyright (c) The Simulated Team / The Creators of Aeronautics
 * Portions of this software use code from Simulated (dev.simulated_team.simulated),
 * licensed under the MIT License.
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 */

package com.mikoalopex.createfirefightingadd.content.blocks.fire_hose;

import com.mikoalopex.createfirefightingadd.integration.sable.SableStructureCompat;
import net.createmod.catnip.outliner.Outliner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Client-side state machine for selecting and placing fire-hose endpoints.
 */
public class FireHoseItemHandler {

    public static final FireHoseItemHandler INSTANCE = new FireHoseItemHandler();

    public static final int SUCCESS_LIME = 0x70FF33;
    public static final int NUH_UH_RED = 0xFF5555;

    /** Ordinary hose placement keeps its original green anchor. */
    public static int placementAnchorColor() {
        return SUCCESS_LIME;
    }

    /**
     * Preview colours for the waiting relocation. The selected source is red
     * and a valid pending target is green; keeping the roles in one place
     * prevents the two markers from being rendered with inverted colours.
     */
    public static int repositionSourceColor() {
        return NUH_UH_RED;
    }

    public static int repositionTargetColor(boolean targetValid) {
        return targetValid ? SUCCESS_LIME : NUH_UH_RED;
    }

    public BlockPos linkPos;
    public Direction linkDirection;
    private int placementCooldown;

    public boolean tryStartPlacement(UseOnContext context) {
        if (placementCooldown > 0) return false;

        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return false;
        Level level = player.level();
        Direction dir = context.getClickedFace();
        BlockPos pos = context.getClickedPos();
        BlockPos relative = pos.relative(dir);

        if (this.linkPos != null)
            return false;

        // Secondary use against a hose is reserved for placing another endpoint beside it.
        if (!context.isSecondaryUseActive() && level.getBlockEntity(pos) instanceof FireHoseBlockEntity) {
            selectEndpoint(level, pos);
            return true;
        }

        if (!testPlacementAndSendError(level, relative, pos, dir))
            return false;

        PacketDistributor.sendToServer(PlaceFireHosePacket.placeEndpoint(pos, dir, context.getHand()));
        this.linkPos = relative;
        this.linkDirection = dir;
        this.placementCooldown = 2;
        return true;
    }

    public boolean onUse(int action) {
        if (placementCooldown > 0)
            return false;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return false;
        Level level = player.level();

        if (action == GLFW.GLFW_PRESS) {
            InteractionHand hand = getHandOrNull(player);
            if (hand == null) {
                reset(true);
                return false;
            }

            if (this.linkPos != null) {
                if (player.isShiftKeyDown()) {
                    player.swing(hand);
                    reset(true);
                    return true;
                }
            }

            HitResult clientHit = Minecraft.getInstance().hitResult;
            if (clientHit instanceof BlockHitResult hit
                    && hit.getType() != HitResult.Type.MISS
                    && this.linkPos != null) {
                Direction dir = hit.getDirection();
                BlockPos pos = hit.getBlockPos();
                boolean targetIsEndpoint = level.getBlockEntity(pos) instanceof FireHoseBlockEntity;

                BlockPos childCenter = targetIsEndpoint ? pos : pos.relative(dir);
                BlockPos parentCenter = this.linkPos;

                if (testExceedsRange(level, childCenter, parentCenter)) {
                    sendMessage("out_of_range", NUH_UH_RED);
                    return false;
                }

                if (parentCenter.equals(childCenter)) {
                    sendMessage("same_block", NUH_UH_RED);
                    return false;
                }

                if (!targetIsEndpoint && !testPlacementAndSendError(level, childCenter, pos, dir))
                    return false;

                player.swing(hand);
                if (targetIsEndpoint) {
                    PacketDistributor.sendToServer(PlaceFireHosePacket.connectExisting(
                            this.linkPos, pos, hand));
                } else {
                    PacketDistributor.sendToServer(PlaceFireHosePacket.placeAndConnect(
                            this.linkPos, pos, dir, hand));
                }
                reset(false);
                return true;
            }
        }

        return false;
    }

    private boolean testExceedsRange(Level level, BlockPos childPos, BlockPos parentPos) {
        return !FireHoseConnections.isWithinRange(level, childPos, parentPos);
    }

    private boolean testPlacementAndSendError(Level level, BlockPos relative, BlockPos pos, Direction dir) {
        if (!level.getBlockState(relative).canBeReplaced()) {
            sendMessage("block_exists", NUH_UH_RED);
            return false;
        }
        return true;
    }

    private void selectEndpoint(Level level, BlockPos pos) {
        this.linkPos = pos;
        if (level.getBlockState(pos).getBlock() instanceof FireHoseBlock)
            this.linkDirection = level.getBlockState(pos).getValue(FireHoseBlock.FACING);
        else
            this.linkDirection = Direction.UP;
        this.placementCooldown = 2;
    }

    @Nullable
    public InteractionHand getHandOrNull(LocalPlayer player) {
        ItemStack mainItem = player.getItemInHand(InteractionHand.MAIN_HAND);
        ItemStack offHandItem = player.getItemInHand(InteractionHand.OFF_HAND);

        if (mainItem.getItem() instanceof FireHoseItem)
            return InteractionHand.MAIN_HAND;
        if (offHandItem.getItem() instanceof FireHoseItem)
            return InteractionHand.OFF_HAND;
        return null;
    }

    public void reset(boolean sayMessage) {
        if (sayMessage && this.linkPos != null)
            sendMessage("connection_terminated", NUH_UH_RED);

        this.linkPos = null;
        this.linkDirection = null;
        placementCooldown = 2;
    }

    public void sendMessage(String message, int color) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(
                    Component.translatable("createfirefightingadd.fire_hose." + message)
                            .withColor(color), true);
        }
    }

    public void clientTick(Level level, LocalPlayer player) {
        if (placementCooldown > 0) placementCooldown--;

        if (!(player.getMainHandItem().getItem() instanceof FireHoseItem)
                && !(player.getOffhandItem().getItem() instanceof FireHoseItem)) {
            reset(true);
            return;
        }

        if (this.linkPos != null) {
            renderAnchor(level, this.linkPos, this.linkDirection);

            HitResult clientHit = Minecraft.getInstance().hitResult;
            if (clientHit != null
                    && clientHit.getType() != HitResult.Type.MISS
                    && clientHit instanceof BlockHitResult hit) {
                BlockPos pos = hit.getBlockPos();
                Direction dir = hit.getDirection();
                boolean targetIsEndpoint = level.getBlockEntity(pos) instanceof FireHoseBlockEntity;

                BlockPos childCenter = targetIsEndpoint ? pos : pos.relative(dir);
                BlockPos parentCenter = this.linkPos;

                int color = SUCCESS_LIME;
                if ((!targetIsEndpoint && !level.getBlockState(pos.relative(dir)).canBeReplaced())
                        || this.linkPos.equals(childCenter)
                        || testExceedsRange(level, childCenter, parentCenter)) {
                    color = NUH_UH_RED;
                }

                renderLinkTarget(level, this.linkPos, this.linkDirection, hit, targetIsEndpoint, color);
            }
        }
    }

    /**
     * The project's original hose-placement anchor preview. Ordinary placement
     * keeps the green anchor; the waiting relocation uses the colour overload
     * so its selected source is red.
     */
    public static void renderAnchor(Level level, BlockPos anchorPos, Direction anchorFacing) {
        renderAnchor(level, anchorPos, anchorFacing, placementAnchorColor());
    }

    /** Colour-aware anchor preview; only the outline colour differs. */
    public static void renderAnchor(Level level, BlockPos anchorPos, Direction anchorFacing, int color) {
        Vec3 linkVec = new Vec3(
                anchorFacing.getStepX(),
                anchorFacing.getStepY(),
                anchorFacing.getStepZ());
        AABB linkAABB = new AABB(anchorPos).inflate(-0.3).move(linkVec.scale(0.25));
        Outliner.getInstance().showAABB(anchorPos + "FireHose", linkAABB)
                .colored(color)
                .lineWidth(1 / 16f);
    }

    /**
     * The target half of the original placement preview. Callers decide
     * whether the hovered position is valid and pass the matching colour.
     */
    public static void renderLinkTarget(Level level, BlockPos anchorPos, Direction anchorFacing,
            BlockHitResult hit, boolean targetIsEndpoint, int color) {
        BlockPos pos = hit.getBlockPos();
        Direction dir = hit.getDirection();
        Vec3 linkVec = new Vec3(
                anchorFacing.getStepX(),
                anchorFacing.getStepY(),
                anchorFacing.getStepZ());
        AABB linkAABB = new AABB(anchorPos).inflate(-0.3).move(linkVec.scale(0.25));

        AABB hitAABB = targetIsEndpoint
                ? new AABB(pos).inflate(-0.3)
                : new AABB(pos).inflate(-0.3).move(
                        new Vec3(dir.getStepX(), dir.getStepY(), dir.getStepZ()).scale(0.65));

        Vec3 globalFirstPoint = SableStructureCompat.projectToWorld(level, linkAABB.getCenter());
        Vec3 globalTarget = SableStructureCompat.projectToWorld(level, hitAABB.getCenter());

        DustParticleOptions data = new DustParticleOptions(
                new net.createmod.catnip.theme.Color(color).asVectorF(), 1);
        double totalFlyingTicks = 10;
        int segments = (((int) totalFlyingTicks) / 3) + 1;

        for (int i = 0; i < segments; i++) {
            Vec3 vec = globalFirstPoint.lerp(globalTarget, level.getRandom().nextFloat());
            level.addParticle(data, vec.x, vec.y, vec.z, 0, 0, 0);
        }

        Outliner.getInstance().showAABB(anchorPos + " FireHose Selection", hitAABB)
                .colored(color)
                .lineWidth(1 / 16f);
    }
}
