package com.dex.genbots.core;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * A PacketEvents user for a bot (the standalone {@code packetevents} plugin, by reflection; it is optional). Plugins
 * built on it skip players it does not know: UnlimitedNameTags draws no nametag for them, PacketEvents itself kicks
 * them on join. The user is keyed by the bot's own channel, set before the join, so PacketEvents finds it whatever
 * wraps the channel later (ProtocolLib). Packets sent to it end in the fake connection's discard handler.
 * GrimAC and ZNPCsPlus carry their own copies of PacketEvents: they still do not know the bot (Grim does not check it).
 */
final class PacketEventsSession {

    private PacketEventsSession() {
    }

    private static ClassLoader loader() {
        Plugin pe = Bukkit.getPluginManager().getPlugin("packetevents");
        return pe == null || !pe.isEnabled() ? null : pe.getClass().getClassLoader();
    }

    /** Null when done or PacketEvents is absent, else why it failed. */
    static String prepare(Object channel, UUID uuid, String name, int entityId) {
        ClassLoader loader = loader();
        if (loader == null) return null;
        try {
            // getAPI() returns an anonymous (non-public) class: call through the public API types, never getClass()
            Class<?> apiType = loader.loadClass("com.github.retrooper.packetevents.PacketEventsAPI");
            Object api = loader.loadClass("com.github.retrooper.packetevents.PacketEvents").getMethod("getAPI").invoke(null);
            Object protocols = apiType.getMethod("getProtocolManager").invoke(api);
            Class<?> protocolType = loader.loadClass("com.github.retrooper.packetevents.manager.protocol.ProtocolManager");
            Class<?> serverManagerType = loader.loadClass("com.github.retrooper.packetevents.manager.server.ServerManager");
            Class<?> serverVersionType = loader.loadClass("com.github.retrooper.packetevents.manager.server.ServerVersion");
            Object serverManager = apiType.getMethod("getServerManager").invoke(api);
            Object serverVersion = serverManagerType.getMethod("getVersion").invoke(serverManager);
            Object clientVersion = serverVersionType.getMethod("toClientVersion").invoke(serverVersion);
            Class<?> stateType = loader.loadClass("com.github.retrooper.packetevents.protocol.ConnectionState");
            Class<?> versionType = loader.loadClass("com.github.retrooper.packetevents.protocol.player.ClientVersion");
            Class<?> profileType = loader.loadClass("com.github.retrooper.packetevents.protocol.player.UserProfile");
            Class<?> userType = loader.loadClass("com.github.retrooper.packetevents.protocol.player.User");
            Object profile = profileType.getConstructor(UUID.class, String.class).newInstance(uuid, name);
            Object user = userType.getConstructor(Object.class, stateType, versionType, profileType)
                    .newInstance(channel, stateType.getField("PLAY").get(null), clientVersion, profile);
            userType.getMethod("setEntityId", int.class).invoke(user, entityId);
            protocolType.getMethod("setChannel", UUID.class, Object.class).invoke(protocols, uuid, channel);
            protocolType.getMethod("setUser", Object.class, userType).invoke(protocols, channel, user);
            // PacketEvents' own encoder, last in the pipeline: "silent" sends (written from its context, as
            // UnlimitedNameTags does) need it, and packets passing it go on to the discard handler
            try {
                String encoderName = (String) loader.loadClass("com.github.retrooper.packetevents.PacketEvents")
                        .getField("ENCODER_NAME").get(null);
                io.netty.channel.Channel ch = (io.netty.channel.Channel) channel;
                if (ch.pipeline().get(encoderName) == null) {
                    Object encoder = loader.loadClass("io.github.retrooper.packetevents.injector.handlers.PacketEventsEncoder")
                            .getConstructor(userType).newInstance(user);
                    ch.pipeline().addLast(encoderName, (io.netty.channel.ChannelHandler) encoder);
                }
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                return "user set, encoder not added (" + c.getClass().getSimpleName() + ": " + c.getMessage() + ")";
            }
            return null;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }

    /** Forgets the bot's user and channel when it leaves. */
    static void release(Object channel, UUID uuid) {
        ClassLoader loader = loader();
        if (loader == null) return;
        try {
            // getAPI() returns an anonymous (non-public) class: call through the public API types, never getClass()
            Class<?> apiType = loader.loadClass("com.github.retrooper.packetevents.PacketEventsAPI");
            Object api = loader.loadClass("com.github.retrooper.packetevents.PacketEvents").getMethod("getAPI").invoke(null);
            Object protocols = apiType.getMethod("getProtocolManager").invoke(api);
            Class<?> protocolType = loader.loadClass("com.github.retrooper.packetevents.manager.protocol.ProtocolManager");
            protocolType.getMethod("removeUser", Object.class).invoke(protocols, channel);
            try {
                protocolType.getMethod("removeChannelById", UUID.class).invoke(protocols, uuid);
            } catch (NoSuchMethodException e) {
                protocolType.getMethod("removeChannel", Object.class).invoke(protocols, channel);
            }
        } catch (Throwable ignored) {
            // a closed channel is dropped by PacketEvents' own cleanup anyway
        }
    }
}
