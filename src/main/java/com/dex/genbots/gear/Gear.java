package com.dex.genbots.gear;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.config.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * What a bot carries (owner 08/12):
 * <ul>
 * <li>on join the same kit a player gets on respawn (leather + stone sword + food; GenKits gives it on each respawn);
 * now and then an iron or diamond set or piece instead (rare);</li>
 * <li>a random bag: a few Generators (Flint up to Jungle), sometimes a cube core, protection blocks, arrows,
 * food;</li>
 * <li>{@link #equipBest}: wears the best armour it has and holds the best weapon (after picking loot up);</li>
 * <li>{@link #needsRepair} / {@link #repair}: gear at or below 70% durability is repaired in code, out of combat;
 * no repair item exists anywhere, so killing bots never gives repair kits.</li>
 * </ul>
 */
public final class Gear {

    private static final Material[][] SETS = {
            {Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS, Material.IRON_SWORD},
            {Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE, Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS, Material.DIAMOND_SWORD},
    };
    /** Foods the server has (kit porkchop, shop steak): gear.bag.foods. */
    private List<Material> foods = List.of(Material.COOKED_BEEF, Material.COOKED_PORKCHOP);

    private double ironSet = 0.12;
    private double diamondSet = 0.04;
    private double piece = 0.2;
    private double generatorsChance = 0.6;
    private String maxGenerator = "jungle";
    private double coreChance = 0.3;
    private double protectionChance = 0.5;
    private double arrowsChance = 0.5;
    private double laddersChance = 0.6;
    private double scaffoldChance = 0.5;
    private double repairAt = 0.7;

    public void load(Cfg c) {
        ironSet = c.num("gear.iron-set-chance", 0.12);
        diamondSet = c.num("gear.diamond-set-chance", 0.04);
        piece = c.num("gear.upgrade-piece-chance", 0.2);
        generatorsChance = c.num("gear.bag.generators-chance", 0.6);
        maxGenerator = c.str("gear.bag.max-generator", "jungle").trim().toLowerCase(java.util.Locale.ROOT);
        coreChance = c.num("gear.bag.core-chance", 0.3);
        protectionChance = c.num("gear.bag.protection-chance", 0.5);
        arrowsChance = c.num("gear.bag.arrows-chance", 0.5);
        laddersChance = c.num("gear.bag.ladders-chance", 0.6);
        scaffoldChance = c.num("gear.bag.scaffolding-chance", 0.5);
        repairAt = c.num("gear.repair-at", 0.7);
        List<Material> fl = new ArrayList<>();
        for (String n : c.list("gear.bag.foods")) {
            Material m = Material.matchMaterial(n.trim());
            if (m != null && m.isEdible()) fl.add(m);
        }
        foods = fl.isEmpty() ? List.of(Material.COOKED_BEEF, Material.COOKED_PORKCHOP) : List.copyOf(fl);
    }

    /** First join: the respawn kit (GenKits gives it only on respawn), the look of the role, then the rolls. */
    public void onJoin(Player p, Random r, com.dex.genbots.bot.Role role) {
        PlayerInventory inv = p.getInventory();
        inv.clear();
        put(p, Material.LEATHER_HELMET);
        put(p, Material.LEATHER_CHESTPLATE);
        put(p, Material.LEATHER_LEGGINGS);
        put(p, Material.LEATHER_BOOTS);
        inv.addItem(gear(p, new ItemStack(Material.STONE_SWORD)));
        inv.addItem(new ItemStack(Material.COOKED_PORKCHOP, 6));
        dress(p, r, role);
        extras(p, r, role);
    }

    /** After a respawn (GenKits already gave its respawn kit): the look of the role, the rolls. */
    public void onRespawn(Player p, Random r, com.dex.genbots.bot.Role role) {
        dress(p, r, role);
        extras(p, r, role);
    }

    private static final Material[] DIAMOND = {Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE,
            Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS};
    private static final Material[] NETHERITE = {Material.NETHERITE_HELMET, Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS, Material.NETHERITE_BOOTS};
    private static final Material[] IRON = {Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS,
            Material.IRON_BOOTS};
    private static final Material[] CHAIN = {Material.CHAINMAIL_HELMET, Material.CHAINMAIL_CHESTPLATE,
            Material.CHAINMAIL_LEGGINGS, Material.CHAINMAIL_BOOTS};

    /**
     * The look of the role (owner 08/12): spawn bots in VIP gear (diamond, a netherite piece or two), roaming
     * fighters in iron / chainmail / leather, clan bots in the kit with now and then a better set or piece.
     */
    private void dress(Player p, Random r, com.dex.genbots.bot.Role role) {
        switch (role) {
            case SPAWN_AFK -> {
                int nether = 1 + r.nextInt(2);
                List<Integer> order = new ArrayList<>(List.of(0, 1, 2, 3));
                java.util.Collections.shuffle(order, r);
                for (int i = 0; i < 4; i++) {
                    Material m = order.indexOf(i) < nether ? NETHERITE[i] : DIAMOND[i];
                    p.getInventory().setItem(m.getEquipmentSlot(), gear(p, new ItemStack(m)));
                }
                swapSword(p, r.nextDouble() < 0.35 ? Material.NETHERITE_SWORD : Material.DIAMOND_SWORD);
            }
            case ROAM -> {
                for (int i = 0; i < 4; i++) {
                    double roll = r.nextDouble();
                    Material m = roll < diamondSet ? DIAMOND[i] : roll < 0.4 ? IRON[i] : roll < 0.75 ? CHAIN[i] : null;
                    if (m != null) p.getInventory().setItem(m.getEquipmentSlot(), gear(p, new ItemStack(m)));
                }
                if (r.nextDouble() < 0.5) swapSword(p, Material.IRON_SWORD);
            }
            default -> {
                double roll = r.nextDouble();
                Material[] set = roll < diamondSet ? SETS[1] : roll < diamondSet + ironSet ? SETS[0] : null;
                if (set != null) {
                    for (Material m : set) give(p, m);
                } else if (r.nextDouble() < piece) {
                    Material[] s = SETS[r.nextDouble() < 0.25 ? 1 : 0];
                    give(p, s[r.nextInt(s.length)]);
                }
            }
        }
    }

    /** The kit's sword out, a better one in its place. */
    private void swapSword(Player p, Material m) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (it != null && it.getType().name().endsWith("_SWORD")) {
                inv.setItem(i, gear(p, new ItemStack(m)));
                return;
            }
        }
        inv.addItem(gear(p, new ItemStack(m)));
    }

    private void extras(Player p, Random r, com.dex.genbots.bot.Role role) {
        if (role == com.dex.genbots.bot.Role.SPAWN_AFK) {
            // standing about the spawn: food only
            p.getInventory().addItem(new ItemStack(foods.get(r.nextInt(foods.size())), 2 + r.nextInt(7)));
            equipBest(p);
            return;
        }
        boolean clan = role == com.dex.genbots.bot.Role.CLAN;
        double gensChance = clan ? Math.max(generatorsChance, 0.9) : generatorsChance * 0.4;
        double protChance = clan ? Math.max(protectionChance, 0.9) : protectionChance * 0.4;
        double coreRoll = clan ? coreChance : 0;
        PlayerInventory inv = p.getInventory();
        GenCorePlugin core = core();
        if (core != null) {
            try {
                if (r.nextDouble() < gensChance) {
                    List<Types.Generator> gens = lowGenerators(core);
                    int kinds = clan ? 2 + r.nextInt(2) : 1 + r.nextInt(2);
                    for (int i = 0; i < kinds && !gens.isEmpty(); i++) {
                        Types.Generator g = gens.get(r.nextInt(gens.size()));
                        ItemStack it = core.items().generator(g, g.durability());
                        it.setAmount(1 + r.nextInt(3));
                        inv.addItem(it);
                    }
                }
                if (r.nextDouble() < coreRoll) inv.addItem(core.items().core());
                if (r.nextDouble() < protChance) {
                    List<Types.Protection> ps = new ArrayList<>(core.types().protections());
                    ps.removeIf(x -> x.tier() > 3);
                    if (!ps.isEmpty()) {
                        Types.Protection pr = ps.get(r.nextInt(ps.size()));
                        inv.addItem(core.items().protection(pr, clan ? 16 + r.nextInt(33) : 4 + r.nextInt(13)));
                    }
                }
            } catch (Throwable ignored) {
                // GenCore changed its item API: the bag just has no GenPvP items
            }
        }
        // utility items (placeable in any cube) to climb when stuck: ladders on walls, scaffolding columns
        if (r.nextDouble() < laddersChance) inv.addItem(new ItemStack(Material.LADDER, 8 + r.nextInt(17)));
        if (r.nextDouble() < scaffoldChance) inv.addItem(new ItemStack(Material.SCAFFOLDING, 8 + r.nextInt(17)));
        if (r.nextDouble() < arrowsChance) inv.addItem(new ItemStack(Material.ARROW, 8 + r.nextInt(17)));
        inv.addItem(new ItemStack(foods.get(r.nextInt(foods.size())), 2 + r.nextInt(7)));
        equipBest(p);
    }

    private List<Types.Generator> lowGenerators(GenCorePlugin core) {
        List<Types.Generator> out = new ArrayList<>();
        for (Types.Generator g : core.types().generators()) {
            out.add(g);
            String n = g.id().toLowerCase(java.util.Locale.ROOT) + " " + net.kyori.adventure.text.serializer.plain
                    .PlainTextComponentSerializer.plainText().serialize(com.dex.gencore.util.Text.color(g.name()))
                    .toLowerCase(java.util.Locale.ROOT);
            if (n.contains(maxGenerator)) break;
        }
        return out;
    }

    private static GenCorePlugin core() {
        try {
            return GenCorePlugin.instance();
        } catch (Throwable t) {
            return null;
        }
    }

    private void put(Player p, Material m) {
        EquipmentSlot slot = m.getEquipmentSlot();
        p.getInventory().setItem(slot, gear(p, new ItemStack(m)));
    }

    /** Armour goes on when better than what is worn, the rest into the bag. */
    private void give(Player p, Material m) {
        p.getInventory().addItem(gear(p, new ItemStack(m)));
    }

    private static ItemStack gear(Player p, ItemStack it) {
        try {
            return GenMenuApi.gear(it, "bot", p.getUniqueId());
        } catch (Throwable t) {
            return it;
        }
    }

    // ---- wearing the best -----------------------------------------------------------------------------------------

    /** Wears the best armour of each slot and keeps the best weapon in the first hotbar slot, held. */
    public void equipBest(Player p) {
        PlayerInventory inv = p.getInventory();
        for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack worn = inv.getItem(slot);
            double best = armorScore(worn);
            int bestIdx = -1;
            for (int i = 0; i < 36; i++) {
                ItemStack it = inv.getItem(i);
                if (it == null || it.getType().getEquipmentSlot() != slot || !isArmor(it.getType())) continue;
                double s = armorScore(it);
                if (s > best + 0.01) {
                    best = s;
                    bestIdx = i;
                }
            }
            if (bestIdx >= 0) {
                ItemStack better = inv.getItem(bestIdx);
                inv.setItem(bestIdx, worn == null || worn.getType().isAir() ? null : worn);
                inv.setItem(slot, better);
            }
        }
        int weapon = -1;
        double bestW = 0;
        for (int i = 0; i < 36; i++) {
            double s = weaponScore(inv.getItem(i));
            if (s > bestW) {
                bestW = s;
                weapon = i;
            }
        }
        if (weapon > 0) {
            ItemStack w = inv.getItem(weapon);
            inv.setItem(weapon, inv.getItem(0));
            inv.setItem(0, w);
        }
        if (weapon >= 0) inv.setHeldItemSlot(0);
    }

    private static boolean isArmor(Material m) {
        String n = m.name();
        return n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS");
    }

    private static double armorScore(ItemStack it) {
        if (it == null || it.getType().isAir()) return 0;
        double s = attribute(it, Attribute.ARMOR, armorBase(it.getType())) + attribute(it, Attribute.ARMOR_TOUGHNESS, toughBase(it.getType())) * 0.5;
        s += it.getEnchantmentLevel(Enchantment.PROTECTION) * 0.8;
        return s * (0.5 + 0.5 * durabilityLeft(it));
    }

    private static double weaponScore(ItemStack it) {
        if (it == null || it.getType().isAir()) return 0;
        String n = it.getType().name();
        double base;
        if (n.endsWith("_SWORD")) base = swordBase(it.getType());
        else if (n.endsWith("_AXE")) base = swordBase(it.getType()) - 0.5;
        else return 0;
        base += it.getEnchantmentLevel(Enchantment.SHARPNESS) * 0.6;
        return base * (0.6 + 0.4 * durabilityLeft(it));
    }

    /** Item attribute total when the item sets one, else the vanilla value. */
    private static double attribute(ItemStack it, Attribute a, double vanilla) {
        ItemMeta m = it.getItemMeta();
        if (m == null || !m.hasAttributeModifiers()) return vanilla;
        var mods = m.getAttributeModifiers(a);
        if (mods == null || mods.isEmpty()) return vanilla;
        double v = 0;
        for (AttributeModifier mod : mods) if (mod.getOperation() == AttributeModifier.Operation.ADD_NUMBER) v += mod.getAmount();
        return v;
    }

    private static double armorBase(Material m) {
        String n = m.name();
        int part = n.endsWith("_CHESTPLATE") ? 2 : n.endsWith("_LEGGINGS") ? 1 : 0;
        boolean feetOrHead = part == 0;
        if (n.startsWith("NETHERITE") || n.startsWith("DIAMOND")) return part == 2 ? 8 : part == 1 ? 6 : 3;
        if (n.startsWith("IRON")) return part == 2 ? 6 : part == 1 ? 5 : 2;
        if (n.startsWith("CHAINMAIL")) return part == 2 ? 5 : part == 1 ? 4 : (n.endsWith("_HELMET") ? 2 : 1);
        if (n.startsWith("GOLDEN")) return part == 2 ? 5 : part == 1 ? 3 : (n.endsWith("_HELMET") ? 2 : 1);
        if (n.startsWith("LEATHER")) return part == 2 ? 3 : part == 1 ? 2 : (feetOrHead ? 1 : 1);
        if (n.startsWith("TURTLE")) return 2;
        return 0;
    }

    private static double toughBase(Material m) {
        String n = m.name();
        if (n.startsWith("NETHERITE")) return 3;
        if (n.startsWith("DIAMOND")) return 2;
        return 0;
    }

    private static double swordBase(Material m) {
        String n = m.name();
        if (n.startsWith("NETHERITE")) return 8;
        if (n.startsWith("DIAMOND")) return 7;
        if (n.startsWith("IRON")) return 6;
        if (n.startsWith("STONE")) return 5;
        if (n.startsWith("GOLDEN") || n.startsWith("WOODEN")) return 4;
        return 3;
    }

    private static double durabilityLeft(ItemStack it) {
        int max = it.getType().getMaxDurability();
        if (max <= 0 || !(it.getItemMeta() instanceof Damageable d)) return 1;
        return 1.0 - (double) d.getDamage() / max;
    }

    /** Some worn or held gear at or below repair-at of its durability. */
    public boolean needsRepair(Player p) {
        for (ItemStack it : worn(p)) {
            if (it != null && it.getType().getMaxDurability() > 0 && durabilityLeft(it) <= repairAt) return true;
        }
        return false;
    }

    /** Worn and held gear back to full (no item used). */
    public void repair(Player p) {
        for (ItemStack it : worn(p)) {
            if (it == null || it.getType().getMaxDurability() <= 0) continue;
            ItemMeta m = it.getItemMeta();
            if (m instanceof Damageable d && d.getDamage() > 0) {
                d.setDamage(0);
                it.setItemMeta(m);
            }
        }
    }

    private static List<ItemStack> worn(Player p) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack it : inv.getArmorContents()) out.add(it);
        out.add(inv.getItemInMainHand());
        out.add(inv.getItemInOffHand());
        return out;
    }

    /** Worth walking to: gear better than worn, golden apples, food, arrows, GenPvP items. */
    public static boolean wanted(Player p, ItemStack it) {
        Material m = it.getType();
        String n = m.name();
        if (isArmor(m)) return armorScore(it) > armorScore(p.getInventory().getItem(m.getEquipmentSlot())) + 0.01;
        if (n.endsWith("_SWORD") || n.endsWith("_AXE")) return weaponScore(it) > weaponScore(p.getInventory().getItem(0));
        return m.isEdible() || m == Material.ARROW || m == Material.GOLDEN_APPLE || m == Material.ENCHANTED_GOLDEN_APPLE
                || m == Material.ENDER_PEARL || m == Material.LADDER || m == Material.SCAFFOLDING || m == Material.TOTEM_OF_UNDYING || (it.hasItemMeta() && it.getItemMeta().hasDisplayName());
    }
}
