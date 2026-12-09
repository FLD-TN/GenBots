package com.dex.genbots.core;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * The server player of a bot. The server never runs the physics of a player (its client does), so the bot runs them
 * itself from {@link Body#tick}: vanilla {@code travel} with the bot's keys, exactly like a client would.
 */
final class BotEntity extends ServerPlayer {

    /**
     * The client options of a bot: Vietnamese, view distance 4 (the server loads chunks around it as for a real
     * player), all skin layers, right handed.
     */
    private static final ClientInformation CLIENT = new ClientInformation("vi_vn", 4,
            net.minecraft.world.entity.player.ChatVisiblity.FULL, true, 0x7F,
            net.minecraft.world.entity.HumanoidArm.RIGHT, false, true, net.minecraft.server.level.ParticleStatus.ALL);

    /** True only while the bot moves itself: vanilla then simulates this player like a mob. */
    private boolean manual;
    private boolean removing;

    BotEntity(MinecraftServer server, ServerLevel level, GameProfile profile) {
        super(server, level, profile, CLIENT);
    }

    void removing(boolean removing) {
        this.removing = removing;
    }

    /** All skin layers (hat, jacket, sleeves...) shown, like the default client options. */
    void showSkinLayers() {
        getEntityData().set(DATA_PLAYER_MODE_CUSTOMISATION, (byte) 0x7F);
    }

    @Override
    public void doTick() {
        if (removing) return;
        super.doTick();
    }

    /**
     * Never pushed by other entities. A real player's push from the server is undone by its own client; a bot has
     * none, so walking into it pushed it for real (owner 09/12: bots pushed out of the safe spawn into the PvP area).
     * Knockback from hits is separate and still works.
     */
    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public void travel(Vec3 input) {
        // vanilla's own call (aiStep) is skipped: the bot travels once per tick from its keys
        if (manual) super.travel(input);
    }

    @Override
    public boolean canSimulateMovement() {
        return manual || super.canSimulateMovement();
    }

    @Override
    public boolean isEffectiveAi() {
        return manual || super.isEffectiveAi();
    }

    @Override
    protected boolean isLocalClientAuthoritative() {
        return manual || super.isLocalClientAuthoritative();
    }

    void travelInput(float strafe, float forward) {
        manual = true;
        try {
            super.travel(new Vec3(strafe, 0.0, forward));
        } finally {
            manual = false;
        }
    }

    void syncEquipment() {
        try {
            detectEquipmentUpdates();
        } catch (Throwable ignored) {
            // only the attribute refresh of the held item: next tick does it again
        }
    }
}
