package com.dex.genbots.play;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import com.dex.gencore.config.Cfg;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.persistence.PersistentDataType;

/**
 * Less litter from bot deaths (owner 08/12: bots drop like players, but they never run out of items, so the warzone
 * filled up): what a bot drops on death goes away after a while if nobody picks it up, and only so many of those
 * items lie around one spot (the oldest go first). Players' own drops are never touched.
 */
public final class DropCleaner implements Listener {

    private record Death(World world, double x, double y, double z, int tick) {
    }

    private final GenBotsPlugin plugin;
    private final NamespacedKey key;
    private boolean enabled = true;
    private int seconds = 60;
    private int maxNear = 40;
    private int radius = 24;
    private final Deque<Death> deaths = new ArrayDeque<>();
    /** Bot drops lying around, oldest first: entity id -> when it goes. */
    private final LinkedHashMap<UUID, Long> tracked = new LinkedHashMap<>();

    public DropCleaner(GenBotsPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "bot-drop-until");
        Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 100L, 40L);
    }

    public void load(Cfg c) {
        enabled = c.bool("drops.enabled", true);
        seconds = Math.max(5, c.integer("drops.bot-item-seconds", 60));
        maxNear = Math.max(1, c.integer("drops.max-near", 40));
        radius = Math.max(4, c.integer("drops.near-radius", 24));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBotDeath(PlayerDeathEvent e) {
        if (!enabled || !GenBotsApi.isBot(e.getPlayer())) return;
        Location l = e.getPlayer().getLocation();
        deaths.addLast(new Death(l.getWorld(), l.getX(), l.getY(), l.getZ(), Bukkit.getCurrentTick()));
        while (deaths.size() > 64) deaths.pollFirst();
    }

    /** The death drops spawn right after the death event, where the bot died. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent e) {
        if (!enabled || deaths.isEmpty()) return;
        int now = Bukkit.getCurrentTick();
        while (!deaths.isEmpty() && now - deaths.peekFirst().tick() > 2) deaths.pollFirst();
        Location l = e.getLocation();
        for (Death d : deaths) {
            if (d.world() != l.getWorld()) continue;
            double dx = d.x() - l.getX(), dy = d.y() - l.getY(), dz = d.z() - l.getZ();
            if (dx * dx + dy * dy + dz * dz > 9) continue;
            long until = System.currentTimeMillis() + seconds * 1000L;
            Item item = e.getEntity();
            item.getPersistentDataContainer().set(key, PersistentDataType.LONG, until);
            tracked.put(item.getUniqueId(), until);
            cap(l);
            return;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        tracked.remove(e.getItem().getUniqueId());
    }

    /** Too many bot drops around this spot: the oldest go. */
    private void cap(Location at) {
        List<Item> near = new ArrayList<>();
        for (UUID id : tracked.keySet()) {
            Entity en = Bukkit.getEntity(id);
            if (!(en instanceof Item it) || !it.isValid() || it.getWorld() != at.getWorld()) continue;
            if (it.getLocation().distanceSquared(at) <= (double) radius * radius) near.add(it);
        }
        for (int i = 0; i < near.size() - maxNear; i++) {
            Item it = near.get(i);
            tracked.remove(it.getUniqueId());
            it.remove();
        }
    }

    private void sweep() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Long>> itr = tracked.entrySet().iterator();
        while (itr.hasNext()) {
            Map.Entry<UUID, Long> e = itr.next();
            Entity en = Bukkit.getEntity(e.getKey());
            if (en == null || !en.isValid()) {
                // picked up, merged, or in an unloaded chunk (that one is checked when its chunk loads again)
                if (now > e.getValue()) itr.remove();
                continue;
            }
            if (now > e.getValue()) {
                en.remove();
                itr.remove();
            }
        }
    }

    /** A chunk back in memory: bot drops whose time passed while it was unloaded go now. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoad(org.bukkit.event.world.EntitiesLoadEvent e) {
        long now = System.currentTimeMillis();
        for (Entity en : e.getEntities()) {
            if (!(en instanceof Item it)) continue;
            Long until = it.getPersistentDataContainer().get(key, PersistentDataType.LONG);
            if (until == null) continue;
            if (now > until) it.remove();
            else tracked.put(it.getUniqueId(), until);
        }
    }
}
