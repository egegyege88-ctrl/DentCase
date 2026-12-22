package me.cases;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class Main extends JavaPlugin implements Listener {
    private YamlConfiguration cases, data;
    private final Random random = new Random();
    private final Map<UUID, Opening> openings = new HashMap<>();

    static class Menu implements InventoryHolder {
        final String id; final boolean editor; Inventory inv;
        Menu(String id, boolean editor) { this.id = id; this.editor = editor; }
        public Inventory getInventory() { return inv; }
    }

    static class Reward {
        ItemStack icon; String command; int chance; boolean item;
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        cases = load("cases.yml");
        data = load("data.yml");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        for (Opening o : new ArrayList<>(openings.values())) o.finish();
        for (Player p : Bukkit.getOnlinePlayers()) {
            // InventoryView не трогаем: он изменился в 1.21
            p.closeInventory();
        }
    }

    private YamlConfiguration load(String name) {
        return YamlConfiguration.loadConfiguration(new File(getDataFolder(), name));
    }

    private void save(YamlConfiguration y, String name) {
        try { y.save(new File(getDataFolder(), name)); }
        catch (IOException e) { getLogger().severe("Не сохранить " + name + ": " + e.getMessage()); }
    }

    private static String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }

    private static ItemStack named(Material m, String name) {
        ItemStack i = new ItemStack(m);
        ItemMeta meta = i.getItemMeta();
        meta.setDisplayName(color(name));
        i.setItemMeta(meta);
        return i;
    }

    private List<Reward> rewards(String id) {
        List<Reward> list = new ArrayList<>();
        for (Map<?, ?> m : cases.getMapList(id + ".rewards")) {
            Reward r = new Reward();
            r.icon = (ItemStack) m.get("icon");
            r.command = (String) m.get("command");
            r.chance = ((Number) m.get("chance")).intValue();
            r.item = r.command == null;
            if (r.icon != null) list.add(r);
        }
        return list;
    }

    private void store(String id, List<Reward> list) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Reward r : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("icon", r.icon);
            m.put("chance", r.chance);
            if (r.command != null) m.put("command", r.command);
            out.add(m);
        }
        cases.set(id + ".rewards", out);
        save(cases, "cases.yml");
    }

    private void add(String id, ItemStack icon, String command, int chance) {
        List<Reward> list = rewards(id);
        if (list.size() >= 54) return;
        Reward r = new Reward();
        r.icon = icon; r.command = command; r.chance = chance;
        list.add(r);
        store(id, list);
    }

    private Reward roll(List<Reward> list) {
        int total = 0;
        for (Reward r : list) total += r.chance;
        int n = random.nextInt(total);
        for (Reward r : list) if ((n -= r.chance) < 0) return r;
        return list.get(0);
    }

    private String keyPath(UUID u, String id) { return u + "." + id; }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0) { help(s); return true; }
        String sub = a[0].toLowerCase();
        if (sub.equals("keys") && s instanceof Player) {
            for (String id : cases.getKeys(false))
                s.sendMessage(id + ": " + data.getInt(keyPath(((Player) s).getUniqueId(), id)));
            return true;
        }
        if (!s.hasPermission("cases.admin") || a.length < 2) { help(s); return true; }
        if (sub.equals("givekey")) {
            if (a.length < 4 || !cases.contains(a[2])) { help(s); return true; }
            int n;
            try { n = Integer.parseInt(a[3]); } catch (NumberFormatException e) { help(s); return true; }
            String path = keyPath(Bukkit.getOfflinePlayer(a[1]).getUniqueId(), a[2]);
            data.set(path, Math.max(0, data.getInt(path) + n));
            save(data, "data.yml");
            s.sendMessage("Ключей у " + a[1] + ": " + data.getInt(path));
            return true;
        }
        String id = a[1].toLowerCase();
        if (sub.equals("create")) {
            if (!id.matches("[a-z0-9_]+") || cases.contains(id)) { s.sendMessage("Плохое или занятое имя"); return true; }
            cases.set(id + ".animation", "roulette");
            save(cases, "cases.yml");
            s.sendMessage("Кейс создан: " + id);
            return true;
        }
        if (!cases.contains(id)) { s.sendMessage("Нет такого кейса"); return true; }
        if (sub.equals("delete")) {
            cases.set(id, null);
            save(cases, "cases.yml");
        } else if (sub.equals("anim") && a.length > 2 && a[2].matches("roulette|blink|instant")) {
            cases.set(id + ".animation", a[2]);
            save(cases, "cases.yml");
        } else if (sub.equals("set") && s instanceof Player) {
            Block b = ((Player) s).getTargetBlockExact(5);
            if (b == null) { s.sendMessage("Смотри на блок"); return true; }
            cases.set(id + ".block", key(b));
            save(cases, "cases.yml");
        } else if (sub.equals("edit") && s instanceof Player) {
            edit((Player) s, id);
            return true;
        } else if (sub.equals("addgroup") || sub.equals("addcmd")) {
            try {
                if (sub.equals("addgroup")) {
                    // /case addgroup <кейс> <группа> <30d|forever> <шанс>
                    int chance = Math.max(1, Integer.parseInt(a[4]));
                    String t = a[3].equalsIgnoreCase("forever") ? "forever" : "temporary";
                    String cmd = getConfig().getString("luckperms." + t)
                            .replace("%group%", a[2]).replace("%time%", a[3]);
                    add(id, named(Material.NAME_TAG, "&6" + a[2] + " &7(" + a[3] + ")"), cmd, chance);
                } else {
                    // /case addcmd <кейс> <шанс> <команда...>
                    int chance = Math.max(1, Integer.parseInt(a[2]));
                    String cmd = String.join(" ", Arrays.copyOfRange(a, 3, a.length));
                    if (cmd.isEmpty()) { help(s); return true; }
                    add(id, named(Material.PAPER, "&e" + cmd), cmd, chance);
                }
            } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) { help(s); return true; }
        } else { help(s); return true; }
        s.sendMessage("Готово");
        return true;
    }

    private void help(CommandSender s) {
        s.sendMessage("/case keys");
        if (!s.hasPermission("cases.admin")) return;
        for (String l : new String[]{"create|delete|set|edit <кейс>", "anim <кейс> roulette|blink|instant",
                "addgroup <кейс> <группа> <30d|forever> <шанс>", "addcmd <кейс> <шанс> <команда с %player%>",
                "givekey <игрок> <кейс> <кол-во>"})
            s.sendMessage("/case " + l);
    }

    private void edit(Player p, String id) {
        Menu menu = new Menu(id, true);
        menu.inv = Bukkit.createInventory(menu, 54, "Редактор: " + id);
        fill(menu);
        p.openInventory(menu.inv);
    }

    private void fill(Menu menu) {
        menu.inv.clear();
        int slot = 0;
        for (Reward r : rewards(menu.id)) {
            ItemStack i = r.icon.clone();
            ItemMeta m = i.getItemMeta();
            m.setLore(Arrays.asList(color("&eШанс (вес): " + r.chance), color("&7ЛКМ +1, ПКМ -1"),
                    color("&7С Shift по 10, Q - удалить")));
            i.setItemMeta(m);
            menu.inv.setItem(slot++, i);
        }
    }

    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu)) return;
        e.setCancelled(true);
        Menu menu = (Menu) e.getInventory().getHolder();
        if (!menu.editor || !e.getWhoClicked().hasPermission("cases.admin") || !cases.contains(menu.id)) return;
        int slot = e.getRawSlot();
        if (slot >= 54) { // клик по своему инвентарю = добавить предмет
            ItemStack i = e.getCurrentItem();
            if (i != null && i.getType() != Material.AIR) add(menu.id, i.clone(), null, 10);
        } else {
            List<Reward> list = rewards(menu.id);
            if (slot < 0 || slot >= list.size()) return;
            if (e.getClick() == ClickType.DROP) list.remove(slot);
            else {
                int step = e.isShiftClick() ? 10 : 1;
                Reward r = list.get(slot);
                if (e.isLeftClick()) r.chance += step;
                else if (e.isRightClick()) r.chance = Math.max(1, r.chance - step);
            }
            store(menu.id, list);
        }
        fill(menu);
    }

    @EventHandler public void drag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    private static String key(Block b) {
        return b.getWorld().getName() + "," + b.getX() + "," + b.getY() + "," + b.getZ();
    }

    private String caseAt(Block b) {
        for (String id : cases.getKeys(false))
            if (key(b).equals(cases.getString(id + ".block"))) return id;
        return null;
    }

    @EventHandler public void use(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String id = caseAt(e.getClickedBlock());
        if (id == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        List<Reward> list = rewards(id);
        String path = keyPath(p.getUniqueId(), id);
        if (openings.containsKey(p.getUniqueId())) return;
        if (list.isEmpty()) { p.sendMessage("Кейс пуст"); return; }
        if (data.getInt(path) < 1) { p.sendMessage(color("&cНет ключа")); return; }
        data.set(path, data.getInt(path) - 1);
        save(data, "data.yml");
        Opening o = new Opening(p, id, list, e.getClickedBlock().getLocation().add(0.5, 1.2, 0.5));
        openings.put(p.getUniqueId(), o);
        o.start();
    }

    @EventHandler(ignoreCancelled = true) public void breakBlock(BlockBreakEvent e) {
        if (caseAt(e.getBlock()) != null) e.setCancelled(true);
    }

    @EventHandler public void quit(PlayerQuitEvent e) {
        Opening o = openings.get(e.getPlayer().getUniqueId());
        if (o != null) o.finish();
    }

    class Opening extends BukkitRunnable {
        final Player p; final String id, type; final List<Reward> list; final Reward win;
        final Location loc; final Menu menu; final LinkedList<ItemStack> reel = new LinkedList<>();
        final int steps = Math.max(10, getConfig().getInt("animation.steps"));
        int step, wait;

        Opening(Player p, String id, List<Reward> list, Location loc) {
            this.p = p; this.id = id; this.list = list; this.loc = loc;
            win = roll(list); // приз решается сразу, анимация только показывает
            type = cases.getString(id + ".animation", "roulette");
            menu = new Menu(id, false);
            menu.inv = Bukkit.createInventory(menu, 27, "Кейс: " + id);
        }

        void start() {
            if (type.equals("instant")) { finish(); return; }
            for (int i = 0; i < 27; i++) menu.inv.setItem(i, named(Material.GRAY_STAINED_GLASS_PANE, " "));
            menu.inv.setItem(4, named(Material.HOPPER, "&eПриз"));
            for (int i = 0; i < 9; i++) reel.add(roll(list).icon);
            p.openInventory(menu.inv);
            runTaskTimer(Main.this, 1, 1);
        }

        @Override public void run() {
            if (wait-- > 0) return;
            if (step >= steps + 10) { finish(); return; }
            if (step < steps) {
                if (type.equals("blink")) menu.inv.setItem(13, step == steps - 1 ? win.icon : roll(list).icon);
                else {
                    reel.removeFirst();
                    // на этом шаге приз добавляется так, чтобы остановиться в центре
                    reel.add(step == steps - 5 ? win.icon : roll(list).icon);
                    for (int i = 0; i < 9; i++) menu.inv.setItem(9 + i, reel.get(i));
                }
                p.playSound(p.getLocation(), getConfig().getString("animation.tick-sound"), 1f, 1f);
                wait = getConfig().getInt("animation.max-delay") * step * step / (steps * steps);
                step++;
            } else { step = steps + 10; wait = 30; } // пауза на результате
        }

        void finish() {
            if (openings.remove(p.getUniqueId()) == null) return;
            if (type != null && !type.equals("instant")) cancel();
            if (win.item) {
                for (ItemStack rest : p.getInventory().addItem(win.icon.clone()).values())
                    p.getWorld().dropItemNaturally(p.getLocation(), rest);
            } else {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), win.command.replace("%player%", p.getName()));
            }
            String name = win.icon.hasItemMeta() && win.icon.getItemMeta().hasDisplayName()
                    ? win.icon.getItemMeta().getDisplayName()
                    : win.icon.getType().name() + " x" + win.icon.getAmount();
            Bukkit.broadcastMessage(color(getConfig().getString("broadcast"))
                    .replace("%player%", p.getName()).replace("%reward%", name).replace("%case%", id));
            p.playSound(p.getLocation(), getConfig().getString("animation.win-sound"), 1f, 1f);
            for (String n : getConfig().getStringList("animation.particles")) {
                try { p.getWorld().spawnParticle(Particle.valueOf(n), loc, 40, 0.3, 0.5, 0.3, 0.1); break; }
                catch (IllegalArgumentException ignored) { }
            }
        }
    }
}
