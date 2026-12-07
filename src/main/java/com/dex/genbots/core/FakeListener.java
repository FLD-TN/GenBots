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
    private final java.util.function.Consumer<String> onKick;

    FakeListener(MinecraftServer server, Connection connection, ServerPlayer player, CommonListenerCookie cookie,
            int ping, java.util.function.Consumer<String> onKick) {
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
        String why = reason(details);
        if (ignored(why)) return;
        onKick.accept(why + " (" + Body.caller() + ")");
    }

    /**
     * Kicks that only mean "this is not a real client": PacketEvents (its own plugin, GrimAC's and ZNPCsPlus' copies)
     * kicks a player it could not hook into; a bot has no client to hook into (ProtocolLib wraps its channel, so
     * PacketEvents does not see it as a fake one). Such plugins just leave the bot alone.
     */
    private static boolean ignored(String reason) {
        return reason != null && reason.contains("PacketEvents failed to inject");
    }

    @Override
    public void onDisconnect(DisconnectionDetails details) {
        onKick.accept("connection closed: " + reason(details) + " (" + Body.caller() + ")");
    }

    private static String reason(DisconnectionDetails d) {
        try {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(io.papermc.paper.adventure.PaperAdventure.asAdventure(d.reason()));
        } catch (Throwable t) {
            return String.valueOf(d.reason());
        }
    }

    /** What the client says once it has drawn the world: until then the player cannot be hurt. */
    void markLoaded() {
        handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
    }
}
