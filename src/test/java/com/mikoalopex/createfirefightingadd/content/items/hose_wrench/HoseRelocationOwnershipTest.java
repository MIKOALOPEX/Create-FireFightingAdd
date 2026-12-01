package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import com.mikoalopex.createfirefightingadd.CreateFireFightingAdd;

import net.minecraft.nbt.CompoundTag;

/**
 * Protocol checks for the shared hose-relocation owner marker.
 *
 * <p>The key and value format are shared with Create: Powertrain. A foreign
 * owner must never be overwritten by a claim and must never be removed by a
 * release, so the two mods cannot both hold a pending relocation. The empty
 * string is intentionally treated as foreign, matching the other mod's
 * reader/writer.</p>
 */
public final class HoseRelocationOwnershipTest {
    private static final String OTHER_MOD = "createpowertrain";

    public static void main(String[] args) {
        CompoundTag data = new CompoundTag();
        check(HoseRelocationOwnership.OWNER_KEY.equals("CreateAddHoseRelocationOwner"),
            "The shared owner key must stay stable");
        check("createfirefightingadd".equals(CreateFireFightingAdd.MODID),
            "The owner value must be this mod id");
        check(HoseRelocationOwnership.owner(data) == null, "Missing marker must read as free");
        check(!HoseRelocationOwnership.isOwnedByOther(data), "Missing marker is not foreign");
        check(HoseRelocationOwnership.claim(data), "A free marker can be claimed");
        check(CreateFireFightingAdd.MODID.equals(HoseRelocationOwnership.owner(data)),
            "Claim writes this mod id");
        check(HoseRelocationOwnership.claim(data), "Re-claiming an owned marker succeeds");
        check(!HoseRelocationOwnership.isOwnedByOther(data), "Our marker is not foreign");
        check(HoseRelocationOwnership.release(data), "Our marker can be released");
        check(HoseRelocationOwnership.owner(data) == null, "Release removes our key");
        check(!HoseRelocationOwnership.release(data), "Releasing a free marker is a no-op");

        data.putString(HoseRelocationOwnership.OWNER_KEY, OTHER_MOD);
        check(HoseRelocationOwnership.isOwnedByOther(data), "Foreign owner is recognized");
        check(!HoseRelocationOwnership.claim(data), "Foreign owner cannot be claimed");
        check(OTHER_MOD.equals(HoseRelocationOwnership.owner(data)),
            "Failed claim leaves the foreign owner untouched");
        check(!HoseRelocationOwnership.release(data), "Foreign owner cannot be released");
        check(OTHER_MOD.equals(HoseRelocationOwnership.owner(data)),
            "Failed release leaves the foreign owner untouched");

        data.putString(HoseRelocationOwnership.OWNER_KEY, "");
        check(HoseRelocationOwnership.isOwnedByOther(data), "Empty owner is foreign");
        check(!HoseRelocationOwnership.claim(data), "Empty owner cannot be claimed");
        check(!HoseRelocationOwnership.release(data), "Empty owner cannot be released");

        data.remove(HoseRelocationOwnership.OWNER_KEY);
        data.putString(HoseRelocationOwnership.OWNER_KEY, CreateFireFightingAdd.MODID);
        check(HoseRelocationOwnership.release(data), "Our marker is released after reinsertion");
        check(HoseRelocationOwnership.owner(data) == null, "Released marker stays absent");

        System.out.println("Hose wrench relocation owner protocol passed");
    }

    private static void check(boolean result, String message) {
        if (!result)
            throw new AssertionError(message);
    }
}
