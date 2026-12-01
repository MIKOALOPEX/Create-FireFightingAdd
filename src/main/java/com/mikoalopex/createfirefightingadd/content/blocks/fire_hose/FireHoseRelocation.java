package com.mikoalopex.createfirefightingadd.content.blocks.fire_hose;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mikoalopex.createfirefightingadd.content.items.hose_wrench.HoseRepositionTracker;
import com.mikoalopex.createfirefightingadd.integration.sable.SableStructureCompat;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.equipment.wrench.WrenchItem;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Server-authoritative port relocation used by the wrench's reposition mode.
 *
 * <p>The original port is never dismantled before every rule has passed:
 * planning only reads NBT, and the world mutation first creates the target
 * endpoint, then repoints the partner, and only then removes the source. A
 * failure before the source is removed restores the target and partner, so the
 * original connection is untouched. The captured block state plus the complete
 * block-entity NBT preserve colour, thickness, copycat port/body materials,
 * tank contents, route identity and endpoint identity.</p>
 */
public final class FireHoseRelocation {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Reasons a relocation request can be rejected without corrupting a connection. */
    public enum Result {
        SUCCESS,
        FORBIDDEN,
        DIMENSION_MISMATCH,
        SOURCE_MISSING,
        SOURCE_CHANGED,
        SOURCE_BUSY,
        SOURCE_MANAGED,
        PARTNER_MISSING,
        PARTNER_MOVING,
        TARGET_SAME,
        TARGET_OUTSIDE_WORLD,
        TARGET_OCCUPIED,
        TARGET_IS_PORT,
        OUT_OF_RANGE,
        MOVE_FAILED
    }

    /**
     * Pure relocation result used by the apply step and by the standalone
     * regression check. Both compounds are deep copies; the source NBT is
     * never mutated.
     */
    public record PreparedMove(BlockState targetState, CompoundTag targetData,
                               @Nullable CompoundTag partnerData) {
    }

    private FireHoseRelocation() {
    }

    /**
     * Builds the exact target block state and NBT without touching a level.
     *
     * @param sourceState    the source port state, including thickness and disguise
     * @param sourceData     the full source block-entity NBT
     * @param targetPos      the block position chosen for the moved port
     * @param targetFacing   the clicked face, matching native placement
     * @param targetSubLevel the destination sub-level id, or {@code null}
     * @param movedEndpoint  the stable endpoint id of the source
     * @param partnerData    the full partner block-entity NBT, or {@code null}
     */
    public static PreparedMove prepare(BlockState sourceState, CompoundTag sourceData,
            BlockPos targetPos, Direction targetFacing, @Nullable UUID targetSubLevel,
            UUID movedEndpoint, @Nullable CompoundTag partnerData) {
        if (sourceState == null || !sourceState.hasProperty(FireHoseBlock.FACING))
            throw new IllegalArgumentException("Relocation requires a fire hose block state");
        if (sourceData == null || movedEndpoint == null)
            throw new IllegalArgumentException("Relocation requires captured endpoint data");

        CompoundTag targetData = sourceData.copy();
        forEachConnectionCopy(targetData,
            tag -> updateRouteNode(tag, movedEndpoint, targetPos, targetSubLevel, targetFacing));

        CompoundTag relocatedPartner = null;
        if (partnerData != null) {
            relocatedPartner = partnerData.copy();
            // The partner keeps its own endpoint id, appearance, size, tank and
            // materials; only its back-reference to the moved port changes.
            // Both the top-level fields and the nested FireHoseConnection copy
            // are updated because readFireHoseConnection prefers the nested one.
            forEachConnectionCopy(relocatedPartner, tag -> {
                tag.remove(FireHoseBlockEntity.TAG_PARTNER_SUB_LEVEL);
                SableStructureCompat.writeLinkedBlock(tag,
                    FireHoseBlockEntity.TAG_PARTNER_POS, FireHoseBlockEntity.TAG_PARTNER_SUB_LEVEL,
                    targetPos, targetSubLevel);
                tag.putUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID, movedEndpoint);
                tag.remove(FireHoseBlockEntity.TAG_PARTNER_MOVING);
                updateRouteNode(tag, movedEndpoint, targetPos, targetSubLevel, targetFacing);
            });

            // Legacy links stored no partner endpoint id. Once the partner
            // carries the moved endpoint id, the moved side must carry the
            // partner id too, otherwise the two-sided identity check fails
            // after the move.
            UUID partnerEndpointId = readEndpointId(partnerData);
            if (partnerEndpointId != null) {
                forEachConnectionCopy(targetData,
                    tag -> tag.putUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID, partnerEndpointId));
            }
        }

        BlockState targetState = sourceState.setValue(FireHoseBlock.FACING, targetFacing);
        return new PreparedMove(targetState, targetData, relocatedPartner);
    }

    /** Checks whether a clicked port can enter the waiting state. */
    public static Result canSelect(ServerPlayer player, Level level, BlockPos sourcePos) {
        return inspectSource(player, level, sourcePos, null).result();
    }

    /**
     * Performs the full move. The source is removed only after the target
     * exists and the partner has been repointed; failures before that point
     * are rolled back and the original connection stays valid.
     *
     * @param level the interaction level from the click, which is also the
     *              level Sable uses for a sub-level hit
     */
    public static Result relocate(ServerPlayer player, Level level,
            HoseRepositionTracker.Pending pending, BlockPos clickedPos, Direction face) {
        if (pending == null || clickedPos == null || face == null || level == null)
            return Result.FORBIDDEN;

        SourceCheck check = inspectSource(player, level, pending.sourcePos(), pending);
        if (check.result() != Result.SUCCESS)
            return check.result();

        if (!isWithinInteractionReach(player, level, clickedPos))
            return Result.FORBIDDEN;
        if (!level.isLoaded(clickedPos))
            return Result.TARGET_OUTSIDE_WORLD;

        BlockState clickedState = level.getBlockState(clickedPos);
        // Confirming on another port is ambiguous and could overwrite a second
        // endpoint. Keep waiting instead; only a free target face confirms.
        if (clickedState.getBlock() instanceof FireHoseBlock
            || level.getBlockEntity(clickedPos) instanceof FireHoseBlockEntity)
            return Result.TARGET_IS_PORT;

        BlockPos targetPos = clickedPos.relative(face);
        if (targetPos.equals(pending.sourcePos()))
            return Result.TARGET_SAME;
        if (!level.isInWorldBounds(targetPos) || !level.isLoaded(targetPos))
            return Result.TARGET_OUTSIDE_WORLD;

        BlockState targetStateAtPos = level.getBlockState(targetPos);
        if (targetStateAtPos.getBlock() instanceof FireHoseBlock
            || level.getBlockEntity(targetPos) instanceof FireHoseBlockEntity)
            return Result.TARGET_IS_PORT;
        if (!targetStateAtPos.canBeReplaced())
            return Result.TARGET_OCCUPIED;
        if (!level.mayInteract(player, targetPos))
            return Result.FORBIDDEN;

        FireHoseBlockEntity source = check.source();
        FireHoseBlockEntity partner = check.partner();
        if (partner != null) {
            if (targetPos.equals(partner.getBlockPos()))
                return Result.TARGET_IS_PORT;
            if (!FireHoseConnections.isWithinRangeFrom(level, targetPos, partner))
                return Result.OUT_OF_RANGE;
        }

        HolderLookup.Provider registries = level.registryAccess();
        BlockState sourceState = level.getBlockState(pending.sourcePos());
        Direction sourceFacing = sourceState.getValue(FireHoseBlock.FACING);
        CompoundTag sourceData = source.saveWithoutMetadata(registries);
        CompoundTag partnerData = partner == null ? null : partner.saveWithoutMetadata(registries);
        UUID targetSubLevel = SableStructureCompat.containingSubLevelId(level, targetPos);
        PreparedMove plan = prepare(sourceState, sourceData, targetPos, face,
            targetSubLevel, source.getFireHoseEndpointId(), partnerData);

        boolean targetPlaced = false;
        boolean partnerReloaded = false;
        boolean sourceFrozen = false;
        try {
            if (!level.setBlock(targetPos, plan.targetState(), Block.UPDATE_ALL))
                return Result.MOVE_FAILED;
            targetPlaced = true;
            if (!(level.getBlockEntity(targetPos) instanceof FireHoseBlockEntity target)) {
                removeRelocatedTarget(level, targetPos);
                return Result.MOVE_FAILED;
            }

            target.loadWithComponents(plan.targetData(), registries);
            target.setChanged();

            if (partner != null && plan.partnerData() != null) {
                partnerReloaded = true;
                partner.loadWithComponents(plan.partnerData(), registries);
                partner.setChanged();
                // Defer the connection-changed callback until after the source
                // is removed. A copycat callback can apply or refund a pending
                // body payment, and that must not run on a rollback path.
            }

            // Freeze the source teardown only after the destination and the
            // partner are ready. remove() then keeps the shared route and the
            // copycat body payment instead of refunding them.
            source.markStructureAssembling();
            sourceFrozen = true;
            if (!level.removeBlock(pending.sourcePos(), false)) {
                rollbackSource(source);
                rollbackPartner(partner, partnerReloaded, partnerData, registries);
                removeRelocatedTarget(level, targetPos);
                return Result.MOVE_FAILED;
            }
        } catch (RuntimeException failure) {
            LOGGER.error("Fire hose relocation failed at {}; restoring the original port",
                pending.sourcePos(), failure);
            if (sourceFrozen)
                rollbackSource(source);
            rollbackPartner(partner, partnerReloaded, partnerData, registries);
            if (targetPlaced)
                removeRelocatedTarget(level, targetPos);
            return Result.MOVE_FAILED;
        }

        // The world now has one valid moved endpoint. Post-move notifications
        // cannot fail the transaction back into a half-removed state.
        try {
            FireHoseBlockEntity target = level.getBlockEntity(targetPos) instanceof FireHoseBlockEntity hose
                ? hose : null;
            if (target != null) {
                target.onFireHoseConnectionChanged();
                target.notifyUpdate();
                restoreRoute(level, target);
                FireHoseConnections.notifyEndpointMoved(target, pending.sourcePos(), sourceFacing);
            }
            if (partner != null) {
                partner.onFireHoseConnectionChanged();
                FireHoseConnections.markConnectionChanged(partner);
            }
        } catch (RuntimeException notificationFailure) {
            LOGGER.error("Fire hose relocation completed at {} but a post-move refresh failed",
                targetPos, notificationFailure);
        }
        return Result.SUCCESS;
    }

    private static SourceCheck inspectSource(ServerPlayer player, Level level, BlockPos sourcePos,
            @Nullable HoseRepositionTracker.Pending expected) {
        if (player == null || level == null || sourcePos == null)
            return SourceCheck.FAILED;
        if (player.isSpectator() || !player.mayBuild() || !holdsWrench(player))
            return new SourceCheck(Result.FORBIDDEN, null, null);

        if (expected != null && !expected.dimension().equals(level.dimension()))
            return new SourceCheck(Result.DIMENSION_MISMATCH, null, null);
        if (!level.isInWorldBounds(sourcePos) || !level.isLoaded(sourcePos))
            return new SourceCheck(Result.SOURCE_MISSING, null, null);
        // Selecting requires the player to be at the source. Once a pending
        // relocation exists, only the target needs interaction reach: the
        // server tick never cancels because the player walked away from the
        // source to reach the destination.
        if (expected == null && !isWithinInteractionReach(player, level, sourcePos))
            return new SourceCheck(Result.FORBIDDEN, null, null);
        if (!level.mayInteract(player, sourcePos))
            return new SourceCheck(Result.FORBIDDEN, null, null);

        BlockState state = level.getBlockState(sourcePos);
        if (!(state.getBlock() instanceof FireHoseBlock))
            return new SourceCheck(Result.SOURCE_MISSING, null, null);
        if (!state.hasProperty(FireHoseBlock.FACING))
            return new SourceCheck(Result.SOURCE_MISSING, null, null);
        if (!(level.getBlockEntity(sourcePos) instanceof FireHoseBlockEntity source))
            return new SourceCheck(Result.SOURCE_MISSING, null, null);
        if (source.assembling)
            return new SourceCheck(Result.SOURCE_BUSY, null, null);
        if (source.isManagedByOtherConnector(null))
            return new SourceCheck(Result.SOURCE_MANAGED, null, null);
        if (!source.allowsHoseConnection())
            return new SourceCheck(Result.SOURCE_BUSY, null, null);

        if (expected != null) {
            if (!expected.endpointId().equals(source.getFireHoseEndpointId()))
                return new SourceCheck(Result.SOURCE_CHANGED, null, null);
            boolean connected = source.getFireHosePartnerPos() != null;
            if (connected != expected.connected())
                return new SourceCheck(Result.SOURCE_CHANGED, null, null);
            if (connected && !Objects.equals(expected.partnerEndpointId(),
                    source.getFireHosePartnerEndpointId()))
                return new SourceCheck(Result.SOURCE_CHANGED, null, null);
        }

        FireHoseBlockEntity partner = null;
        if (source.getFireHosePartnerPos() != null) {
            partner = source.getPairedHose();
            if (partner == null || !partner.allowsHoseConnection())
                return new SourceCheck(Result.PARTNER_MISSING, null, null);
            if (source.isFireHosePartnerMoving() || partner.isFireHosePartnerMoving())
                return new SourceCheck(Result.PARTNER_MOVING, null, null);
            Level sourceWorld = SableStructureCompat.worldLevel(source);
            Level partnerWorld = SableStructureCompat.worldLevel(partner);
            if (sourceWorld == null || partnerWorld == null
                || !sourceWorld.dimension().equals(partnerWorld.dimension()))
                return new SourceCheck(Result.DIMENSION_MISMATCH, null, null);
        }
        return new SourceCheck(Result.SUCCESS, source, partner);
    }

    /**
     * Reach check against the projected world position. Using a raw local
     * position would reject Sable sub-level interactions whose local
     * coordinates differ from the world-space player position.
     */
    public static boolean isWithinInteractionReach(ServerPlayer player, Level level, BlockPos pos) {
        Vec3 world = SableStructureCompat.projectToWorld(level, pos.getCenter());
        double range = player.blockInteractionRange() + 1.0;
        return world.distanceToSqr(player.getEyePosition()) <= range * range;
    }

    private static boolean holdsWrench(ServerPlayer player) {
        ItemStack main = player.getMainHandItem();
        ItemStack off = player.getOffhandItem();
        return main.getItem() instanceof WrenchItem || off.getItem() instanceof WrenchItem;
    }

    /**
     * Applies a mutation to the top-level connection fields and to the nested
     * {@code FireHoseConnection} copy. The reader prefers the nested copy, so
     * updating only the top level would silently restore the old link.
     */
    private static void forEachConnectionCopy(CompoundTag data, Consumer<CompoundTag> action) {
        action.accept(data);
        if (data.contains(FireHoseBlockEntity.CONNECTION_TAG, Tag.TAG_COMPOUND))
            action.accept(data.getCompound(FireHoseBlockEntity.CONNECTION_TAG));
    }

    /** Reads a connection value with the same nested-copy preference as the reader. */
    @Nullable
    private static UUID readEndpointId(CompoundTag data) {
        if (data == null)
            return null;
        CompoundTag preferred = data.contains(FireHoseBlockEntity.CONNECTION_TAG, Tag.TAG_COMPOUND)
            ? data.getCompound(FireHoseBlockEntity.CONNECTION_TAG) : data;
        return preferred.hasUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID)
            ? preferred.getUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID) : null;
    }

    private static void updateRouteNode(CompoundTag data, UUID endpointId, BlockPos targetPos,
            @Nullable UUID targetSubLevel, Direction targetFacing) {
        if (!data.contains("HoseRoute", Tag.TAG_COMPOUND))
            return;
        HoseRoute route = HoseRoute.read(data.getCompound("HoseRoute"));
        if (route == null)
            return;
        int index = route.index(endpointId);
        if (index < 0)
            return;
        HoseRoute.Node old = route.nodes.get(index);
        route.nodes.set(index, new HoseRoute.Node(old.id(), targetPos, targetSubLevel,
            true, targetFacing, old.angle(), old.reversed()));
        data.put("HoseRoute", route.write());
    }

    private static void restoreRoute(Level level, FireHoseBlockEntity target) {
        if (target.route == null || !(level instanceof ServerLevel serverLevel))
            return;
        HoseRoutes routes = HoseRoutes.get(serverLevel);
        if (routes.find(target.route.id) == null)
            routes.restore(serverLevel, target.route);
        else
            routes.relocate(serverLevel, target.route, HoseRoute.Node.of(target));
    }

    private static void removeRelocatedTarget(Level level, BlockPos targetPos) {
        if (level.getBlockEntity(targetPos) instanceof FireHoseBlockEntity target)
            target.assembling = true;
        if (!level.removeBlock(targetPos, false))
            LOGGER.error("Could not remove a rolled-back fire hose target at {}", targetPos);
    }

    private static void rollbackSource(FireHoseBlockEntity source) {
        if (source != null && !source.isRemoved())
            source.assembling = false;
    }

    private static void rollbackPartner(@Nullable FireHoseBlockEntity partner, boolean changed,
            @Nullable CompoundTag originalData, HolderLookup.Provider registries) {
        if (partner == null || !changed || originalData == null || partner.isRemoved())
            return;
        try {
            partner.loadWithComponents(originalData, registries);
            partner.setChanged();
            partner.onFireHoseConnectionChanged();
        } catch (RuntimeException failure) {
            LOGGER.error("Could not restore a fire hose partner at {}", partner.getBlockPos(), failure);
        }
    }

    private record SourceCheck(Result result, @Nullable FireHoseBlockEntity source,
                               @Nullable FireHoseBlockEntity partner) {
        private static final SourceCheck FAILED = new SourceCheck(Result.SOURCE_MISSING, null, null);
    }
}
