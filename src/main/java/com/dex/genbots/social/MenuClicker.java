package com.dex.genbots.social;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/**
 * Clicks the "confirm" button of a menu a bot has open (GenClans create / leave / disband ask first), like a player
 * would: the slot whose item name says confirm (xác nhận, đồng ý, confirm, yes) or a lime / green pane, as a normal
 * left click event the menu plugin handles.
 */
public final class MenuClicker {

    private static final List<String> WORDS = List.of("xác nhận", "xac nhan", "đồng ý", "dong y", "confirm", "yes", "chắc chắn");

    private MenuClicker() {
    }

    /** {@code delay} ticks later: clicks confirm on what the bot has open; closes it when nothing matches. */
    public static void confirmLater(Plugin plugin, Player p, long delay) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) confirm(p);
        }, delay);
    }

    public static boolean confirm(Player p) {
        InventoryView view = p.getOpenInventory();
        Inventory top = view.getTopInventory();
        if (top.getType() == InventoryType.CRAFTING) return false;
        int slot = -1;
        for (int i = 0; i < top.getSize(); i++) {
            ItemStack it = top.getItem(i);
            if (it == null || it.getType().isAir()) continue;
            String name = name(it);
            for (String w : WORDS) {
                if (name.contains(w)) {
                    slot = i;
                    break;
                }
            }
            if (slot >= 0) break;
        }
        if (slot < 0) {
            for (int i = 0; i < top.getSize(); i++) {
                ItemStack it = top.getItem(i);
                if (it != null && (it.getType().name().startsWith("LIME_") || it.getType().name().startsWith("GREEN_"))) {
                    slot = i;
                    break;
                }
            }
        }
        if (slot < 0) {
            p.closeInventory();
            return false;
        }
        InventoryClickEvent e = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT,
                InventoryAction.PICKUP_ALL);
        Bukkit.getPluginManager().callEvent(e);
        if (p.getOpenInventory().getTopInventory() == top) p.closeInventory();
        return true;
    }

    private static String name(ItemStack it) {
        ItemMeta m = it.getItemMeta();
        if (m == null) return "";
        Component c = m.hasDisplayName() ? m.displayName() : null;
        String s = c == null ? "" : PlainTextComponentSerializer.plainText().serialize(c);
        return s.toLowerCase(Locale.ROOT);
    }
}
