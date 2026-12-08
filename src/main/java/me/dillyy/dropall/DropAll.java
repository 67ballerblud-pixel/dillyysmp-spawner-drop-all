package me.dillyy.dropall;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.text.NumberFormat;
import java.util.*;

/**
 * Adds a "DROP ALL" button to UltimateDonutSmp's spawner storage menu, with
 * configurable confirmation screens. Talks to UltimateDonutSmp through reflection
 * so it does not need the plugin jar to compile.
 */
public final class DropAll extends JavaPlugin implements Listener {
    private static final String STORAGE_MENU = "com.bx.ultimateDonutSmp.menus.SpawnerStorageMenu";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final NumberFormat NF = NumberFormat.getInstance(Locale.US);

    private Plugin uds;
    private Object manager;

    /** Holder for our confirmation inventories. */
    private static final class Confirm implements InventoryHolder {
        final long spawnerId;
        final int page;
        final int level;
        final long openedAt = System.currentTimeMillis();
        Inventory inv;
        Confirm(long spawnerId, int page, int level) { this.spawnerId = spawnerId; this.page = page; this.level = level; }
        @Override public Inventory getInventory() { return inv; }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        uds = Bukkit.getPluginManager().getPlugin("UltimateDonutSmp");
        if (uds == null) {
            getLogger().severe("UltimateDonutSmp not found - disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            manager = uds.getClass().getMethod("getSpawnerManager").invoke(uds);
        } catch (Exception e) {
            getLogger().severe("Could not reach UltimateDonutSmp's spawner manager: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        // keep the button present on any open storage menu (cheap safety net)
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                Inventory top = p.getOpenInventory().getTopInventory();
                if (isStorage(top.getHolder())) ensureButton(top);
            }
        }, 40L, 20L);
    }

    // ------------------------------------------------------------ helpers

    private static boolean isStorage(InventoryHolder h) {
        return h != null && h.getClass().getName().equals(STORAGE_MENU);
    }

    private int buttonSlot() { return getConfig().getInt("button.slot", 50); }

    private static Component comp(String s) {
        return LEGACY.deserialize(s).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack item(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(comp(name));
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(comp(s));
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    private void ensureButton(Inventory inv) {
        int slot = buttonSlot();
        if (slot < 0 || slot >= inv.getSize()) return;
        ItemStack cur = inv.getItem(slot);
        if (cur != null && !cur.getType().isAir() && !cur.getType().name().endsWith("GLASS_PANE")) return;
        Material m;
        try { m = Material.valueOf(getConfig().getString("button.material", "TNT")); } catch (Exception e) { m = Material.TNT; }
        inv.setItem(slot, item(m, getConfig().getString("button.title", "&c&lDROP ALL"),
                getConfig().getStringList("button.lore")));
    }

    private Object call(Object target, String name, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] pt = m.getParameterTypes();
            boolean ok = true;
            for (int i = 0; i < pt.length; i++) {
                Object a = args[i];
                if (a == null) continue;
                Class<?> t = pt[i];
                if (t.isPrimitive()) {
                    if (t == int.class && a instanceof Integer) continue;
                    if (t == long.class && (a instanceof Long || a instanceof Integer)) continue;
                    if (t == boolean.class && a instanceof Boolean) continue;
                    ok = false; break;
                } else if (!t.isInstance(a)) { ok = false; break; }
            }
            if (ok) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(name);
    }

    private Object spawner(long id) {
        try { return call(manager, "getSpawner", id); } catch (Exception e) { return null; }
    }

    private boolean canOpen(Player p, Object sp) {
        try { return (boolean) call(manager, "canOpen", p, sp); } catch (Exception e) { return false; }
    }

    /** material -> amount for everything stored. */
    private Map<Material, Long> stored(Object sp) {
        Map<Material, Long> out = new LinkedHashMap<>();
        try {
            for (Object e : (List<?>) call(sp, "getStoredLootEntries")) {
                Material m = (Material) call(e, "getMaterial");
                long a = (long) call(e, "getAmount");
                if (a > 0) out.merge(m, a, Long::sum);
            }
        } catch (Exception ex) {
            getLogger().warning("Could not read storage: " + ex);
        }
        return out;
    }

    private static String pretty(Material m) {
        StringBuilder sb = new StringBuilder();
        for (String w : m.name().toLowerCase(Locale.ROOT).split("_"))
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
        return sb.toString().trim();
    }

    private void msg(Player p, String s) { p.sendMessage(comp(getConfig().getString("prefix", "&c[DropAll] ") + s)); }

    // ------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR)
    public void onOpen(InventoryOpenEvent e) {
        if (!isStorage(e.getInventory().getHolder())) return;
        Inventory inv = e.getInventory();
        ensureButton(inv);
        Bukkit.getScheduler().runTask(this, () -> ensureButton(inv));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        InventoryHolder h = top.getHolder();

        if (h instanceof Confirm c) {
            e.setCancelled(true);
            if (e.getClickedInventory() != top) return;
            if (System.currentTimeMillis() - c.openedAt < getConfig().getLong("click-delay-ms", 500)) return;
            int slot = e.getRawSlot();
            boolean swap = c.level % 2 == 0; // every other screen swaps the buttons so spam-clicking can't confirm
            int confirmSlot = swap ? 15 : 11, cancelSlot = swap ? 11 : 15;
            if (slot == cancelSlot) {
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.8f);
                Bukkit.getScheduler().runTask(this, () -> reopenStorage(p, c));
            } else if (slot == confirmSlot) {
                Bukkit.getScheduler().runTask(this, () -> advance(p, c));
            }
            return;
        }

        if (!isStorage(h)) return;
        if (e.getClickedInventory() != top || e.getRawSlot() != buttonSlot()) return;
        e.setCancelled(true); // our button, never let the base plugin treat it as loot
        if (!p.hasPermission("dillyydropall.use")) { msg(p, "&cYou don't have permission."); return; }
        try {
            long id = (long) call(h, "getSpawnerId");
            int page = (int) call(h, "getPage");
            Bukkit.getScheduler().runTask(this, () -> openConfirm(p, id, page, 1));
        } catch (Exception ex) {
            getLogger().warning("Drop-all click failed: " + ex);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Confirm) e.setCancelled(true);
    }

    // ------------------------------------------------------------ flow

    private int levels() { return Math.max(1, getConfig().getInt("confirmations", 2)); }

    private void openConfirm(Player p, long id, int page, int level) {
        Object sp = spawner(id);
        if (sp == null || !canOpen(p, sp)) { p.closeInventory(); msg(p, "&cThat spawner is no longer available."); return; }
        Map<Material, Long> items = stored(sp);
        long total = items.values().stream().mapToLong(Long::longValue).sum();
        if (total <= 0) { msg(p, "&cThere is nothing stored to drop."); reopenStorageRaw(p, sp, page); return; }

        Confirm c = new Confirm(id, page, level);
        String title = getConfig().getString("confirm-title", "&8Drop All - Confirm {level}/{max}")
                .replace("{level}", String.valueOf(level)).replace("{max}", String.valueOf(levels()));
        c.inv = Bukkit.createInventory(c, 27, comp(title));
        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < 27; i++) c.inv.setItem(i, filler);

        String what = items.size() == 1
                ? NF.format(total) + " " + pretty(items.keySet().iterator().next())
                : NF.format(total) + " items";
        String really = "really ".repeat(level);
        List<String> lore = new ArrayList<>();
        lore.add("&7This drops &feverything &7stored in this spawner");
        lore.add("&7on the ground, on every page.");
        lore.add("");
        items.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(8)
                .forEach(en -> lore.add("&8- &f" + NF.format(en.getValue()) + " &7" + pretty(en.getKey())));
        if (items.size() > 8) lore.add("&8+ " + (items.size() - 8) + " more item types...");
        lore.add("");
        lore.add("&cThis cannot be undone.");

        boolean swap = level % 2 == 0;
        c.inv.setItem(13, item(Material.PAPER, "&eAre you " + really + "sure you want to drop &f" + what + "&e?", lore));
        c.inv.setItem(swap ? 15 : 11, item(Material.LIME_STAINED_GLASS_PANE, "&a&lCONFIRM",
                List.of(level < levels() ? "&7Click to continue (&f" + level + "&7/&f" + levels() + "&7)" : "&7Click to drop everything!")));
        c.inv.setItem(swap ? 11 : 15, item(Material.RED_STAINED_GLASS_PANE, "&c&lCANCEL",
                List.of("&7Go back to the spawner storage.")));
        p.openInventory(c.inv);
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 0.6f + 0.2f * level);
    }

    private void advance(Player p, Confirm c) {
        if (c.level < levels()) { openConfirm(p, c.spawnerId, c.page, c.level + 1); return; }
        execute(p, c);
    }

    private void execute(Player p, Confirm c) {
        Object sp = spawner(c.spawnerId);
        if (sp == null || !canOpen(p, sp)) { p.closeInventory(); msg(p, "&cThat spawner is no longer available."); return; }
        try {
            int perPage = (int) call(manager, "getStorageItemsPerPage");
            long before = (long) call(sp, "getTotalStoredItems");
            if (before <= 0) { msg(p, "&cThere is nothing stored to drop."); reopenStorageRaw(p, sp, c.page); return; }
            long stackCap = getConfig().getLong("max-item-stacks", 3000);
            long stacks = 0;
            boolean capped = false;
            for (int page = 1; page <= 500; page++) {
                if ((long) call(sp, "getTotalStoredItems") <= 0) break;
                long pageStacks = 0;
                for (Object en : (List<?>) call(sp, "getPageLootEntries", page, perPage)) {
                    Material m = (Material) call(en, "getMaterial");
                    long amt = (long) call(en, "getAmount");
                    pageStacks += (amt + m.getMaxStackSize() - 1) / m.getMaxStackSize();
                }
                if (pageStacks == 0) continue;
                if (stacks > 0 && stacks + pageStacks > stackCap) { capped = true; break; }
                call(manager, "dropPageLoot", p, sp, page);
                stacks += pageStacks;
            }
            long after = (long) call(sp, "getTotalStoredItems");
            long dropped = before - after;
            p.closeInventory();
            msg(p, "&aDropped &f" + NF.format(dropped) + "&a items on the ground.");
            if (capped || after > 0) {
                msg(p, "&e" + NF.format(after) + " items are still stored (limit of " + NF.format(stackCap)
                        + " item stacks per drop to protect the server). Use Drop All again for the rest.");
            }
            getLogger().info(p.getName() + " dropped " + dropped + " items from spawner #" + c.spawnerId);
        } catch (Exception ex) {
            getLogger().warning("Drop-all failed: " + ex);
            p.closeInventory();
            msg(p, "&cSomething went wrong. Nothing else was dropped.");
        }
    }

    private void reopenStorage(Player p, Confirm c) {
        Object sp = spawner(c.spawnerId);
        if (sp == null) { p.closeInventory(); return; }
        reopenStorageRaw(p, sp, c.page);
    }

    private void reopenStorageRaw(Player p, Object sp, int page) {
        try { call(manager, "openStorage", p, sp, page); } catch (Exception ex) { p.closeInventory(); }
    }
}
