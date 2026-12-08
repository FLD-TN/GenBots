package com.dex.genbots.core;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerMoveEvent;

/**
 * One bot as the server sees it: a {@link ServerPlayer} on a fake connection. All the NMS of GenBots is in this
 * package: a new Minecraft version only needs this package fixed.
 * <p>
 * Life: {@link #preLogin} (async, like a real login: LuckPerms loads the user there), {@link #create},
 * {@link #login} (PlayerLoginEvent: LuckPerms injects its permissions), {@link #place} (PlayerJoinEvent, TAB,
 * online count), then {@link #tick} every tick, {@link #respawn} after a death and {@link #remove}.
 */
public final class Body {

    private static final Logger LOG = Logger.getLogger("GenBots");

    private final MinecraftServer server;
    private final PlayerList playerList;
    private final BotEntity entity;
    private final FakeConnection connection;
    private final CommonListenerCookie cookie;
    private final InetSocketAddress address;
    private FakeListener listener;
    private volatile Vec3 knockback;
    private boolean placed;
    private boolean removed;
    private boolean usingOwned;
    private int ping;

    private Body(MinecraftServer server, BotEntity entity, FakeConnection connection, CommonListenerCookie cookie,
            InetSocketAddress address, int ping) {
        this.server = server;
        this.playerList = server.getPlayerList();
        this.entity = entity;
        this.connection = connection;
        this.cookie = cookie;
        this.address = address;
        this.ping = ping;
        int id = entity.getId();
        connection.motionSink(p -> onMotion(id, p));
    }

    /** The async pre-login every plugin sees for a real player. False when a plugin refused it. Off the main thread. */
    public static boolean preLogin(String name, UUID uuid, InetAddress ip) {
        AsyncPlayerPreLoginEvent e = new AsyncPlayerPreLoginEvent(name, ip, ip, uuid, false,
                Bukkit.createProfile(uuid, name));
        Bukkit.getPluginManager().callEvent(e);
        return e.getLoginResult() == AsyncPlayerPreLoginEvent.Result.ALLOWED;
    }

    /** A bot standing at {@code at}, not on the server yet. Main thread. */
    public static Body create(UUID uuid, String name, String skinValue, String skinSignature, Location at,
            InetSocketAddress address, int ping) {
        MinecraftServer server = ((CraftServer) Bukkit.getServer()).getServer();
        GameProfile profile = profile(uuid, name, skinValue, skinSignature);
        BotEntity entity = new BotEntity(server, ((CraftWorld) at.getWorld()).getHandle(), profile);
        entity.absSnapTo(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
        FakeConnection connection = new FakeConnection(address);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        return new Body(server, entity, connection, cookie, address, ping);
    }

    private static GameProfile profile(UUID uuid, String name, String value, String signature) {
        if (value == null || value.isBlank()) return new GameProfile(uuid, name);
        Property p = new Property("textures", value, signature == null || signature.isBlank() ? null : signature);
        return new GameProfile(uuid, name, new PropertyMap(ImmutableMultimap.of("textures", p)));
    }

    /** PlayerLoginEvent (LuckPerms sets the permissions up here). False when a plugin refused it. */
    public boolean login(String hostname) {
        PlayerLoginEvent e = new PlayerLoginEvent(bukkit(), hostname, address.getAddress(), address.getAddress());
        Bukkit.getPluginManager().callEvent(e);
        return e.getResult() == PlayerLoginEvent.Result.ALLOWED;
    }

    /** Joins the server: PlayerJoinEvent, TAB, the online count. */
    private static boolean peLogged;

    public void place(java.util.function.Consumer<String> onKick) {
        if (placed) return;
        placed = true;
        String via = ViaSession.prepare(connection.channel, entity.getUUID(), entity.getScoreboardName(),
                "genbots_discard");
        if (via != null) LOG.warning("ViaVersion session for bot " + entity.getScoreboardName() + " failed: " + via);
        String pe = PacketEventsSession.prepare(connection.channel, entity.getUUID(), entity.getScoreboardName(),
                entity.getId());
        if (pe != null) LOG.warning("PacketEvents user for bot " + entity.getScoreboardName() + " failed: " + pe);
        else if (!peLogged) {
            peLogged = true;
            LOG.info("PacketEvents: bots are registered (UnlimitedNameTags can draw their nametags)");
        }
        playerList.placeNewPlayer(connection, entity, cookie);
        listener = new FakeListener(server, connection, entity, cookie, ping, onKick);
        entity.connection = listener;
        entity.showSkinLayers();
        listener.markLoaded();
    }

    public Player bukkit() {
        return entity.getBukkitEntity();
    }

    public UUID uuid() {
        return entity.getUUID();
    }

    public boolean placed() {
        return placed && !removed;
    }

    public boolean alive() {
        return placed() && !entity.isRemoved() && entity.isAlive();
    }

    public boolean onGround() {
        return entity.onGround();
    }

    public boolean horizontalCollision() {
        return entity.horizontalCollision;
    }

    public boolean inWater() {
        return entity.isInWater();
    }

    public boolean inLava() {
        return entity.isInLava();
    }

    public boolean onClimbable() {
        return entity.onClimbable();
    }

    public boolean usingItem() {
        return entity.isUsingItem();
    }

    public double velX() {
        return entity.getDeltaMovement().x;
    }

    public double velY() {
        return entity.getDeltaMovement().y;
    }

    public double velZ() {
        return entity.getDeltaMovement().z;
    }

    public float fallDistance() {
        return (float) entity.fallDistance;
    }

    public int ping() {
        return ping;
    }

    public void ping(int ms) {
        this.ping = ms;
        if (listener != null) listener.ping(ms);
    }

    private void onMotion(int id, ClientboundSetEntityMotionPacket p) {
        if (p.getId() != id) return;
        Vec3 v = p.getMovement();
        if (v != null && Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z)) knockback = v;
    }

    /**
     * One client tick: vanilla's living tick, then the keys of {@code in} through vanilla movement (same speed,
     * jump, sprint, friction, collision and fall damage as a client), then PlayerMoveEvent.
     */
    public void tick(Input in) {
        if (!placed() || entity.isRemoved()) return;
        CraftPlayer b = entity.getBukkitEntity();
        boolean alive = entity.isAlive();
        if (alive) {
            entity.setYRot(in.yaw);
            entity.setXRot(Math.max(-90f, Math.min(90f, in.pitch)));
            entity.setYHeadRot(in.yaw);
            entity.setShiftKeyDown(in.sneak);
            entity.setJumping(in.jump);
            useItem(in.use, b);
        }
        Location before = b.getLocation();
        entity.doTick();
        if (!alive || !entity.isAlive() || entity.isRemoved()) return;
        // what a client confirms after a teleport to another world (accept teleport) and once it has drawn the world
        // (player loaded): until then the server keeps the player invulnerable. A bot sends neither: confirm here,
        // or a bot that changed worlds (warp warzone) could never be hurt again.
        if (entity.isChangingDimension()) entity.hasChangedDimension();
        if (!listener.hasClientLoaded()) listener.markLoaded();
        // no ground loaded under / ahead of it yet (just joined, teleported): wait like a client on the
        // loading screen instead of falling through
        if (!loaded(entity.getX(), entity.getZ()) || !loaded(entity.getX() + entity.getDeltaMovement().x * 4,
                entity.getZ() + entity.getDeltaMovement().z * 4)) {
            entity.setDeltaMovement(Vec3.ZERO);
            return;
        }
        Vec3 kb = knockback;
        if (kb != null) {
            knockback = null;
            entity.setDeltaMovement(kb);
        }
        boolean using = entity.isUsingItem();
        boolean sprint = in.sprint && in.forward > 0.75f && !in.sneak && !using && b.getFoodLevel() > 6
                && !(entity.horizontalCollision && !in.jump);
        if (entity.isSprinting() != sprint) entity.setSprinting(sprint);
        float slow = in.sneak ? 0.3f : 1f;
        if (using) slow *= 0.2f;
        double speed = entity.getAttributeValue(Attributes.MOVEMENT_SPEED);
        if (Double.isFinite(speed) && speed >= 0) entity.setSpeed((float) speed);
        entity.travelInput(in.strafe * slow, in.forward * slow);
        Location after = b.getLocation();
        if (!sameSpot(before, after)) {
            PlayerMoveEvent e = new PlayerMoveEvent(b, before.clone(), after.clone());
            Bukkit.getPluginManager().callEvent(e);
            if (!placed() || entity.isRemoved()) return;
            if (!b.getWorld().equals(after.getWorld()) || !sameSpot(b.getLocation(), after)) {
                // a plugin teleported the bot during the event: keep that
                sync();
                return;
            }
            Location to = e.getTo();
            if (e.isCancelled() || to == null || !sameSpot(to, after)) {
                Location back = e.isCancelled() || to == null ? before : to;
                entity.absSnapTo(back.getX(), back.getY(), back.getZ(), back.getYaw(), back.getPitch());
                entity.setDeltaMovement(Vec3.ZERO);
            }
        }
        sync();
    }

    private boolean loaded(double x, double z) {
        return entity.level().hasChunk(net.minecraft.util.Mth.floor(x) >> 4, net.minecraft.util.Mth.floor(z) >> 4);
    }

    private static boolean sameSpot(Location a, Location b) {
        return a.getWorld() == b.getWorld() && a.getX() == b.getX() && a.getY() == b.getY() && a.getZ() == b.getZ()
                && a.getYaw() == b.getYaw() && a.getPitch() == b.getPitch();
    }

    private void sync() {
        entity.level().getChunkSource().move(entity);
        if (entity.connection != null) entity.connection.resetPosition();
    }

    private void useItem(Input.Use use, CraftPlayer b) {
        if (use == Input.Use.NONE) {
            if (usingOwned) {
                entity.stopUsingItem();
                usingOwned = false;
            }
            return;
        }
        InteractionHand hand = use == Input.Use.MAIN_HAND ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        if (entity.isUsingItem()) return;
        var item = entity.getItemInHand(hand);
        if (item.isEmpty() || b.hasCooldown(b.getInventory().getItem(hand == InteractionHand.MAIN_HAND
                ? org.bukkit.inventory.EquipmentSlot.HAND : org.bukkit.inventory.EquipmentSlot.OFF_HAND))) {
            return;
        }
        // right click with the item, as the client's use-item packet does (eating, shield...)
        entity.gameMode.useItem(entity, entity.level(), item, hand);
        usingOwned = entity.isUsingItem();
    }

    /** Left click on an entity: vanilla attack (cooldown, crits, sweep, knockback, events) and the arm swing. */
    /** Chat lines shown to this bot, plain text (null: none). */
    public void chatSink(java.util.function.Consumer<String> sink) {
        connection.chatSink(sink);
    }

    /**
     * Right click with the main hand item on a face of {@code against}, as the client's use-item-on packet does:
     * places a block (BlockPlaceEvent and every plugin rule apply), opens a chest... True when it did something.
     */
    public boolean useOn(org.bukkit.block.Block against, org.bukkit.block.BlockFace face) {
        if (!alive() || against == null) return false;
        net.minecraft.core.Direction dir;
        try {
            dir = net.minecraft.core.Direction.valueOf(face.name());
        } catch (IllegalArgumentException e) {
            return false;
        }
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(against.getX(), against.getY(), against.getZ());
        Vec3 hit = Vec3.atCenterOf(pos).add(dir.getStepX() * 0.5, dir.getStepY() * 0.5, dir.getStepZ() * 0.5);
        net.minecraft.world.phys.BlockHitResult bhr = new net.minecraft.world.phys.BlockHitResult(hit, dir, pos, false);
        var item = entity.getItemInHand(InteractionHand.MAIN_HAND);
        var res = entity.gameMode.useItemOn(entity, entity.level(), item, InteractionHand.MAIN_HAND, bhr);
        entity.swing(InteractionHand.MAIN_HAND, true);
        return res.consumesAction();
    }

    /** Left click on a block (no breaking): what plugins see as a click (envoy crates, buttons on signs...). */
    public void clickBlock(org.bukkit.block.Block block, org.bukkit.block.BlockFace face) {
        if (!alive() || block == null) return;
        CraftPlayer b = entity.getBukkitEntity();
        org.bukkit.event.player.PlayerInteractEvent e = new org.bukkit.event.player.PlayerInteractEvent(b,
                org.bukkit.event.block.Action.LEFT_CLICK_BLOCK, b.getInventory().getItemInMainHand(), block, face,
                org.bukkit.inventory.EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(e);
        entity.swing(InteractionHand.MAIN_HAND, true);
    }

    public void attack(Entity target) {
        if (!alive()) return;
        entity.syncEquipment();
        entity.getBukkitEntity().attack(target);
        entity.getBukkitEntity().swingMainHand();
    }

    /** Left click in the air. */
    public void swing() {
        if (alive()) entity.getBukkitEntity().swingMainHand();
    }

    /** The death screen's respawn button. */
    public void respawn() {
        if (!placed() || entity.isAlive()) return;
        listener.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        listener.markLoaded();
    }

    /** Leaves the server (PlayerQuitEvent, TAB). {@code quitMessage}: the quit line in chat like a real player. */
    public void remove(boolean quitMessage) {
        if (!placed || removed) {
            connection.close();
            return;
        }
        removed = true;
        try {
            entity.disconnect();
            Component msg = playerList.remove(entity);
            entity.removing(true);
            if (quitMessage && msg != null && !msg.equals(Component.empty())) {
                playerList.broadcastSystemMessage(io.papermc.paper.adventure.PaperAdventure.asVanilla(msg), false);
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Bot " + entity.getScoreboardName() + " did not leave cleanly", t);
        } finally {
            ViaSession.release(entity.getUUID());
            PacketEventsSession.release(connection.channel, entity.getUUID());
            connection.close();
        }
    }

    /** The first plugin class on the stack (who kicked a bot), for the log. */
    static String caller() {
        return StackWalker.getInstance().walk(s -> s.map(f -> f.getClassName())
                .filter(c -> !c.startsWith("com.dex.genbots.") && !c.startsWith("net.minecraft.")
                        && !c.startsWith("org.bukkit.") && !c.startsWith("io.papermc.") && !c.startsWith("java.")
                        && !c.startsWith("jdk.") && !c.startsWith("com.destroystokyo.") && !c.startsWith("io.netty.")
                        && !c.startsWith("ca.spottedleaf.") && !c.startsWith("sun."))
                .findFirst().orElse("server"));
    }
}
