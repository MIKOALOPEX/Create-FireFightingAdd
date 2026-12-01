package com.mikoalopex.createfirefightingadd.content.items.hose_wrench;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Text shown only while a port relocation is waiting for its target.
 *
 * <p>Create resolves displayed bindings through
 * {@code KeyMapping#getTranslatedKeyMessage} (see {@code AllKeys#getBoundKey}).
 * The same call is used here so the label always follows the player's real
 * "use" binding instead of a hard-coded mouse button.</p>
 */
public final class HoseRepositionHint {
    /** Opaque ARGB red for HUD text; the RGB-only preview constant would be transparent here. */
    public static final int RED = 0xFFFF5555;

    private HoseRepositionHint() {
    }

    public static Component cancelText() {
        KeyMapping use = Minecraft.getInstance().options.keyUse;
        Component key = use.getTranslatedKeyMessage();
        return Component.translatable("createfirefightingadd.hose_wrench.reposition.cancel", key);
    }
}
