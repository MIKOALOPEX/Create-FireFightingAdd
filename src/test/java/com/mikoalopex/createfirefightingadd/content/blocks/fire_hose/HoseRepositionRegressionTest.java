package com.mikoalopex.createfirefightingadd.content.blocks.fire_hose;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.mikoalopex.createfirefightingadd.api.fire_hose.FireHoseAppearances;
import com.mikoalopex.createfirefightingadd.api.fire_hose.FireHoseEndpointModel;
import com.mikoalopex.createfirefightingadd.content.items.hose_wrench.HoseRepositionServer;
import com.mikoalopex.createfirefightingadd.content.items.hose_wrench.HoseRepositionTracker;
import com.mikoalopex.createfirefightingadd.content.items.hose_wrench.HoseWrenchMode;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Standalone regression checks for the reposition waiting state and for the
 * relocation data plan. The first half proves that every cancel reason only
 * forgets the pending entry (the tracker owns no world reference). The second
 * half proves that the target block state, endpoint identity, copycat port
 * material/body payment, tank tag, controller flag and both route nodes are
 * preserved while the moved endpoint gets its new position and facing.
 *
 * <p>Two product rules are checked separately: source interaction distance
 * must never cancel a pending relocation (target reach, permissions and the
 * hose length limit still apply), and the preview must render the source red
 * while a valid pending target stays green.</p>
 */
public final class HoseRepositionRegressionTest {
    private static FireHoseBlock hoseBlock;
    private static CopycatFireHoseBlock copycatBlock;

    private HoseRepositionRegressionTest() {
    }

    public static void main(String[] args) {
        bootstrapRegistries();
        checkCancellation();
        checkSourceValidityHasNoDistanceRule();
        checkPreviewColours();
        checkRelocationDataPreservation();
        System.out.println("Hose wrench reposition cancellation, source-distance/preview-colour rules "
            + "and relocation data preservation passed");
    }

    private static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        net.neoforged.fml.loading.LoadingModList.of(java.util.List.of(), java.util.List.of(),
            java.util.List.of(), java.util.List.of(), java.util.Map.of());
        // The Sable bridge asks ModList for optional versions; an empty list
        // keeps the standalone check on the no-Sable fallback serializer.
        initializeEmptyModList();
        Bootstrap.bootStrap();

        MappedRegistry<Block> blockRegistry = (MappedRegistry<Block>) BuiltInRegistries.BLOCK;
        blockRegistry.unfreeze();
        try {
            hoseBlock = new FireHoseBlock(BlockBehaviour.Properties.of());
            copycatBlock = new CopycatFireHoseBlock(BlockBehaviour.Properties.of());
            registerBlock(blockRegistry, "reposition_fire_hose", hoseBlock);
            registerBlock(blockRegistry, "reposition_copycat_fire_hose", copycatBlock);
        } finally {
            blockRegistry.freeze();
        }
    }

    private static void initializeEmptyModList() {
        try {
            net.neoforged.fml.ModList list =
                net.neoforged.fml.ModList.of(List.of(), List.of());
            Method setter = net.neoforged.fml.ModList.class.getDeclaredMethod(
                "setLoadedMods", List.class);
            setter.setAccessible(true);
            setter.invoke(list, List.of());
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Could not initialize the empty ModList", failure);
        }
    }

    private static void registerBlock(MappedRegistry<Block> registry, String path, Block block) {
        registry.register(ResourceKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath("createfirefightingadd_test", path)),
            block, RegistrationInfo.BUILT_IN);
    }

    private static void checkCancellation() {
        HoseRepositionTracker tracker = new HoseRepositionTracker();
        UUID player = UUID.randomUUID();
        UUID endpoint = UUID.randomUUID();
        UUID partnerEndpoint = UUID.randomUUID();
        HoseRepositionTracker.Pending pending = new HoseRepositionTracker.Pending(
            Level.OVERWORLD, new BlockPos(3, 4, 5), endpoint, partnerEndpoint, true);

        check(pending.connected(), "pending must remember the connected source");
        tracker.begin(player, pending);
        check(tracker.isWaiting(player), "a selected source must enter the waiting state");
        check(pending.equals(tracker.get(player)), "the exact selected source must be retained");

        // Every documented cancellation path must drop only the pending entry.
        // A regression that performed a world action would need a level here;
        // the tracker deliberately has none, so this also guards that design.
        for (HoseRepositionTracker.CancelReason reason : HoseRepositionTracker.CancelReason.values()) {
            tracker.begin(player, pending);
            HoseRepositionTracker.Pending removed = tracker.cancel(player, reason);
            check(removed == pending, "cancel " + reason + " must return the waiting source");
            check(!tracker.isWaiting(player), "cancel " + reason + " must clear the waiting state");
            check(tracker.get(player) == null, "cancel " + reason + " must forget the source");
            check(tracker.cancel(player, reason) == null, "cancel " + reason + " must be idempotent");

            // Cancelling must not poison the next selection.
            tracker.begin(player, pending);
            check(tracker.isWaiting(player), "selection must work after cancel " + reason);
            tracker.cancel(player, HoseRepositionTracker.CancelReason.SERVER_RESET);
        }

        HoseRepositionTracker.Pending replacement = new HoseRepositionTracker.Pending(
            Level.OVERWORLD, new BlockPos(6, 7, 8), UUID.randomUUID(), null, false);
        tracker.begin(player, pending);
        tracker.begin(player, replacement);
        check(replacement.equals(tracker.get(player)), "a new selection must replace the previous one");
        tracker.clear();
        check(!tracker.isWaiting(player), "a server reset must clear waiting players");

        boolean rejectedNull = false;
        try {
            new HoseRepositionTracker.Pending(null, BlockPos.ZERO, UUID.randomUUID(), null, false);
        } catch (IllegalArgumentException expected) {
            rejectedNull = true;
        }
        check(rejectedNull, "a pending relocation without a dimension must be rejected");

        // The live handler delegates to this predicate. A normal target
        // confirmation must survive it; every documented cancel input must
        // trip it before any relocation can run.
        check(!HoseRepositionServer.shouldCancelForInput(false, false, true,
                HoseWrenchMode.REPOSITION, true, true),
            "a normal confirmation must not cancel the waiting state");
        check(HoseRepositionServer.shouldCancelForInput(true, false, true,
                HoseWrenchMode.REPOSITION, true, true),
            "Shift + use must cancel");
        check(HoseRepositionServer.shouldCancelForInput(false, false, true,
                HoseWrenchMode.SIZE, true, true),
            "leaving the reposition mode must cancel");
        check(HoseRepositionServer.shouldCancelForInput(false, false, true,
                HoseWrenchMode.REPOSITION, false, true),
            "switching away from the wrench must cancel");
        check(HoseRepositionServer.shouldCancelForInput(false, false, true,
                HoseWrenchMode.REPOSITION, true, false),
            "a dimension change must cancel");
        check(HoseRepositionServer.shouldCancelForInput(false, false, false,
                HoseWrenchMode.REPOSITION, true, true),
            "lost build permission must cancel");
        check(HoseRepositionServer.shouldCancelForInput(false, true, true,
                HoseWrenchMode.REPOSITION, true, true),
            "spectator mode must cancel");

        System.out.println("Reposition cancellation reasons passed: "
            + HoseRepositionTracker.CancelReason.values().length);
    }

    /**
     * The waiting state may only end for an invalid source or input state.
     * Player distance is not an input at all: after selecting a port the
     * player may walk to the destination, where target reach, build permission
     * and the hose length limit are checked on confirmation. The bytecode
     * assertion keeps the old source-reach call from returning to the tick.
     */
    private static void checkSourceValidityHasNoDistanceRule() {
        check(HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, true, true, true, true, true),
            "a valid source must stay selected regardless of how far the player moved");
        check(!HoseRepositionServer.isSourceStillValid(true, true, true,
                HoseWrenchMode.REPOSITION, true, true, true, true, true),
            "spectator mode must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, false, true,
                HoseWrenchMode.REPOSITION, true, true, true, true, true),
            "lost build permission must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, false,
                HoseWrenchMode.REPOSITION, true, true, true, true, true),
            "switching away from the wrench must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.SIZE, true, true, true, true, true),
            "leaving the reposition mode must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, false, true, true, true, true),
            "a dimension change must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, true, false, true, true, true),
            "an unloaded source must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, true, true, false, true, true),
            "a missing source block entity must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, true, true, true, false, true),
            "a replaced endpoint identity must still cancel");
        check(!HoseRepositionServer.isSourceStillValid(false, true, true,
                HoseWrenchMode.REPOSITION, true, true, true, true, false),
            "a source that is no longer a hose port must still cancel");

        String server = classConstants(
            "com/mikoalopex/createfirefightingadd/content/items/hose_wrench/HoseRepositionServer.class");
        check(!server.contains("isWithinInteractionReach")
                && !server.contains("blockInteractionRange"),
            "the waiting tick must not use source interaction distance");
    }

    /**
     * The waiting preview must mark the selected source red and a valid
     * pending target green; an invalid target stays red. Ordinary hose
     * placement keeps its own green anchor.
     */
    private static void checkPreviewColours() {
        int placement = FireHoseItemHandler.placementAnchorColor();
        int source = FireHoseItemHandler.repositionSourceColor();
        int target = FireHoseItemHandler.repositionTargetColor(true);
        int invalidTarget = FireHoseItemHandler.repositionTargetColor(false);

        check(placement == FireHoseItemHandler.SUCCESS_LIME,
            "ordinary hose placement must keep its green anchor");
        check(source == FireHoseItemHandler.NUH_UH_RED,
            "the waiting source marker must be red");
        check(target == FireHoseItemHandler.SUCCESS_LIME,
            "a valid pending target must be green");
        check(source != target, "the source and valid target colours must not be inverted");
        check(source != placement, "the waiting source must differ from the placement anchor");
        check(invalidTarget == FireHoseItemHandler.NUH_UH_RED,
            "an invalid target must keep the red rejection colour");
        check(red(source) > green(source) && red(source) > blue(source),
            "the source marker must actually be red");
        check(green(target) > red(target) && green(target) > blue(target),
            "a valid target marker must actually be green");

        // The live preview must use these helpers, not its own constants, so a
        // later edit cannot silently draw the source green and the target red.
        String preview = classConstants(
            "com/mikoalopex/createfirefightingadd/content/items/hose_wrench/HoseRepositionClient.class");
        check(preview.contains("repositionSourceColor"),
            "the waiting preview must render the source with the red helper");
        check(preview.contains("repositionTargetColor"),
            "the waiting preview must render the target with the validity helper");
        check(!preview.contains("SUCCESS_LIME") && !preview.contains("NUH_UH_RED"),
            "the waiting preview must not bypass the source/target colour helpers");
    }

    private static void checkRelocationDataPreservation() {
        BlockPos source = new BlockPos(4, 5, 6);
        BlockPos partner = new BlockPos(9, 5, 6);
        BlockPos target = new BlockPos(4, 6, 6);
        UUID movedEndpoint = UUID.randomUUID();
        UUID partnerEndpoint = UUID.randomUUID();
        UUID targetSubLevel = UUID.randomUUID();
        UUID routeId = UUID.randomUUID();

        BlockState sourceState = copycatBlock.defaultBlockState()
            .setValue(FireHoseBlock.FACING, Direction.NORTH)
            .setValue(FireHoseBlock.SIZE, FireHoseSize.FOUR)
            .setValue(FireHoseBlock.APPEARANCE, FireHoseEndpointModel.BLACK)
            .setValue(FireHoseBlock.CONNECTED, true);

        HoseRoute route = route(routeId, movedEndpoint, source, partnerEndpoint, partner);
        CompoundTag sourceData = endpointData(true, movedEndpoint, partner, partnerEndpoint, route,
            "createfirefightingadd:black", 1234, 7);
        CompoundTag partnerData = endpointData(false, partnerEndpoint, source, movedEndpoint, route,
            "createfirefightingadd:black", 4321, 11);

        FireHoseRelocation.PreparedMove plan = FireHoseRelocation.prepare(
            sourceState, sourceData, target, Direction.EAST, targetSubLevel, movedEndpoint, partnerData);

        BlockState targetState = plan.targetState();
        check(targetState.getValue(FireHoseBlock.FACING) == Direction.EAST,
            "relocation must adopt the clicked target facing");
        check(targetState.getValue(FireHoseBlock.SIZE) == FireHoseSize.FOUR,
            "relocation must preserve the port thickness");
        check(targetState.getValue(FireHoseBlock.APPEARANCE) == FireHoseEndpointModel.BLACK,
            "relocation must preserve the port appearance");
        check(targetState.getValue(FireHoseBlock.CONNECTED),
            "a connected port must stay connected");

        CompoundTag targetData = plan.targetData();
        check(movedEndpoint.equals(targetData.getUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID)),
            "the stable endpoint id must survive relocation");
        check(targetData.getBoolean(FireHoseBlockEntity.TAG_CONTROLLER),
            "controller ownership must survive relocation");
        check("createfirefightingadd:black".equals(
                targetData.getString(FireHoseBlockEntity.TAG_APPEARANCE)),
            "the hose colour appearance must survive relocation");
        check(targetData.getLong(FireHoseBlockEntity.TAG_PARTNER_POS) == partner.asLong(),
            "the moved endpoint must keep its original partner");
        check(partnerEndpoint.equals(
                targetData.getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "the moved endpoint must keep the partner endpoint identity");
        check(targetData.getCompound("CopycatPort").equals(sourceData.getCompound("CopycatPort")),
            "the copycat port material and its payment must be copied");
        check(targetData.getCompound("CopycatPendingBody")
                .equals(sourceData.getCompound("CopycatPendingBody")),
            "the pending copycat body payment must be copied");
        check(targetData.getCompound("Tank").equals(sourceData.getCompound("Tank")),
            "buffered tank NBT must be copied");
        check(targetData.getInt("TestMarker") == 7, "unrelated BE data must be preserved");

        // The real serializer stores a nested FireHoseConnection copy and the
        // reader prefers it. Both copies must carry the relocated route node.
        CompoundTag targetConnection = targetData.getCompound(FireHoseBlockEntity.CONNECTION_TAG);
        check(targetConnection.getLong(FireHoseBlockEntity.TAG_PARTNER_POS) == partner.asLong(),
            "the nested moved connection must keep its partner");
        CompoundTag nestedTargetRouteTag = targetConnection.getCompound("HoseRoute");
        HoseRoute nestedTargetRoute = HoseRoute.read(nestedTargetRouteTag);
        check(nestedTargetRoute != null, "the nested moved connection must keep its route");
        check(nestedTargetRoute.nodes.get(nestedTargetRoute.index(movedEndpoint)).pos().equals(target),
            "the nested moved connection route must use the target position");

        HoseRoute targetRoute = HoseRoute.read(targetData.getCompound("HoseRoute"));
        check(targetRoute != null, "the target must retain its route snapshot");
        HoseRoute.Node movedNode = targetRoute.nodes.get(targetRoute.index(movedEndpoint));
        check(movedNode.pos().equals(target), "the moved route node must use the target position");
        check(Objects.equals(movedNode.subLevel(), targetSubLevel),
            "the moved route node must use the target sub-level");
        check(movedNode.face() == Direction.EAST, "the moved route node must use the target facing");
        check(targetRoute.size == 4, "the route cross-section must survive relocation");
        check(targetRoute.copycatRoute, "the copycat route marker must survive relocation");
        check(targetRoute.copycat.equals(route.copycat),
            "the copycat body material/payment must survive route relocation");

        CompoundTag relocatedPartner = plan.partnerData();
        check(relocatedPartner != null, "a connected partner must be relocated");
        check(relocatedPartner.getLong(FireHoseBlockEntity.TAG_PARTNER_POS) == target.asLong(),
            "the partner must point at the new port position");
        check(targetSubLevel.equals(
                relocatedPartner.getUUID(FireHoseBlockEntity.TAG_PARTNER_SUB_LEVEL)),
            "the partner must point at the new port sub-level");
        check(movedEndpoint.equals(
                relocatedPartner.getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "the partner must keep the moved endpoint identity");
        check(!relocatedPartner.contains(FireHoseBlockEntity.TAG_PARTNER_MOVING),
            "relocation must clear a stale moving-partner marker");
        check(partnerEndpoint.equals(
                relocatedPartner.getUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID)),
            "the partner's own endpoint id must not change");
        check(!relocatedPartner.getBoolean(FireHoseBlockEntity.TAG_CONTROLLER),
            "the partner's controller ownership must not change");
        check(relocatedPartner.getCompound("CopycatPort").equals(partnerData.getCompound("CopycatPort")),
            "the partner's copycat port material must not change");
        check(relocatedPartner.getCompound("Tank").equals(partnerData.getCompound("Tank")),
            "the partner's buffered tank NBT must not change");
        check(relocatedPartner.getInt("TestMarker") == 11,
            "the partner's unrelated BE data must not change");

        // The nested partner connection is what serialization reads back, so
        // its back-reference must be relocated too.
        CompoundTag partnerConnection = relocatedPartner.getCompound(FireHoseBlockEntity.CONNECTION_TAG);
        check(partnerConnection.getLong(FireHoseBlockEntity.TAG_PARTNER_POS) == target.asLong(),
            "the nested partner connection must point at the new port");
        check(targetSubLevel.equals(
                partnerConnection.getUUID(FireHoseBlockEntity.TAG_PARTNER_SUB_LEVEL)),
            "the nested partner connection must use the new sub-level");
        check(movedEndpoint.equals(
                partnerConnection.getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "the nested partner connection must keep the moved endpoint identity");
        check(!partnerConnection.contains(FireHoseBlockEntity.TAG_PARTNER_MOVING),
            "the nested partner connection must clear the moving marker");
        HoseRoute nestedPartnerRoute =
            HoseRoute.read(partnerConnection.getCompound("HoseRoute"));
        check(nestedPartnerRoute != null, "the nested partner connection must keep its route");
        check(nestedPartnerRoute.nodes.get(nestedPartnerRoute.index(movedEndpoint)).pos().equals(target),
            "the nested partner connection route must relocate the moved endpoint");

        HoseRoute partnerRoute = HoseRoute.read(relocatedPartner.getCompound("HoseRoute"));
        HoseRoute.Node partnerMovedNode = partnerRoute.nodes.get(partnerRoute.index(movedEndpoint));
        check(partnerMovedNode.pos().equals(target),
            "the partner's route snapshot must relocate the moved endpoint");
        check(partnerMovedNode.face() == Direction.EAST,
            "the partner's route snapshot must adopt the new facing");

        // Both plans are snapshots, so applying one must not mutate the source.
        plan.targetData().putInt("TestMarker", 99);
        plan.partnerData().putInt("TestMarker", 99);
        check(sourceData.getInt("TestMarker") == 7, "the source NBT snapshot must stay isolated");
        check(partnerData.getInt("TestMarker") == 11, "the partner NBT snapshot must stay isolated");
        check(sourceState.getValue(FireHoseBlock.FACING) == Direction.NORTH,
            "the source block state must stay unchanged");
        HoseRoute sourceNested = HoseRoute.read(
            sourceData.getCompound(FireHoseBlockEntity.CONNECTION_TAG).getCompound("HoseRoute"));
        check(sourceNested.nodes.get(sourceNested.index(movedEndpoint)).pos().equals(source),
            "planning must not mutate the source's nested route snapshot");

        // Legacy connections had no partner endpoint id at all. Relocation
        // must modernize both back-references, or the two-sided identity check
        // would reject the connection immediately after the move.
        CompoundTag legacySource = sourceData.copy();
        CompoundTag legacyPartner = partnerData.copy();
        for (CompoundTag tag : new CompoundTag[]{
                legacySource, legacySource.getCompound(FireHoseBlockEntity.CONNECTION_TAG),
                legacyPartner, legacyPartner.getCompound(FireHoseBlockEntity.CONNECTION_TAG)}) {
            tag.remove(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID);
        }
        FireHoseRelocation.PreparedMove legacyPlan = FireHoseRelocation.prepare(
            sourceState, legacySource, target, Direction.EAST, targetSubLevel, movedEndpoint, legacyPartner);
        check(partnerEndpoint.equals(
                legacyPlan.targetData().getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "legacy moved endpoint must gain the partner endpoint id");
        check(partnerEndpoint.equals(legacyPlan.targetData()
                .getCompound(FireHoseBlockEntity.CONNECTION_TAG)
                .getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "legacy nested moved endpoint must gain the partner endpoint id");
        check(movedEndpoint.equals(
                legacyPlan.partnerData().getUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID)),
            "legacy partner must gain the moved endpoint id");

        // An endpoint without a route must still relocate its partner link and
        // preserve all unrelated data instead of throwing.
        CompoundTag routeLess = endpointData(true, movedEndpoint, partner, partnerEndpoint, null,
            "createfirefightingadd:default", 55, 3);
        FireHoseRelocation.PreparedMove routeLessPlan = FireHoseRelocation.prepare(
            sourceState, routeLess, target, Direction.UP, null, movedEndpoint,
            endpointData(false, partnerEndpoint, source, movedEndpoint, null,
                "createfirefightingadd:default", 66, 4));
        check(routeLessPlan.partnerData().getLong(FireHoseBlockEntity.TAG_PARTNER_POS) == target.asLong(),
            "a route-less partner link must still relocate");
        check(!routeLessPlan.partnerData().contains(FireHoseBlockEntity.TAG_PARTNER_SUB_LEVEL),
            "a null target sub-level must not leave a stale partner sub-level");
        check(routeLessPlan.targetData().getInt("TestMarker") == 3,
            "route-less relocation must preserve unrelated data");

        boolean rejected = false;
        try {
            FireHoseRelocation.prepare(Blocks.STONE.defaultBlockState(), sourceData, target,
                Direction.EAST, targetSubLevel, movedEndpoint, partnerData);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a non-hose block state must be rejected");

        System.out.println("Reposition relocation preservation passed: appearance/size/copycat/tank/route");
    }

    private static HoseRoute route(UUID routeId, UUID movedEndpoint, BlockPos movedPos,
            UUID partnerEndpoint, BlockPos partnerPos) {
        HoseRoute route = new HoseRoute(routeId);
        route.appearance = FireHoseAppearances.BLACK;
        route.size = 4;
        route.copycatRoute = true;
        route.copycat.put("Material", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        CompoundTag payment = new CompoundTag();
        payment.putString("id", "minecraft:stone");
        payment.putInt("count", 1);
        route.copycat.put("Item", payment);
        route.nodes.add(new HoseRoute.Node(movedEndpoint, movedPos, null, true,
            Direction.NORTH, 0.0f, false));
        route.nodes.add(new HoseRoute.Node(partnerEndpoint, partnerPos, null, true,
            Direction.WEST, 0.0f, false));
        return route;
    }

    private static CompoundTag endpointData(boolean controller, UUID endpoint, BlockPos partnerPos,
            UUID partnerEndpoint, HoseRoute route, String appearance, int tankAmount, int marker) {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(FireHoseBlockEntity.TAG_CONTROLLER, controller);
        tag.putString(FireHoseBlockEntity.TAG_APPEARANCE, appearance);
        tag.putUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID, endpoint);
        tag.putLong(FireHoseBlockEntity.TAG_PARTNER_POS, partnerPos.asLong());
        tag.putUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID, partnerEndpoint);

        CompoundTag port = new CompoundTag();
        port.put("Material", NbtUtils.writeBlockState(Blocks.OAK_PLANKS.defaultBlockState()));
        CompoundTag portPayment = new CompoundTag();
        portPayment.putString("id", "minecraft:oak_planks");
        portPayment.putInt("count", 1);
        port.put("Item", portPayment);
        tag.put("CopycatPort", port);

        CompoundTag pendingBody = new CompoundTag();
        pendingBody.put("Material", NbtUtils.writeBlockState(Blocks.STONE_BRICKS.defaultBlockState()));
        tag.put("CopycatPendingBody", pendingBody);

        CompoundTag tank = new CompoundTag();
        tank.putString("Fluid", "minecraft:water");
        tank.putInt("Amount", tankAmount);
        tag.put("Tank", tank);

        if (route != null)
            tag.put("HoseRoute", route.write());
        tag.put(FireHoseBlockEntity.CONNECTION_TAG,
            connectionData(controller, endpoint, partnerPos, partnerEndpoint, route, appearance));
        tag.putInt("TestMarker", marker);
        return tag;
    }

    private static CompoundTag connectionData(boolean controller, UUID endpoint, BlockPos partnerPos,
            UUID partnerEndpoint, HoseRoute route, String appearance) {
        CompoundTag connection = new CompoundTag();
        connection.putBoolean(FireHoseBlockEntity.TAG_CONTROLLER, controller);
        connection.putString(FireHoseBlockEntity.TAG_APPEARANCE, appearance);
        connection.putUUID(FireHoseBlockEntity.TAG_ENDPOINT_ID, endpoint);
        connection.putLong(FireHoseBlockEntity.TAG_PARTNER_POS, partnerPos.asLong());
        connection.putUUID(FireHoseBlockEntity.TAG_PARTNER_ENDPOINT_ID, partnerEndpoint);
        if (route != null)
            connection.put("HoseRoute", route.write());
        return connection;
    }

    /**
     * Reads a compiled class from this check's classpath without initializing
     * it. The constant pool is enough to prove which method references a class
     * contains, so a re-added source-reach call or a direct preview colour can
     * be detected without a live game.
     */
    private static String classConstants(String internalName) {
        try (InputStream bytecode = HoseRepositionRegressionTest.class.getClassLoader()
                .getResourceAsStream(internalName)) {
            check(bytecode != null, "class file must be readable: " + internalName);
            return new String(bytecode.readAllBytes(), StandardCharsets.ISO_8859_1);
        } catch (IOException failure) {
            throw new AssertionError("Could not read " + internalName, failure);
        }
    }

    private static int red(int rgb) {
        return (rgb >> 16) & 0xFF;
    }

    private static int green(int rgb) {
        return (rgb >> 8) & 0xFF;
    }

    private static int blue(int rgb) {
        return rgb & 0xFF;
    }

    private static void check(boolean condition, String message) {
        if (!condition)
            throw new AssertionError(message);
    }
}
