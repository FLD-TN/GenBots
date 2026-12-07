package com.dex.genbots.core;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * The game listener of a bot. Nobody ticks it (the fake connection is not in the server's connection list), so keep
 * alive and idle kick never run. A kick (another plugin, the same name logging in) goes to {@link #onKick} so the bot
 * manager removes the bot its own way.
 */
final class FakeListener extends ServerGamePacketListenerImpl {

    private volatile int ping;
    private final Runnable onKick;

    FakeListener(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie,
            int ping, Runnable onKick) {
        super(server, connection, player, cookie);
        this.ping = ping;
        this.onKick = onKick;
    }

    void ping(int ms) {
        this.ping = Math.max(0, Math.min(999, ms));
    }

    @Override
    public int latency() {
        return ping;
    }

    @Override
    protected void keepConnectionAlive() {
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        onKick.run();
    }

    @Override
    public void onDisconnect(DisconnectionDetails details) {
        onKick.run();
    }

    /** What the client says once it has drawn the world: until then the player cannot be hurt. */
    void markLoaded() {
        handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
    }
}
