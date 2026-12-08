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
    private double warzoneChance = 0.12;
    /** Clan bots off to the warzone: not called home before this time. */
    private final Map<UUID, Long> away = new HashMap<>();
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
        warzoneChance = c.num("clans.warzone-chance", 0.12);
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
        // owner 08/12: clan bots live at their base: a wall of protection blocks around it, AFK inside (Brain idle
        // brings them home with /clan home); now and then out to the warzone map generators
        Location core = nearestCore(b, cores);
        boolean atBase = core != null && p.getWorld() == core.getWorld() && p.getLocation().distanceSquared(core) < 20 * 20;
        if (atBase && wallMissing(core) > 0 && r.nextDouble() < 0.85) {
            fortify(b, core, null);
            return;
        }
        double roll = r.nextDouble();
        if (roll < warzoneChance) {
            away.put(b.uuid(), System.currentTimeMillis() + (180 + r.nextInt(180)) * 1000L);
            farmWarzone(b);
        } else if (roll < warzoneChance + 0.15 && atBase && has(p, it -> isKind(it, GenItems.Kind.GENERATOR))) {
            buildAtBase(b, cores, false);
        } else if (roll < warzoneChance + 0.35 && atBase) {
            p.performCommand("sell all");
        } else if (roll < warzoneChance + 0.38 && leads) {
            // more member slots, paid from what the bot sold (GenClans says no when the money is short)
            p.performCommand("clan nangcap");
            MenuClicker.confirmLater(plugin, p, 6);
        }
        else if (roll > 1 - leaveChance && !leads) leave(b);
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
                    plugin.chat().say(nb, "clan-base");
                    Location core = f.core().getBlock().getLocation();
                    // generators by the core first, then the wall (it ends with /clan sethome inside)
                    goInside(nb, core, () -> {
                        Bot nb2 = plugin.manager().bot(id);
                        if (nb2 == null) return;
                        int took = buildAt(nb2, core, true);
                        later(took + 20, () -> {
                            Bot nb3 = plugin.manager().bot(id);
                            if (nb3 != null) fortify(nb3, core, null);
                        });
                    });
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

    private String wallText(UUID clan) {
        List<BlockPos> cores = GenMenuApi.clanCores(clan);
        if (cores.isEmpty()) return "";
        BlockPos c = cores.get(0);
        World w = Bukkit.getWorld(c.world());
        if (w == null || !w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) return "";
        int left = wallMissing(new Location(w, c.x(), c.y(), c.z()));
        return left == 0 ? " &8- &atường đủ" : " &8- &7tường thiếu: &e" + left + " &8(" + c.x() + " " + c.y() + " " + c.z() + ")";
    }

    /** For /gb clans: leader -> clan of the bots, and how many cores each has. */
    public List<String> report() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<UUID, UUID> e : leaders.entrySet()) {
            Bot l = plugin.manager().bot(e.getKey());
            int members = 0;
            for (Bot o : plugin.manager().bots()) if (e.getValue().equals(GenMenuApi.clanOf(o.uuid()))) members++;
            out.add("&f" + clanName(e.getValue()) + " &8- &7chủ: &f" + (l == null ? "(offline)" : l.name())
                    + " &8- &7bot online: &f" + members + " &8- &7lõi: &f" + GenMenuApi.clanCores(e.getValue()).size()
                    + wallText(e.getValue()));
        }
        return out;
    }

    private void buildAtBase(Bot b, List<BlockPos> cores, boolean first) {
        Location core = nearestCore(b, cores);
        if (core == null) return;
        if (core.getWorld() != b.player().getWorld()) {
            b.player().performCommand("clan home");
            return;
        }
        UUID id = b.uuid();
        goInside(b, core, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb != null) buildAt(nb, core, first);
        });
    }

    /**
     * From inside the base: generators on the ring 2 blocks out (GenCore: generators keep 1 block from the core),
     * and once a chest with the spare items of the bag. One placement every few ticks, like a player clicking.
     * Returns the ticks it takes.
     */
    private int buildAt(Bot b, Location core, boolean first) {
        Player p = b.player();
        List<Block> spots = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != 2) continue;
                Block floor = core.clone().add(dx, -1, dz).getBlock();
                Block at = floor.getRelative(BlockFace.UP);
                if (floor.getType().isSolid() && at.getType().isAir()
                        && at.getLocation().add(0.5, 0.5, 0.5).distanceSquared(p.getEyeLocation()) < 4.3 * 4.3) {
                    spots.add(floor);
                }
            }
        }
        java.util.Collections.shuffle(spots, r);
        int delay = 10;
        int placed = 0;
        for (Block floor : spots) {
            if (placed >= 4) break;
            placed++;
            later(delay, () -> {
                if (!p.isOnline() || p.isDead()) return;
                if (hold(p, it -> isKind(it, GenItems.Kind.GENERATOR))) b.body().useOn(floor, BlockFace.UP);
            });
            delay += 8 + r.nextInt(10);
        }
        if ((first || !chestPlaced.containsKey(b.uuid())) && spots.size() > placed) {
            Block floor = spots.get(spots.size() - 1);
            later(delay + 10, () -> placeChest(b, floor));
            delay += 20;
        }
        b.brain().stay(delay + 40, true);
        return delay;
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

    // ---- the wall ---------------------------------------------------------------------------------------------------

    /** Wall ring: 3 blocks out from the core (GenCore core.place-gap 2: protection blocks keep 2 blocks away). */
    private static final int WALL = 3;
    private static final int WALL_HIGH = 2;

    private record WallSpot(Block click, Block at, int layer) {
    }

    /** Wall blocks still to place around this core (where there is ground to build on). */
    private List<WallSpot> wallTodo(Location core) {
        List<WallSpot> out = new ArrayList<>();
        for (int layer = 0; layer < WALL_HIGH; layer++) {
            for (int dx = -WALL; dx <= WALL; dx++) {
                for (int dz = -WALL; dz <= WALL; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != WALL) continue;
                    Block at = core.clone().add(dx, layer, dz).getBlock();
                    if (!at.getType().isAir()) continue;
                    Block below = at.getRelative(BlockFace.DOWN);
                    // the first layer stands on solid ground; the second on the first (placed before it)
                    if (layer == 0 && !below.getType().isSolid()) continue;
                    if (layer > 0) {
                        Block ground = core.clone().add(dx, -1, dz).getBlock();
                        if (!ground.getType().isSolid()) continue;
                    }
                    out.add(new WallSpot(below, at, layer));
                }
            }
        }
        return out;
    }

    /** A protection block that is a full block (no plate, door, gate: the wall is stacked). */
    private static boolean wallBlock(ItemStack it) {
        return isKind(it, GenItems.Kind.PROTECTION) && it.getType().isOccluding();
    }

    private int wallMissing(Location core) {
        return wallTodo(core).size();
    }

    /**
     * Wraps the base: a wall of protection blocks 2 high, 3 blocks out from the core (generators inside it), built
     * from the four spots inside next to the core, then /clan sethome there so /clan home lands inside.
     */
    private void fortify(Bot b, Location core, Runnable done) {
        List<WallSpot> todo = wallTodo(core);
        if (todo.isEmpty()) {
            if (done != null) done.run();
            return;
        }
        Player p = b.player();
        int have = 0;
        for (ItemStack it : p.getInventory().getContents()) if (wallBlock(it)) have += it.getAmount();
        if (have < todo.size()) restock(p, todo.size() - have + 8);
        List<Location> stands = insideSpots(core);
        if (stands.isEmpty()) return;
        // each block from the inside spot nearest to it
        Map<Location, List<WallSpot>> byStand = new java.util.LinkedHashMap<>();
        for (Location s0 : stands) byStand.put(s0, new ArrayList<>());
        for (WallSpot w : todo) {
            Location best = null;
            double bd = Double.MAX_VALUE;
            Location c = w.at().getLocation().add(0.5, 0.5, 0.5);
            for (Location s0 : stands) {
                double d = s0.distanceSquared(c);
                if (d < bd) {
                    bd = d;
                    best = s0;
                }
            }
            byStand.get(best).add(w);
        }
        List<Map.Entry<Location, List<WallSpot>>> legs = new ArrayList<>();
        for (Map.Entry<Location, List<WallSpot>> e : byStand.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            e.getValue().sort(java.util.Comparator.comparingInt(WallSpot::layer));
            legs.add(e);
        }
        UUID id = b.uuid();
        pending.put(id, System.currentTimeMillis() + 3 * 60_000L);
        wallLeg(id, legs, 0, core, done);
    }

    private void wallLeg(UUID id, List<Map.Entry<Location, List<WallSpot>>> legs, int i, Location core, Runnable done) {
        Bot b = plugin.manager().bot(id);
        if (b == null || !b.body().placed()) {
            pending.remove(id);
            return;
        }
        if (i >= legs.size()) {
            pending.remove(id);
            Player p = b.player();
            if (p.getLocation().distanceSquared(core) < 3 * 3) p.performCommand("clan sethome");
            int left = wallMissing(core);
            if (left == 0) plugin.getLogger().info("[clans] " + b.name() + " walled the base of " + clanName(GenMenuApi.clanOf(id)));
            else plugin.getLogger().fine("[clans] " + b.name() + " wall: " + left + " blocks left");
            b.brain().stay(200 + r.nextInt(400), false);
            if (done != null) done.run();
            return;
        }
        Location stand = legs.get(i).getKey();
        List<WallSpot> spots = legs.get(i).getValue();
        Runnable place = () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null) return;
            Player p = nb.player();
            int delay = 6;
            for (WallSpot w : spots) {
                later(delay, () -> {
                    if (!p.isOnline() || p.isDead() || !w.at().getType().isAir() || w.click().getType().isAir()) return;
                    if (hold(p, ClanLife::wallBlock)) nb.body().useOn(w.click(), BlockFace.UP);
                });
                delay += 5 + r.nextInt(6);
            }
            nb.brain().stay(delay + 20, false);
            later(delay + 10, () -> wallLeg(id, legs, i + 1, core, done));
        };
        moveTo(b, stand, place);
    }

    /** More protection blocks in the bag (as a player buys them in /shop): the cheaper kinds. */
    private void restock(Player p, int amount) {
        try {
            GenCorePlugin gc = GenCorePlugin.instance();
            List<com.dex.gencore.config.Types.Protection> ps = new ArrayList<>(gc.types().protections());
            ps.removeIf(x -> x.tier() > 3);
            if (ps.isEmpty()) return;
            var pr = ps.get(r.nextInt(ps.size()));
            while (amount > 0) {
                int n = Math.min(64, amount);
                p.getInventory().addItem(gc.items().protection(pr, n));
                amount -= n;
            }
        } catch (Throwable ignored) {
            // GenCore changed its item API
        }
    }

    // ---- at the base ------------------------------------------------------------------------------------------------

    /** The spots right by the core, inside the wall (the four corners, where the bot stands). */
    private static List<Location> insideSpots(Location core) {
        List<Location> out = new ArrayList<>();
        int[][] corners = {{1, 1}, {-1, 1}, {1, -1}, {-1, -1}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] c : corners) {
            Block at = core.clone().add(c[0], 0, c[1]).getBlock();
            if (!at.getRelative(BlockFace.DOWN).getType().isSolid() || !at.getType().isAir()
                    || !at.getRelative(BlockFace.UP).getType().isAir()) continue;
            out.add(at.getLocation().add(0.5, 0, 0.5));
            if (out.size() >= 4) break;
        }
        return out;
    }

    private void goInside(Bot b, Location core, Runnable then) {
        List<Location> in = insideSpots(core);
        if (in.isEmpty()) {
            then.run();
            return;
        }
        Location to = in.get(r.nextInt(in.size()));
        moveTo(b, to, then);
    }

    /** To a spot by the core: far = travel there, then the last steps exactly. */
    private void moveTo(Bot b, Location to, Runnable then) {
        Location me = b.player().getLocation();
        if (me.getWorld() == to.getWorld() && me.distanceSquared(to) < 0.8 * 0.8) {
            then.run();
            return;
        }
        UUID id = b.uuid();
        Runnable last = () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null) return;
            if (nb.player().getLocation().distanceSquared(to) < 0.8 * 0.8) then.run();
            else nb.brain().walkTo(to, 0.5, then);
        };
        if (me.getWorld() == to.getWorld() && me.distanceSquared(to) < 14 * 14) last.run();
        else b.brain().travel(to, 2.0, last);
    }

    private static Location nearestCore(Bot b, List<BlockPos> cores) {
        Location best = null;
        double bd = Double.MAX_VALUE;
        Location me = b.player().getLocation();
        for (BlockPos c : cores) {
            World w = Bukkit.getWorld(c.world());
            if (w == null) continue;
            Location l = new Location(w, c.x(), c.y(), c.z());
            double d = w == me.getWorld() ? l.distanceSquared(me) : 1e12;
            if (best == null || d < bd) {
                best = l;
                bd = d;
            }
        }
        return best;
    }

    /** The base of a clan bot (its clan's core nearest to it), or null. */
    public Location baseOf(Bot b) {
        if (!enabled) return null;
        UUID clan = GenMenuApi.clanOf(b.uuid());
        if (clan == null) return null;
        List<BlockPos> cores = GenMenuApi.clanCores(clan);
        return cores.isEmpty() ? null : nearestCore(b, cores);
    }

    /** A spot inside the base to stand AFK at, or null. */
    public Location afkSpot(Location core) {
        List<Location> in = insideSpots(core);
        return in.isEmpty() ? null : in.get(r.nextInt(in.size()));
    }

    /** Off to the warzone for a while: Brain does not call it home yet. */
    public boolean away(Bot b) {
        Long t = away.get(b.uuid());
        return t != null && System.currentTimeMillis() < t;
    }

    /** Building the wall or claiming: Brain leaves it be. */
    public boolean working(Bot b) {
        Long t = pending.get(b.uuid());
        return t != null && System.currentTimeMillis() < t;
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
