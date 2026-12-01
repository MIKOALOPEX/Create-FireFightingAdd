package com.mikoalopex.createfirefightingadd.content.blocks.fire_hose;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import com.mikoalopex.createfirefightingadd.Config;
import com.mikoalopex.createfirefightingadd.api.fire_hose.FireHoseAppearances;
import com.mikoalopex.createfirefightingadd.integration.sable.SableStructureCompat;
import com.simibubi.create.content.fluids.FluidPropagator;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

public final class FireHoseConnections {

	public enum Result {
		SUCCESS,
		MISSING_ENDPOINT,
		SAME_ENDPOINT,
		OUT_OF_RANGE
	}

	public record ConnectionAttempt(Result result, @Nullable FireHoseBlockEntity endpoint) {
		public boolean successful() {
			return result == Result.SUCCESS && endpoint != null;
		}
	}

	private FireHoseConnections() {
	}

	public static Result tryConnect(Level level, BlockPos firstPos, BlockPos secondPos) {
		if (level == null)
			return Result.MISSING_ENDPOINT;
		if (firstPos.equals(secondPos))
			return Result.SAME_ENDPOINT;

		FireHoseBlockEntity first = getEndpoint(level, firstPos);
		FireHoseBlockEntity second = getEndpoint(level, secondPos);
		if (first == null || second == null)
			return Result.MISSING_ENDPOINT;
		return tryConnect(first, second);
	}

	public static Result tryConnect(FireHoseBlockEntity first, FireHoseBlockEntity second) {
		if (first == null || second == null)
			return Result.MISSING_ENDPOINT;
		if (!first.allowsHoseConnection() || !second.allowsHoseConnection()) return Result.MISSING_ENDPOINT;
		if (first == second || first.getFireHoseEndpointId().equals(second.getFireHoseEndpointId()))
			return Result.SAME_ENDPOINT;
		if (!isWithinRange(first, second))
			return Result.OUT_OF_RANGE;

		Level firstLevel = first.getLevel();
		Level secondLevel = second.getLevel();
		if (firstLevel == null || secondLevel == null)
			return Result.MISSING_ENDPOINT;

		FireHoseBlockEntity controller = first.isController() || !second.isController() ? first : second;
		FireHoseBlockEntity partner = controller == first ? second : first;
		ResourceLocation appearance = FireHoseAppearances.selectForConnection(
			first.getHoseAppearanceId(), second.getHoseAppearanceId());
		// Both ends share one cross-section; the first endpoint defines it. Do
		// this before connecting so a copycat route is created with final width.
		FireHoseSize size = first.getHoseSize();
		first.setHoseSize(size);
		second.setHoseSize(size);

		disconnect(first);
		disconnect(second);

		controller.setFireHoseConnection(true, partner.getBlockPos(),
			SableStructureCompat.containingSubLevelId(partner.getLevel(), partner.getBlockPos()),
			partner.getFireHoseEndpointId(), false, appearance);
		partner.setFireHoseConnection(false, controller.getBlockPos(),
			SableStructureCompat.containingSubLevelId(controller.getLevel(), controller.getBlockPos()),
			controller.getFireHoseEndpointId(), false, appearance);
		markConnectionChanged(controller);
		markConnectionChanged(partner);
		return Result.SUCCESS;
	}

	/**
	 * Finds the nearest unconnected endpoint around {@code origin} and connects it.
	 * The search is performed in world space, then projected into Sable sub-levels
	 * when Sable is present. Moving contraption endpoints are handled separately.
	 */
	public static ConnectionAttempt tryConnectFirstFreeEndpoint(FireHoseBlockEntity origin) {
		return tryConnectFirstFreeEndpoint(origin, null);
	}

	public static ConnectionAttempt tryConnectFirstFreeEndpoint(FireHoseBlockEntity origin,
			@Nullable FireHoseConnectorBlockEntity requester) {
		FireHoseBlockEntity endpoint = findFirstFreeEndpoint(origin, requester);
		if (endpoint == null)
			return new ConnectionAttempt(Result.MISSING_ENDPOINT, null);
		Result result = tryConnect(origin, endpoint);
		return new ConnectionAttempt(result, result == Result.SUCCESS ? endpoint : null);
	}

	@Nullable
	public static FireHoseBlockEntity findFirstFreeEndpoint(FireHoseBlockEntity origin) {
		return findFirstFreeEndpoint(origin, null);
	}

	@Nullable
	public static FireHoseBlockEntity findFirstFreeEndpoint(FireHoseBlockEntity origin,
			@Nullable FireHoseConnectorBlockEntity requester) {
		return findFirstFreeEndpoint(origin, (int) Math.ceil(Config.hoseMaxLength + 1), requester);
	}

	/**
	 * Returns the first free endpoint found by expanding out from {@code origin}.
	 * Free-mode connector searches prefer unmanaged endpoints, then fall back
	 * to endpoints currently claimed by another connector.
	 */
	@Nullable
	public static FireHoseBlockEntity findFirstFreeEndpoint(FireHoseBlockEntity origin, int range) {
		return findFirstFreeEndpoint(origin, range, null);
	}

	@Nullable
	public static FireHoseBlockEntity findFirstFreeEndpoint(FireHoseBlockEntity origin, int range,
			@Nullable FireHoseConnectorBlockEntity requester) {
		if (origin == null || origin.getLevel() == null)
			return null;
		Level worldLevel = SableStructureCompat.worldLevel(origin);
		if (worldLevel == null)
			return null;

		int searchRange = Math.max(1, range);
		Vec3 center = worldCenter(origin);
		BlockPos centerPos = BlockPos.containing(center);
		FireHoseBlockEntity claimedFallback = null;
		for (int radius = 0; radius <= searchRange; radius++) {
			ArrayList<Vec3> shellCenters = new ArrayList<>();
			EndpointSearchResult worldEndpoint = findFreeEndpointInWorldShell(
				worldLevel, origin, center, centerPos, radius, searchRange, shellCenters, requester);
			if (worldEndpoint.preferred() != null)
				return worldEndpoint.preferred();
			if (claimedFallback == null && worldEndpoint.claimedFallback() != null)
				claimedFallback = worldEndpoint.claimedFallback();

			EndpointSearchResult subLevelEndpoint =
				findFreeEndpointInSubLevels(origin, worldLevel, shellCenters, requester);
			if (subLevelEndpoint.preferred() != null)
				return subLevelEndpoint.preferred();
			if (claimedFallback == null && subLevelEndpoint.claimedFallback() != null)
				claimedFallback = subLevelEndpoint.claimedFallback();
		}
		return claimedFallback;
	}

	public static void disconnect(FireHoseBlockEntity hose) {
		if (hose == null)
			return;

		Level level = hose.getLevel();
		BlockPos partnerPos = hose.getFireHosePartnerPos();
		hose.clearFireHoseConnection();
		markConnectionChanged(hose);

		if (level == null)
			return;
		FireHoseMovingEndpoints.disconnectAttachedTo(level, hose.getBlockPos());
		if (partnerPos == null)
			return;
		FireHoseBlockEntity partner = getEndpoint(level, partnerPos);
		if (partner == null) {
			FireHoseMovingEndpoints.disconnect(level, partnerPos, hose.getBlockPos());
			return;
		}
		boolean modernBackReference = hose.getFireHoseEndpointId().equals(partner.getFireHosePartnerEndpointId());
		boolean legacyBackReference = partner.getFireHosePartnerEndpointId() == null;
		if (hose.getBlockPos().equals(partner.getFireHosePartnerPos())
			&& (modernBackReference || legacyBackReference)) {
			partner.clearFireHoseConnection();
			markConnectionChanged(partner);
		}
	}

	public static boolean isWithinRange(Level level, BlockPos firstPos, BlockPos secondPos) {
		double maxLength = Config.hoseMaxLength + 1;
		return SableStructureCompat.distanceSquared(level, firstPos.getCenter(), secondPos.getCenter())
			<= maxLength * maxLength;
	}

	/**
	 * Range check for a candidate position that has no endpoint block entity
	 * yet. The candidate is projected into world space so Sable sub-level
	 * coordinates stay comparable with a real partner endpoint.
	 */
	public static boolean isWithinRangeFrom(Level level, BlockPos candidatePos, FireHoseBlockEntity partner) {
		if (level == null || candidatePos == null || partner == null || partner.getLevel() == null)
			return false;
		Level candidateWorld = SableStructureCompat.worldLevel(level, candidatePos);
		Level partnerWorld = SableStructureCompat.worldLevel(partner);
		if (candidateWorld == null || partnerWorld == null
			|| !candidateWorld.dimension().equals(partnerWorld.dimension()))
			return false;

		Vec3 candidateCenter = SableStructureCompat.projectToWorld(level, candidatePos.getCenter());
		double maxLength = Config.hoseMaxLength + 1;
		return candidateCenter.distanceToSqr(worldCenter(partner)) <= maxLength * maxLength;
	}

	public static boolean isWithinRange(FireHoseBlockEntity first, FireHoseBlockEntity second) {
		if (first == null || second == null || first.getLevel() == null || second.getLevel() == null)
			return false;
		Level firstWorld = SableStructureCompat.worldLevel(first);
		Level secondWorld = SableStructureCompat.worldLevel(second);
		if (firstWorld == null || secondWorld == null || !firstWorld.dimension().equals(secondWorld.dimension()))
			return false;

		double maxLength = Config.hoseMaxLength + 1;
		return worldCenter(first).distanceToSqr(worldCenter(second)) <= maxLength * maxLength;
	}

	public static Vec3 worldCenter(FireHoseBlockEntity hose) {
		return SableStructureCompat.transformPositionToWorld(hose, hose.getBlockPos().getCenter());
	}

	private static FireHoseBlockEntity getEndpoint(Level level, BlockPos pos) {
		BlockEntity be = level.getBlockEntity(pos);
		return be instanceof FireHoseBlockEntity hose ? hose : null;
	}

	private static EndpointSearchResult findFreeEndpointInWorldShell(Level worldLevel, FireHoseBlockEntity origin,
			Vec3 center, BlockPos centerPos, int radius, int range, ArrayList<Vec3> shellCenters,
			@Nullable FireHoseConnectorBlockEntity requester) {
		double maxDistance = (double) range * range;
		FireHoseBlockEntity claimedFallback = null;
		for (int x = -radius; x <= radius; x++) {
			for (int y = -radius; y <= radius; y++) {
				for (int z = -radius; z <= radius; z++) {
					if (Math.max(Math.max(Math.abs(x), Math.abs(y)), Math.abs(z)) != radius)
						continue;
					BlockPos pos = centerPos.offset(x, y, z);
					Vec3 posCenter = pos.getCenter();
					if (center.distanceToSqr(posCenter) > maxDistance)
						continue;
					shellCenters.add(posCenter);
					BlockEntity be = worldLevel.getBlockEntity(pos);
					if (!(be instanceof FireHoseBlockEntity hose) || !isConnectableFreeEndpoint(origin, hose))
						continue;
					if (!hose.isManagedByOtherConnector(requester))
						return new EndpointSearchResult(hose, claimedFallback);
					if (claimedFallback == null)
						claimedFallback = hose;
				}
			}
		}
		return new EndpointSearchResult(null, claimedFallback);
	}

	private static EndpointSearchResult findFreeEndpointInSubLevels(FireHoseBlockEntity origin, Level worldLevel,
			ArrayList<Vec3> worldCenters, @Nullable FireHoseConnectorBlockEntity requester) {
		if (worldCenters.isEmpty())
			return EndpointSearchResult.NONE;

		FireHoseBlockEntity claimedFallback = null;
		for (SableStructureCompat.SubLevelProjection projection :
				SableStructureCompat.projectWorldPositionsToSubLevels(worldLevel, worldCenters)) {
			Set<Long> seen = new HashSet<>();
			for (Vec3 localCenter : projection.positions()) {
				BlockPos localPos = BlockPos.containing(localCenter);
				if (!seen.add(localPos.asLong()))
					continue;
				BlockEntity be = projection.level().getBlockEntity(localPos);
				if (!(be instanceof FireHoseBlockEntity hose) || !isConnectableFreeEndpoint(origin, hose))
					continue;
				if (!hose.isManagedByOtherConnector(requester))
					return new EndpointSearchResult(hose, claimedFallback);
				if (claimedFallback == null)
					claimedFallback = hose;
			}
		}
		return new EndpointSearchResult(null, claimedFallback);
	}

	private static boolean isConnectableFreeEndpoint(FireHoseBlockEntity origin, FireHoseBlockEntity candidate) {
		return candidate != origin
			&& candidate.getFireHosePartnerPos() == null
			&& !candidate.getFireHoseEndpointId().equals(origin.getFireHoseEndpointId())
			&& isWithinRange(origin, candidate);
	}

	/** Refresh pipe networks at both the old and the new port position. */
	public static void notifyEndpointMoved(FireHoseBlockEntity endpoint, BlockPos oldPos, Direction oldFacing) {
		if (endpoint == null || endpoint.getLevel() == null || endpoint.getLevel().isClientSide)
			return;
		Level level = endpoint.getLevel();
		BlockPos oldBack = oldPos.relative(oldFacing.getOpposite());
		FluidPropagator.propagateChangedPipe(level, oldBack, level.getBlockState(oldBack));
		markConnectionChanged(endpoint);
	}

	static void markConnectionChanged(FireHoseBlockEntity hose) {
		hose.onFireHoseConnectionChanged();
		Level level = hose.getLevel();
		if (level == null)
			return;

		BlockPos pos = hose.getBlockPos();
		FluidPropagator.propagateChangedPipe(level, pos, level.getBlockState(pos));
		BlockPos backPos = pos.relative(hose.getBack());
		FluidPropagator.propagateChangedPipe(level, backPos, level.getBlockState(backPos));
	}

	private record EndpointSearchResult(
		@Nullable FireHoseBlockEntity preferred,
		@Nullable FireHoseBlockEntity claimedFallback
	) {
		private static final EndpointSearchResult NONE = new EndpointSearchResult(null, null);
	}
}
