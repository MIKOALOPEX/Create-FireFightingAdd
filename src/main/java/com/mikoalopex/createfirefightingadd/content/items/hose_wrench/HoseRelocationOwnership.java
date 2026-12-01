package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import org.jetbrains.annotations.Nullable;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;

/**
 * Cross-mod owner marker for the hose-wrench waiting state.
 *
 * <p>This is the shared protocol with Create: Powertrain, stored in the
 * player's persistent data so neither mod needs a compile-time dependency:
 * string key {@value #OWNER_KEY}, value is the owning mod id. A mod may claim
 * the marker only when it is absent or already owned by that mod, and may clear
 * it only when the value is its own id. A foreign owner is never overwritten or
 * cleared, so both mods cannot hold a pending relocation at the same time.</p>
 */
public final class HoseRelocationOwnership {
    public static final String OWNER_KEY = "CreateAddHoseRelocationOwner";

    private HoseRelocationOwnership() {
    }

    @Nullable
    public static String owner(Player player) {
        return owner(player.getPersistentData());
    }

    @Nullable
    static String owner(CompoundTag data) {
        return data.contains(OWNER_KEY, Tag.TAG_STRING) ? data.getString(OWNER_KEY) : null;
    }

    public static boolean isOwnedByOther(Player player) {
        return isOwnedByOther(player.getPersistentData());
    }

    static boolean isOwnedByOther(CompoundTag data) {
        String owner = owner(data);
        return owner != null && !CreateFireFightingAdd.MODID.equals(owner);
    }

    /** Claims the marker only when it is free or already ours. */
    public static boolean claim(Player player) {
        return claim(player.getPersistentData());
    }

    static boolean claim(CompoundTag data) {
        String owner = owner(data);
        if (owner != null && !CreateFireFightingAdd.MODID.equals(owner))
            return false;
        data.putString(OWNER_KEY, CreateFireFightingAdd.MODID);
        return true;
    }

    /** Clears the marker only when this mod owns it. */
    public static boolean release(Player player) {
        return release(player.getPersistentData());
    }

    static boolean release(CompoundTag data) {
        if (!CreateFireFightingAdd.MODID.equals(owner(data)))
            return false;
        data.remove(OWNER_KEY);
        return true;
    }
}
