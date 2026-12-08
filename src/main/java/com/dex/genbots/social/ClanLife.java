package com.dex.genbots.social;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.genbots.bot.Role;
import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.item.GenItems;
import com.dex.gencore.util.BlockPos;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Bots in clans, like players (owner 08/12), always through the real commands (/clan ..., /tpa, /sell), so GenClans /
 * GenCore rules hold for them:
 * <ul>
 * <li>no clan: asks in chat to join one; a bot leading a clan with room answers, invites it, it accepts and
 * /tpa's to the leader who accepts; or it creates its own clan (confirm menu clicked);</li>
 * <li>a leader without a base: finds a free cube near, walks there, places its core, /clan sethome, puts
 * generators, protection blocks and a chest (spare items in it);</li>
 * <li>with a base: /clan home now and then, farms by the generators (picking up drops), /sell all, places more
 * generators from its bag; the leader /clan nangcap's; members leave sometimes, a leader alone long disbands.</li>
 * </ul>
 * Who leads which clan is remembered in data/bot-clans.yml (a returning bot keeps its clan: same name, same UUID).
 */
public final class ClanLife {

    private static final String[] NAME_A = {"Shadow", "Dark", "Storm", "Blood", "Night", "Iron", "Ghost", "Fire", "Ice",
            "Wolf", "Dragon", "Thunder", "Long", "Phong", "Hac", "Thien", "Bao", "Ho", "Soi", "Viet", "Sky", "Neo", "Toxic"};
    private static final String[] NAME_B = {"Team", "Clan", "Squad", "Legion", "Gang", "Army", "Bang", "Hoi", "VN", "Crew",
            "Kings", "Lords", "Esports", "Zone", "X", "Pro", "Boys"};

    private final GenBotsPlugin plugin;
    private final Random r = new Random();
    private final File file;
    private boolean enabled = true;
    private double createChance = 0.25;
    private double askChance = 0.6;
    private int maxMembers = 4;
    private int baseRadius = 160;
    private double leaveChance = 0.03;
    private double disbandChance = 0.02;
    private final Map<UUID, UUID> leaders = new HashMap<>();
    private final Map<UUID, Long> nextAt = new HashMap<>();
    private final Map<UUID, Long> pending = new HashMap<>();
    private final Map<UUID, Long> chestPlaced = new HashMap<>();

    public ClanLife(GenBotsPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data/bot-clans.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String k : y.getKeys(false)) {
            try {
                leaders.put(UUID.fromString(k), UUID.fromString(y.getString(k, "")));
            } catch (IllegalArgumentException ignored) {
                // a broken line
            }
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 200L, 100L);
    }

    public void load(Cfg c) {
        enabled = c.bool("clans.enabled", true);
        createChance = c.num("clans.create-chance", 0.25);
        askChance = c.num("clans.ask-chance", 0.6);
        maxMembers = Math.max(2, c.integer("clans.max-members", 4));
        baseRadius = Math.max(32, c.integer("clans.base-radius", 160));
        leaveChance = c.num("clans.leave-chance", 0.03);
        disbandChance = c.num("clans.disband-chance", 0.02);
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        leaders.forEach((bot, clan) -> y.set(bot.toString(), clan.toString()));
        try {
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (Exception e) {
            plugin.getLogger().warning("Could not save bot-clans.yml: " + e.getMessage());
        }
    }

    // ---- decisions --------------------------------------------------------------------------------------------------

    private void tick() {
        if (!enabled || GenCorePlugin.instance() == null) return;
        long now = System.currentTimeMillis();
        List<Bot> bots = new ArrayList<>(plugin.manager().bots());
        java.util.Collections.shuffle(bots, r);
        int done = 0;
        for (Bot b : bots) {
            if (done >= 3) break;
            Long at = nextAt.get(b.uuid());
            if (at == null) {
                // a new bot settles in first
                nextAt.put(b.uuid(), now + (30 + r.nextInt(90)) * 1000L);
                continue;
            }
            if (now < at) continue;
            // clan bots live for their clan: they decide often; the others now and then (joining only)
            nextAt.put(b.uuid(), now + (b.role() == Role.CLAN ? 30 + r.nextInt(60) : 120 + r.nextInt(180)) * 1000L);
            if (!b.body().placed() || b.brain() == null || b.brain().busy() || b.departing()) continue;
            Long p = pending.get(b.uuid());
            if (p != null && now < p) continue;
            try {
                decide(b);
            } catch (Throwable t) {
                plugin.getLogger().fine("clan life " + b.name() + ": " + t);
            }
            done++;
        }
        nextAt.keySet().removeIf(id -> plugin.manager().bot(id) == null);
    }

    private void decide(Bot b) {
        UUID clan = GenMenuApi.clanOf(b.uuid());
        boolean clanBot = b.role() == Role.CLAN;
        if (clan == null) {
            leaders.remove(b.uuid());
            Bot leader = recruiter(b);
            if (!clanBot) {
                // owner 08/12: ~70% of all bots in a clan: spawn / roaming bots join one until the share is met
                if (leader != null && inClanShare() < plugin.settings().clanShare && r.nextDouble() < askChance) ask(b, leader);
                return;
            }
            if (leader != null && r.nextDouble() < askChance) {
                ask(b, leader);
            } else if (r.nextDouble() < createChance) {
                create(b);
            }
            return;
        }
        boolean leads = clan.equals(leaders.get(b.uuid()));
        if (!clanBot) {
            if (!leads && r.nextDouble() < leaveChance * 0.5) leave(b);
            return;
        }
        List<BlockPos> cores = GenMenuApi.clanCores(clan);
        Player p = b.player();
        if (cores.isEmpty()) {
            if (leads) claim(b, clan);
            else if (r.nextDouble() < 0.3) tpaToLeader(b, clan);
            return;
        }
        double roll = r.nextDouble();
        if (roll < 0.4) farmAtBase(b, cores);
        else if (roll < 0.6 && (has(p, it -> isKind(it, GenItems.Kind.GENERATOR)) || has(p, it -> isKind(it, GenItems.Kind.PROTECTION)))) buildAtBase(b, cores, false);
        else if (roll < 0.8) farmWarzone(b);
        else if (roll < 0.83 && leads) {
            // more member slots, paid from what the bot sold (GenClans says no when the money is short)
            p.performCommand("clan nangcap");
            MenuClicker.confirmLater(plugin, p, 6);
        }
        else if (roll < 0.83 + leaveChance && !leads) leave(b);
        else if (leads && GenMenuApi.clanMembers(clan).size() <= 1 && roll > 1 - disbandChance) disband(b);
    }

    /** Share of the bots online in a clan. */
    private double inClanShare() {
        List<Bot> all = plugin.manager().bots();
        if (all.isEmpty()) return 1;
        int in = 0;
        for (Bot o : all) if (GenMenuApi.clanOf(o.uuid()) != null) in++;
        return (double) in / all.size();
    }

    /** Off to the warzone, then to a map generator there (Activities: farm, pick up, /sell all). */
    private void farmWarzone(Bot b) {
        Player p = b.player();
        String zone = plugin.settings().rule("Outpost2") != null ? "Outpost2" : null;
        UUID id = b.uuid();
        if (zone != null && !p.getWorld().getName().equals(zone)) {
            pending.put(id, System.currentTimeMillis() + 20_000L);
            p.performCommand("warp warzone");
            later(200, () -> {
                Bot nb = plugin.manager().bot(id);
                if (nb != null && plugin.activities() != null) plugin.activities().farmMapGen(nb);
            });
            return;
        }
        if (plugin.activities() != null) plugin.activities().farmMapGen(b);
    }

    /** A bot leading a clan with room, online. */
    private Bot recruiter(Bot asker) {
        for (Bot o : plugin.manager().bots()) {
            if (o == asker || !o.body().placed()) continue;
            UUID c = leaders.get(o.uuid());
            if (c == null || !c.equals(GenMenuApi.clanOf(o.uuid()))) continue;
            Collection<UUID> m = GenMenuApi.clanMembers(c);
            if (m.size() < maxMembers) return o;
        }
        return null;
    }

    /** Asks in chat, the leader answers, invites, it accepts and /tpa's to the leader, who accepts. */
    private void ask(Bot b, Bot leader) {
        long now = System.currentTimeMillis();
        pending.put(b.uuid(), now + 60_000L);
        pending.put(leader.uuid(), now + 60_000L);
        plugin.chat().say(b, "clan-ask");
        UUID bid = b.uuid(), lid = leader.uuid();
        String bname = b.name(), lname = leader.name();
        later(80 + r.nextInt(120), () -> {
            Bot l = plugin.manager().bot(lid);
            if (l == null) return;
            plugin.chat().say(l, "clan-reply", "%player%", bname);
            l.player().performCommand("clan invite " + bname);
            later(60 + r.nextInt(100), () -> {
                Bot nb = plugin.manager().bot(bid);
                if (nb == null || GenMenuApi.clanOf(bid) != null) return;
                nb.player().performCommand("clan accept");
                MenuClicker.confirmLater(plugin, nb.player(), 5);
                later(60 + r.nextInt(60), () -> {
                    Bot nb2 = plugin.manager().bot(bid);
                    Bot l2 = plugin.manager().bot(lid);
                    if (nb2 == null || l2 == null || GenMenuApi.clanOf(bid) == null) return;
                    plugin.chat().say(nb2, "clan-thanks", "%player%", lname);
                    // only clan bots go to the leader: spawn / roaming bots stay where their role is
                    if (nb2.role() != Role.CLAN) return;
                    nb2.player().performCommand("tpa " + lname);
                    later(40 + r.nextInt(80), () -> {
                        Bot l3 = plugin.manager().bot(lid);
                        if (l3 != null) l3.player().performCommand("tpaccept " + bname);
                    });
                });
            });
        });
    }

    private void tpaToLeader(Bot b, UUID clan) {
        for (Map.Entry<UUID, UUID> e : leaders.entrySet()) {
            if (!clan.equals(e.getValue())) continue;
            Bot l = plugin.manager().bot(e.getKey());
            if (l == null || l.brain() == null || l.brain().busy()) return;
            if (l.player().getWorld() == b.player().getWorld()
                    && l.player().getLocation().distanceSquared(b.player().getLocation()) < 30 * 30) return;
            String bname = b.name();
            b.player().performCommand("tpa " + l.name());
            UUID lid = l.uuid();
            later(40 + r.nextInt(80), () -> {
                Bot l2 = plugin.manager().bot(lid);
                if (l2 != null) l2.player().performCommand("tpaccept " + bname);
            });
            return;
        }
    }

    private void create(Bot b) {
        String name = NAME_A[r.nextInt(NAME_A.length)] + NAME_B[r.nextInt(NAME_B.length)];
        if (r.nextDouble() < 0.3) name += (1 + r.nextInt(99));
        if (name.length() > 14) name = name.substring(0, 14);
        Player p = b.player();
        pending.put(b.uuid(), System.currentTimeMillis() + 20_000L);
        p.performCommand("clan create " + name);
        MenuClicker.confirmLater(plugin, p, 6);
        UUID id = b.uuid();
        later(40, () -> {
            UUID clan = GenMenuApi.clanOf(id);
            if (clan != null) {
                leaders.put(id, clan);
                save();
                plugin.getLogger().info("[clans] " + b.name() + " created a clan (" + clanName(clan) + ")");
            }
        });
    }

    private void leave(Bot b) {
        plugin.chat().say(b, "clan-leave");
        Player p = b.player();
        later(60, () -> {
            if (!p.isOnline()) return;
            p.performCommand("clan leave");
            MenuClicker.confirmLater(plugin, p, 6);
        });
    }

    private void disband(Bot b) {
        Player p = b.player();
        p.performCommand("clan disband");
        MenuClicker.confirmLater(plugin, p, 6);
        UUID id = b.uuid();
        later(40, () -> {
            if (GenMenuApi.clanOf(id) == null && leaders.remove(id) != null) save();
        });
    }

    // ---- base -------------------------------------------------------------------------------------------------------

    /**
     * Finds a free cube near, walks in, places the core (and says yes to "Bạn chắc chứ?"), /clan sethome, builds.
     * In the base world only: elsewhere it goes there first. A leader without a core gets one (as players buy it).
     */
    private void claim(Bot b, UUID clan) {
        Player p = b.player();
        UUID id = b.uuid();
        GenCorePlugin gc = GenCorePlugin.instance();
        String base = gc.settings().baseWorld();
        if (!p.getWorld().getName().equals(base)) {
            pending.put(id, System.currentTimeMillis() + 20_000L);
            p.performCommand("spawn");
            return;
        }
        if (!has(p, it -> isKind(it, GenItems.Kind.CORE))) p.getInventory().addItem(gc.items().core());
        CubeFinder.Found f = CubeFinder.near(p.getLocation(), baseRadius, 80, r);
        if (f == null) {
            claimFail(b, "no free cube within " + baseRadius + " blocks");
            return;
        }
        pending.put(id, System.currentTimeMillis() + 5 * 60_000L);
        b.brain().travel(f.stand(), 1.2, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null) return;
            Player np = nb.player();
            if (!hold(np, it -> isKind(it, GenItems.Kind.CORE))) {
                pending.remove(id);
                return;
            }
            Block floor = f.core().getBlock().getRelative(BlockFace.DOWN);
            nb.brain().stay(100, false);
            later(10, () -> {
                nb.body().useOn(floor, BlockFace.UP);
                // GenCore asks "Bạn chắc chứ?" before the core goes down
                MenuClicker.confirmLater(plugin, np, 8);
                later(50, () -> {
                    pending.remove(id);
                    if (GenMenuApi.clanCores(clan).isEmpty()) {
                        claimFail(nb, "core not placed at " + f.core().getBlockX() + " " + f.core().getBlockY() + " "
                                + f.core().getBlockZ() + " (see GenCore's message to the bot)");
                        return;
                    }
                    plugin.getLogger().info("[clans] " + nb.name() + " claimed a cube for " + clanName(clan) + " at "
                            + f.core().getBlockX() + " " + f.core().getBlockY() + " " + f.core().getBlockZ());
                    np.performCommand("clan sethome");
                    plugin.chat().say(nb, "clan-base");
                    buildAt(nb, f.core(), true);
                });
            });
        });
    }

    private final Map<UUID, Long> failLogged = new HashMap<>();

    private void claimFail(Bot b, String why) {
        long now = System.currentTimeMillis();
        Long last = failLogged.get(b.uuid());
        if (last != null && now - last < 10 * 60_000L) return;
        failLogged.put(b.uuid(), now);
        plugin.getLogger().info("[clans] " + b.name() + " could not claim a cube: " + why);
    }

    private static String clanName(UUID clan) {
        try {
            String n = GenCorePlugin.instance().clans().name(clan);
            return n == null ? clan.toString() : n;
        } catch (Throwable t) {
            return clan.toString();
        }
    }

    /** For /gb clans: leader -> clan of the bots, and how many cores each has. */
    public List<String> report() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<UUID, UUID> e : leaders.entrySet()) {
            Bot l = plugin.manager().bot(e.getKey());
            int members = 0;
            for (Bot o : plugin.manager().bots()) if (e.getValue().equals(GenMenuApi.clanOf(o.uuid()))) members++;
            out.add("&f" + clanName(e.getValue()) + " &8- &7chủ: &f" + (l == null ? "(offline)" : l.name())
                    + " &8- &7bot online: &f" + members + " &8- &7lõi: &f" + GenMenuApi.clanCores(e.getValue()).size());
        }
        return out;
    }

    private void buildAtBase(Bot b, List<BlockPos> cores, boolean first) {
        BlockPos c = cores.get(r.nextInt(cores.size()));
        World w = Bukkit.getWorld(c.world());
        if (w == null || w != b.player().getWorld()) {
            b.player().performCommand("clan home");
            return;
        }
        Location core = new Location(w, c.x(), c.y(), c.z());
        Location stand = plugin.pathfinder().randomSpot(core, 3, r);
        if (stand == null) return;
        UUID id = b.uuid();
        b.brain().travel(stand, 1.2, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb != null) buildAt(nb, core, first);
        });
    }

    /**
     * Around a core: generators on free floor spots, a protection block or two, and once a chest with the spare
     * items of the bag. One placement every few ticks, like a player clicking.
     */
    private void buildAt(Bot b, Location core, boolean first) {
        Player p = b.player();
        List<Block> spots = new ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (Math.abs(dx) < 2 && Math.abs(dz) < 2) continue;
                Block floor = core.clone().add(dx, -1, dz).getBlock();
                Block at = floor.getRelative(BlockFace.UP);
                if (floor.getType().isSolid() && at.getType().isAir() && at.getRelative(BlockFace.UP).getType().isAir()
                        && at.getLocation().distanceSquared(p.getLocation()) < 4.2 * 4.2) {
                    spots.add(floor);
                }
            }
        }
        java.util.Collections.shuffle(spots, r);
        b.brain().stay(40 + spots.size() * 8, true);
        int[] delay = {10};
        int placed = 0;
        for (Block floor : spots) {
            if (placed >= 6) break;
            Predicate<ItemStack> what = placed < 4 ? it -> isKind(it, GenItems.Kind.GENERATOR) : it -> isKind(it, GenItems.Kind.PROTECTION);
            placed++;
            later(delay[0], () -> {
                if (!p.isOnline() || p.isDead()) return;
                if (hold(p, what)) b.body().useOn(floor, BlockFace.UP);
            });
            delay[0] += 8 + r.nextInt(10);
        }
        // owner 08/12: the core wrapped in protection blocks (the ring around it)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                Block floor = core.clone().add(dx, -1, dz).getBlock();
                Block at = floor.getRelative(BlockFace.UP);
                if (!floor.getType().isSolid() || !at.getType().isAir()) continue;
                if (at.getLocation().add(0.5, 0, 0.5).distanceSquared(p.getLocation()) < 1.2) continue;
                later(delay[0], () -> {
                    if (!p.isOnline() || p.isDead()) return;
                    if (hold(p, it -> isKind(it, GenItems.Kind.PROTECTION))) b.body().useOn(floor, BlockFace.UP);
                });
                delay[0] += 6 + r.nextInt(8);
            }
        }
        b.brain().stay(delay[0] + 40, true);
        if (first || !chestPlaced.containsKey(b.uuid())) {
            Block floor = spots.isEmpty() ? null : spots.get(spots.size() - 1);
            if (floor != null) {
                later(delay[0] + 10, () -> placeChest(b, floor));
            }
        }
    }

    /** A chest by the base with what it carries spare (generators and blocks it could not place, extra food). */
    private void placeChest(Bot b, Block floor) {
        Player p = b.player();
        if (!p.isOnline() || p.isDead()) return;
        PlayerInventory inv = p.getInventory();
        if (!inv.contains(Material.CHEST)) inv.addItem(new ItemStack(Material.CHEST));
        if (!hold(p, it -> it.getType() == Material.CHEST)) return;
        if (!b.body().useOn(floor, BlockFace.UP)) return;
        chestPlaced.put(b.uuid(), System.currentTimeMillis());
        Block at = floor.getRelative(BlockFace.UP);
        if (!(at.getState() instanceof Chest chest)) return;
        for (int i = 9; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType().isAir()) continue;
            if (isKind(it, GenItems.Kind.GENERATOR) || isKind(it, GenItems.Kind.PROTECTION) || it.getType().isEdible()) {
                var left = chest.getBlockInventory().addItem(it);
                inv.setItem(i, left.isEmpty() ? null : left.values().iterator().next());
            }
        }
    }

    /** /clan home now and then, then stands by the generators (drops get picked up walking), then /sell all. */
    private void farmAtBase(Bot b, List<BlockPos> cores) {
        BlockPos c = cores.get(r.nextInt(cores.size()));
        Player p = b.player();
        World w = Bukkit.getWorld(c.world());
        if (w == null) return;
        if (p.getWorld() != w || p.getLocation().distanceSquared(new Location(w, c.x(), c.y(), c.z())) > 60 * 60) {
            p.performCommand("clan home");
            nextAt.put(b.uuid(), System.currentTimeMillis() + 15_000L);
            return;
        }
        Location stand = plugin.pathfinder().randomSpot(new Location(w, c.x(), c.y(), c.z()), 4, r);
        if (stand == null) return;
        UUID id = b.uuid();
        b.brain().travel(stand, 1.0, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null) return;
            int ticks = (60 + r.nextInt(120)) * 20;
            nb.brain().stay(ticks, true);
            later(ticks + 20, () -> {
                Bot nb2 = plugin.manager().bot(id);
                if (nb2 != null && !nb2.brain().busy()) nb2.player().performCommand("sell all");
            });
        });
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static boolean isKind(ItemStack it, GenItems.Kind kind) {
        if (it == null || it.getType().isAir()) return false;
        try {
            return GenCorePlugin.instance().items().is(it, kind);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean has(Player p, Predicate<ItemStack> what) {
        for (ItemStack it : p.getInventory().getContents()) if (what.test(it)) return true;
        return false;
    }

    /** Puts a matching item in the hand (hotbar slot 8, swapped in from the bag). */
    static boolean hold(Player p, Predicate<ItemStack> what) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (!what.test(it)) continue;
            if (i != 8) {
                ItemStack other = inv.getItem(8);
                inv.setItem(8, it);
                inv.setItem(i, other);
            }
            inv.setHeldItemSlot(8);
            return true;
        }
        return false;
    }

    private void later(long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, r, ticks);
    }
}
