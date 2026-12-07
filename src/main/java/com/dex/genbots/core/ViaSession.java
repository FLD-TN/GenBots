package com.dex.genbots.core;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * A ViaVersion connection for a bot (by reflection, ViaVersion is optional): without it ViaVersion knows no client
 * for the bot ("Could not find UserConnection") and plugins asking its version (ItemsAdder, ModelEngine...) get -1.
 * The bot "plays" the server's own version, so ViaVersion translates nothing. Its encoder sits before the discard
 * handler: it never sees a packet (the fake connection drops them first).
 */
final class ViaSession {

    private ViaSession() {
    }

    /** Null when done or ViaVersion is absent, else why it failed. */
    static String prepare(Channel channel, UUID uuid, String name, String beforeHandler) {
        Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        if (via == null || !via.isEnabled()) return null;
        try {
            ClassLoader loader = via.getClass().getClassLoader();
            Class<?> viaApi = loader.loadClass("com.viaversion.viaversion.api.Via");
            Class<?> managerType = loader.loadClass("com.viaversion.viaversion.api.ViaManager");
            Class<?> connType = loader.loadClass("com.viaversion.viaversion.api.connection.ConnectionManager");
            Class<?> userType = loader.loadClass("com.viaversion.viaversion.api.connection.UserConnection");
            Class<?> infoType = loader.loadClass("com.viaversion.viaversion.api.connection.ProtocolInfo");
            Class<?> versionType = loader.loadClass("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");
            Class<?> protocolsType = loader.loadClass("com.viaversion.viaversion.api.protocol.ProtocolManager");
            Class<?> serverVersionType = loader.loadClass("com.viaversion.viaversion.api.protocol.version.ServerProtocolVersion");
            Class<?> stateType = loader.loadClass("com.viaversion.viaversion.api.protocol.packet.State");
            Class<?> encoderType = loader.loadClass("com.viaversion.viaversion.bukkit.handlers.BukkitEncodeHandler");
            Object manager = viaApi.getMethod("getManager").invoke(null);
            Object connections = managerType.getMethod("getConnectionManager").invoke(manager);
            if (connType.getMethod("getConnectedClient", UUID.class).invoke(connections, uuid) != null) return null;
            Object protocols = managerType.getMethod("getProtocolManager").invoke(manager);
            Object serverVersion = protocolsType.getMethod("getServerProtocolVersion").invoke(protocols);
            Object version = serverVersionType.getMethod("highestSupportedProtocolVersion").invoke(serverVersion);
            Object user = loader.loadClass("com.viaversion.viaversion.connection.UserConnectionImpl")
                    .getConstructor(Channel.class, boolean.class).newInstance(channel, false);
            Object info = userType.getMethod("getProtocolInfo").invoke(user);
            infoType.getMethod("setUuid", UUID.class).invoke(info, uuid);
            infoType.getMethod("setUsername", String.class).invoke(info, name);
            infoType.getMethod("setProtocolVersion", versionType).invoke(info, version);
            infoType.getMethod("setServerProtocolVersion", versionType).invoke(info, version);
            infoType.getMethod("setState", stateType).invoke(info, stateType.getField("PLAY").get(null));
            loader.loadClass("com.viaversion.viaversion.protocol.ProtocolPipelineImpl").getConstructor(userType)
                    .newInstance(user);
            userType.getMethod("setActive", boolean.class).invoke(user, false);
            ChannelHandler encoder = (ChannelHandler) encoderType.getConstructor(userType).newInstance(user);
            channel.pipeline().addBefore(beforeHandler, "via-encoder", encoder);
            connType.getMethod("onLoginSuccess", userType).invoke(connections, user);
            return null;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }

    /** Drops the bot's ViaVersion connection when it leaves. */
    static void release(UUID uuid) {
        Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        if (via == null || !via.isEnabled()) return;
        try {
            ClassLoader loader = via.getClass().getClassLoader();
            Class<?> viaApi = loader.loadClass("com.viaversion.viaversion.api.Via");
            Class<?> managerType = loader.loadClass("com.viaversion.viaversion.api.ViaManager");
            Class<?> connType = loader.loadClass("com.viaversion.viaversion.api.connection.ConnectionManager");
            Class<?> userType = loader.loadClass("com.viaversion.viaversion.api.connection.UserConnection");
            Object manager = viaApi.getMethod("getManager").invoke(null);
            Object connections = managerType.getMethod("getConnectionManager").invoke(manager);
            Object user = connType.getMethod("getConnectedClient", UUID.class).invoke(connections, uuid);
            if (user != null) connType.getMethod("onDisconnect", userType).invoke(connections, user);
        } catch (Throwable ignored) {
            // ViaVersion cleans its own list when the channel closes anyway
        }
    }
}
