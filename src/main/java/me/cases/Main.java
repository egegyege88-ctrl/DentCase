package me.cases;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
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

    private final Map<String, List<ArmorStand>> holos = new HashMap<>();

    static class Menu implements InventoryHolder {
        final String id; final boolean editor; Inventory inv;
        Location loc; // не null у главного меню кейса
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
        getServer().getScheduler().runTaskTimer(this, this::refreshHolos, 20, 40);
        getServer().getScheduler().runTaskTimer(this, this::snow, 20, 6);
        getServer().getScheduler().runTaskTimer(this, this::animateMenus, 20, 10);
    }

    @Override public void onDisable() {
        for (Opening o : new ArrayList<>(openings.values())) o.finish();
        for (String id : new ArrayList<>(holos.keySet())) removeHolo(id);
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

    // имена частиц различаются между 1.16.5 и 1.21
    private void particle(Location l, int count, double spread, String... names) {
        for (String n : names) {
            try { l.getWorld().spawnParticle(Particle.valueOf(n), l, count, spread, spread, spread, 0.02); return; }
            catch (IllegalArgumentException ignored) { }
        }
    }

    private void snow() {
        for (String id : cases.getKeys(false)) {
            String pos = cases.getString(id + ".block");
            if (pos == null || cases.getBoolean(id + ".nosnow")) continue;
            String[] c = pos.split(",");
            World w = Bukkit.getWorld(c[0]);
            int x = Integer.parseInt(c[1]), y = Integer.parseInt(c[2]), z = Integer.parseInt(c[3]);
            if (w == null || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
            particle(new Location(w, x + 0.5, y + 2.8, z + 0.5), 4, 0.9, "SNOWBALL", "ITEM_SNOWBALL");
            particle(new Location(w, x + 0.5, y + 1, z + 0.5), 2, 0.5, "END_ROD");
        }
    }

    private final Set<Menu> shimmer = new HashSet<>();
    private int tick;

    private void border(Inventory inv) {
        for (int i = 0; i < 54; i++) {
            if (!(i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8) || i == 4 || i == 47 || i == 49 || i == 51) continue;
            Material[] m = {Material.RED_STAINED_GLASS_PANE, Material.WHITE_STAINED_GLASS_PANE,
                    Material.GREEN_STAINED_GLASS_PANE};
            inv.setItem(i, named(m[(i + tick) % 3], "&f❄"));
        }
    }

    private void animateMenus() {
        tick++;
        shimmer.removeIf(m -> m.inv.getViewers().isEmpty());
        for (Menu m : shimmer) border(m.inv);
    }

    private void removeHolo(String id) {
        List<ArmorStand> old = holos.remove(id);
        if (old != null) for (ArmorStand a : old) a.remove();
    }

    // голограммы не сохраняются в мир и создаются заново после прогрузки чанка
    private void refreshHolos() {
        for (String id : cases.getKeys(false)) {
            String pos = cases.getString(id + ".block");
            if (pos == null || busy(id)) continue;
            List<ArmorStand> old = holos.get(id);
            if (old != null && old.stream().allMatch(ArmorStand::isValid)) continue;
            String[] c = pos.split(",");
            World w = Bukkit.getWorld(c[0]);
            int x = Integer.parseInt(c[1]), y = Integer.parseInt(c[2]), z = Integer.parseInt(c[3]);
            if (w == null || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
            removeHolo(id);
            List<String> lines = cases.isSet(id + ".hologram") ? cases.getStringList(id + ".hologram")
                    : Arrays.asList(cases.getBoolean(id + ".donate") ? "&6&lДОНАТ КЕЙС" : "&b&lКейс " + id,
                    "&7Нажми ПКМ, чтобы открыть");
            List<ArmorStand> stands = new ArrayList<>();
            ItemStack texture = cases.getItemStack(id + ".texture");
            double lift = texture == null ? 0 : 0.6;
            if (texture != null) {
                ArmorStand t = w.spawn(new Location(w, x + 0.5, y - 0.35, z + 0.5), ArmorStand.class);
                t.setVisible(false);
                t.setMarker(true);
                t.setGravity(false);
                t.setPersistent(false);
                t.getEquipment().setHelmet(texture);
                stands.add(t);
            }
            for (int i = 0; i < lines.size(); i++) {
                Location l = new Location(w, x + 0.5, y + 1.15 + lift + (lines.size() - 1 - i) * 0.28, z + 0.5);
                ArmorStand a = w.spawn(l, ArmorStand.class);
                a.setVisible(false);
                a.setMarker(true);
                a.setGravity(false);
                a.setPersistent(false);
                a.setCustomName(color(lines.get(i)));
                a.setCustomNameVisible(true);
                stands.add(a);
            }
            holos.put(id, stands);
        }
    }

    private void addGroup(String id, String group, String time, int chance) {
        String t = time.equalsIgnoreCase("forever") ? "forever" : "temporary";
        String cmd = getConfig().getString("luckperms." + t).replace("%group%", group).replace("%time%", time);
        add(id, named(Material.NAME_TAG, "&6" + group + " &7(" + time + ")"), cmd, chance);
    }

    private void fillDonate(String id) {
        List<String> groups = getConfig().getStringList("donate-groups");
        if (groups.isEmpty()) groups = Arrays.asList("vip:30d:60", "premium:30d:30", "deluxe:30d:10");
        for (String line : groups) {
            String[] g = line.split(":");
            addGroup(id, g[0], g[1], Integer.parseInt(g[2]));
        }
        cases.set(id + ".donate", true);
        save(cases, "cases.yml");
        removeHolo(id);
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
            cases.set(id + ".animation", "xmas");
            save(cases, "cases.yml");
            if (id.equals("donate") || (a.length > 2 && a[2].equalsIgnoreCase("donate"))) fillDonate(id);
            s.sendMessage("Кейс создан: " + id);
            return true;
        }
        if (!cases.contains(id)) { s.sendMessage("Нет такого кейса"); return true; }
        if (sub.equals("delete")) {
            removeHolo(id);
            cases.set(id, null);
            save(cases, "cases.yml");
        } else if (sub.equals("anim") && a.length > 2 && a[2].matches("xmas|snowman|gifts|roulette|blink|circle|rainbow|random|instant")) {
            cases.set(id + ".animation", a[2]);
            save(cases, "cases.yml");
        } else if (sub.equals("set") && s instanceof Player) {
            Block b = ((Player) s).getTargetBlockExact(5);
            if (b == null) { s.sendMessage("Смотри на блок"); return true; }
            cases.set(id + ".block", key(b));
            save(cases, "cases.yml");
            removeHolo(id);
        } else if (sub.equals("shop") && a.length > 2) {
            cases.set(id + ".shop", String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
            save(cases, "cases.yml");
        } else if (sub.equals("texture") && s instanceof Player) {
            ItemStack hand = ((Player) s).getInventory().getItemInMainHand();
            cases.set(id + ".texture", hand.getType() == Material.AIR ? null : hand.clone());
            save(cases, "cases.yml");
            removeHolo(id);
        } else if (sub.equals("snow") && a.length > 2) {
            cases.set(id + ".nosnow", a[2].equalsIgnoreCase("off"));
            save(cases, "cases.yml");
        } else if (sub.equals("title") && a.length > 2) {
            cases.set(id + ".title", String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
            save(cases, "cases.yml");
        } else if (sub.equals("donate")) {
            fillDonate(id);
        } else if (sub.equals("holo") && a.length > 2) {
            String text = String.join(" ", Arrays.copyOfRange(a, 2, a.length));
            cases.set(id + ".hologram", text.equalsIgnoreCase("off")
                    ? new ArrayList<String>() : Arrays.asList(text.split("\\|")));
            save(cases, "cases.yml");
            removeHolo(id);
        } else if (sub.equals("edit") && s instanceof Player) {
            edit((Player) s, id);
            return true;
        } else if (sub.equals("addgroup") || sub.equals("addcmd")) {
            try {
                if (sub.equals("addgroup")) {
                    // /case addgroup <кейс> <группа> <30d|forever> <шанс>
                    int chance = Math.max(1, Integer.parseInt(a[4]));
                    addGroup(id, a[2], a[3], chance);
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
        for (String l : new String[]{"create|delete|set|edit <кейс>", "anim <кейс> xmas|snowman|gifts|roulette|blink|circle|rainbow|random|instant",
                "create <кейс> donate", "donate <кейс>", "texture <кейс> (предмет в руке)", "snow <кейс> on|off", "title <кейс> <заголовок>", "shop <кейс> <где купить>", "holo <кейс> <строка1|строка2|off>",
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
        if (menu.loc != null) {
            Player p = (Player) e.getWhoClicked();
            int clicked = e.getRawSlot();
            if (clicked != 49 && clicked != 51) return;
            // меню меняем на следующем тике, не внутри события клика
            getServer().getScheduler().runTask(this, () -> {
                p.closeInventory();
                if (clicked == 49) open(p, menu.id, menu.loc);
                else p.sendMessage(color(cases.getString(menu.id + ".shop",
                        getConfig().getString("shop", "&6Купить ключи можно у администрации сервера"))));
            });
            return;
        }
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
        if (openings.containsKey(p.getUniqueId())) return;
        if (busy(id)) { p.sendMessage(color("&cКейс сейчас открывают, подожди")); return; }
        openMain(p, id, e.getClickedBlock().getLocation().add(0.5, 1.2, 0.5));
    }

    private boolean busy(String id) {
        return openings.values().stream().anyMatch(o -> o.id.equals(id));
    }

    private void openMain(Player p, String id, Location loc) {
        Menu menu = new Menu(id, false);
        menu.loc = loc;
        menu.inv = Bukkit.createInventory(menu, 54,
                color(cases.getString(id + ".title", "&4❄ &lКейс " + id + " &4❄")));
        List<Reward> list = rewards(id);
        list.sort((x, y) -> y.chance - x.chance);
        double total = 0;
        for (Reward r : list) total += r.chance;
        border(menu.inv);
        ItemStack top = cases.getItemStack(id + ".texture");
        top = top == null ? new ItemStack(Material.NETHER_STAR) : top.clone();
        ItemMeta tm = top.getItemMeta();
        tm.setDisplayName(color("&6&l✦ Призы кейса ✦"));
        tm.setLore(Arrays.asList(color("&7Всего призов: &f" + list.size()),
                color("&7Нажми на сундук, чтобы открыть")));
        top.setItemMeta(tm);
        menu.inv.setItem(4, top);
        for (int i = 0; i < list.size() && i < 28; i++) {
            ItemStack icon = list.get(i).icon.clone();
            ItemMeta m = icon.getItemMeta();
            double chance = list.get(i).chance * 100 / total;
            String rarity = chance >= 30 ? "&7Обычный" : chance >= 10 ? "&aРедкий"
                    : chance >= 3 ? "&5&lЭпический" : "&6&lЛегендарный";
            m.setLore(Arrays.asList(color(rarity), color("&7Шанс: &e" + String.format("%.1f", chance) + "%")));
            icon.setItemMeta(m);
            menu.inv.setItem(10 + i / 7 * 9 + i % 7, icon);
        }
        shimmer.add(menu);

        ItemStack keys = named(Material.TRIPWIRE_HOOK, "&eВаши ключи");
        ItemMeta m = keys.getItemMeta();
        List<String> lore = new ArrayList<>();
        for (String c : cases.getKeys(false))
            lore.add(color((c.equals(id) ? "&a" : "&7") + c + ": &f" + data.getInt(keyPath(p.getUniqueId(), c))));
        m.setLore(lore);
        keys.setItemMeta(m);
        menu.inv.setItem(47, keys);
        menu.inv.setItem(49, named(Material.CHEST, "&a&lОткрыть кейс &7(ключей: "
                + data.getInt(keyPath(p.getUniqueId(), id)) + ")"));
        menu.inv.setItem(51, named(Material.EMERALD, "&6&lГде купить"));
        p.openInventory(menu.inv);
    }

    private void open(Player p, String id, Location loc) {
        if (!p.isOnline() || !cases.contains(id) || openings.containsKey(p.getUniqueId()) || busy(id)) return;
        List<Reward> list = rewards(id);
        String path = keyPath(p.getUniqueId(), id);
        if (list.isEmpty()) { p.sendMessage("Кейс пуст"); return; }
        if (data.getInt(path) < 1) { p.sendMessage(color("&cНет ключа")); return; }
        data.set(path, data.getInt(path) - 1);
        save(data, "data.yml");
        Opening o = new Opening(p, id, list, loc);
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
            menu.inv = Bukkit.createInventory(menu, type.equals("xmas") ? 54 : 27, "Кейс: " + id);
        }

        void start() {
            if (type.equals("instant")) { finish(); return; }
            if (type.matches("xmas|snowman|gifts")) {
                p.closeInventory();
                removeHolo(id);
                runTaskTimer(Main.this, 1, 1);
                return;
            }
            for (int i = 0; i < 27; i++) menu.inv.setItem(i, named(Material.GRAY_STAINED_GLASS_PANE, " "));
            menu.inv.setItem(4, named(Material.HOPPER, "&eПриз"));
            for (int i = 0; i < 9; i++) reel.add(roll(list).icon);
            p.openInventory(menu.inv);
            runTaskTimer(Main.this, 1, 1);
        }

        private void animate(boolean last) {
            if (type.equals("blink")) {
                menu.inv.setItem(13, last ? win.icon : roll(list).icon);
            } else if (type.equals("circle")) {
                reel.addFirst(reel.removeLast());
                int[] ring = {3, 4, 5, 14, 23, 22, 21, 12};
                for (int i = 0; i < ring.length; i++) menu.inv.setItem(ring[i], reel.get(i));
                menu.inv.setItem(13, last ? win.icon : roll(list).icon);
            } else if (type.equals("random")) {
                if (last) {
                    for (int i = 0; i < 27; i++) menu.inv.setItem(i, named(Material.LIME_STAINED_GLASS_PANE, " "));
                    menu.inv.setItem(13, win.icon);
                } else menu.inv.setItem(random.nextInt(27), roll(list).icon);
            } else {
                reel.removeFirst();
                // приз добавляется так, чтобы остановиться в центре
                reel.add(step == steps - 5 ? win.icon : roll(list).icon);
                for (int i = 0; i < 9; i++) menu.inv.setItem(9 + i, reel.get(i));
                if (type.equals("rainbow")) {
                    Material[] glass = {Material.RED_STAINED_GLASS_PANE, Material.ORANGE_STAINED_GLASS_PANE,
                            Material.YELLOW_STAINED_GLASS_PANE, Material.LIME_STAINED_GLASS_PANE,
                            Material.LIGHT_BLUE_STAINED_GLASS_PANE, Material.PURPLE_STAINED_GLASS_PANE};
                    for (int i = 0; i < 27; i++)
                        if ((i < 9 || i > 17) && i != 4)
                            menu.inv.setItem(i, named(glass[(i + step) % glass.length], " "));
                }
            }
        }

        private final List<ArmorStand> scene = new ArrayList<>();
        private final List<ArmorStand> tree = new ArrayList<>();

        private void sound(String key, float pitch) {
            p.getWorld().playSound(loc, key, 1f, pitch);
        }

        private Location base() { return loc.clone().add(0, -1.2, 0); }

        // блок или предмет на голове невидимой маленькой стойки
        private ArmorStand show(ItemStack item, double x, double y, double z) {
            Location l = base().add(x, y - 0.7, z);
            ArmorStand a = l.getWorld().spawn(l, ArmorStand.class);
            a.setVisible(false);
            a.setMarker(true);
            a.setSmall(true);
            a.setGravity(false);
            a.setPersistent(false);
            a.getEquipment().setHelmet(item);
            scene.add(a);
            particle(base().add(x, y, z), 8, 0.2, "VILLAGER_HAPPY", "HAPPY_VILLAGER");
            return a;
        }

        private void layer(double y, double r) {
            ItemStack leaves = new ItemStack(Material.SPRUCE_LEAVES);
            tree.add(show(leaves, 0, y, 0));
            tree.add(show(leaves, r, y, 0));
            tree.add(show(leaves, -r, y, 0));
            tree.add(show(leaves, 0, y, r));
            tree.add(show(leaves, 0, y, -r));
        }

        private void reveal() {
            for (ArmorStand a : tree) a.remove();
            particle(base().add(0, 2, 0), 120, 0.5, "FIREWORKS_SPARK", "FIREWORK");
            ArmorStand prize = show(win.icon.clone(), 0, 1.8, 0);
            prize.setCustomName(color(win.icon.hasItemMeta() && win.icon.getItemMeta().hasDisplayName()
                    ? win.icon.getItemMeta().getDisplayName() : "&e" + win.icon.getType().name()));
            prize.setCustomNameVisible(true);
            sound("entity.firework_rocket.large_blast", 1f);
            sound("ui.toast.challenge_complete", 1f);
            wait = 70;
        }

        private void snowman() {
            int f = step++;
            wait = 4;
            particle(base().add(0, 3.5, 0), 40, 1.3, "SNOWBALL", "ITEM_SNOWBALL");
            if (f >= 4 && f <= 12 && f % 4 == 0) {
                Material m = f == 12 ? Material.CARVED_PUMPKIN : Material.SNOW_BLOCK;
                tree.add(show(new ItemStack(m), 0, 1.3 + (f / 4 - 1) * 0.44, 0));
                sound("block.snow.place", 0.6f + f * 0.05f);
            } else if (f > 12 && f < 24) {
                double angle = f * 0.9;
                particle(base().add(Math.cos(angle), 1.8, Math.sin(angle)), 6, 0.05, "END_ROD");
                sound("block.note_block.bell", 0.6f + (f - 12) * 0.1f);
            } else if (f == 24) reveal();
            else if (f > 24) finish();
        }

        private void gifts() {
            int f = step++;
            wait = 1;
            Material[] m = {Material.RED_WOOL, Material.LIME_WOOL, Material.CHEST,
                    Material.BLUE_WOOL, Material.YELLOW_WOOL, Material.ENDER_CHEST};
            if (f == 0) for (Material gift : m) tree.add(show(new ItemStack(gift), 0, 1.3, 0));
            if (f < 50) { // хоровод подарков, в конце сходятся в центр
                double r = f < 35 ? Math.min(1.3, f * 0.1) : 1.3 * (50 - f) / 15.0;
                for (int i = 0; i < tree.size(); i++) {
                    double angle = f * 0.2 + i * Math.PI / 3;
                    tree.get(i).teleport(base().add(Math.cos(angle) * r, 1.0 + f * 0.015, Math.sin(angle) * r));
                }
                particle(base().add(0, 3, 0), 5, 1.0, "SNOWBALL", "ITEM_SNOWBALL");
                if (f % 5 == 0) sound("block.note_block.chime", 0.5f + f * 0.03f);
            } else if (f == 50) reveal();
            else finish();
        }

        private void xmas() {
            int f = step++;
            wait = 6;
            particle(base().add(0, 3.5, 0), 25, 1.2, "SNOWBALL", "ITEM_SNOWBALL");
            if (f == 0) {
                sound("block.chest.close", 0.8f);
                particle(base().add(0, 1, 0), 30, 0.3, "CLOUD");
                wait = 12;
            } else if (f < 5) { // подарки по углам
                double[][] c = {{1.1, 1.1}, {-1.1, 1.1}, {-1.1, -1.1}, {1.1, -1.1}};
                Material[] m = {Material.RED_WOOL, Material.LIME_WOOL, Material.CHEST, Material.BLUE_WOOL};
                show(new ItemStack(m[f - 1]), c[f - 1][0], 0.25, c[f - 1][1]);
                sound("entity.item.pickup", 0.8f + f * 0.1f);
            } else if (f < 10) { // ёлочка растёт
                wait = 10;
                if (f == 5) tree.add(show(new ItemStack(Material.SPRUCE_LOG), 0, 1.3, 0));
                if (f == 6) layer(1.72, 0.45);
                if (f == 7) layer(2.14, 0.3);
                if (f == 8) tree.add(show(new ItemStack(Material.SPRUCE_LEAVES), 0, 2.56, 0));
                if (f == 9) tree.add(show(new ItemStack(Material.GLOWSTONE), 0, 2.98, 0));
                sound("block.note_block.bell", 0.6f + (f - 5) * 0.25f);
            } else if (f < 26) { // гирлянда по спирали
                wait = 3;
                for (int i = 0; i < 3; i++) {
                    double angle = f * 0.7 + i * 2.1, h = 1.5 + (f - 10) * 0.09;
                    double r = 0.9 - (f - 10) * 0.035;
                    particle(base().add(Math.cos(angle) * r, h, Math.sin(angle) * r), 3, 0.02,
                            i == 0 ? "FLAME" : i == 1 ? "END_ROD" : "VILLAGER_HAPPY", "HAPPY_VILLAGER");
                }
                sound("block.note_block.chime", 0.7f + (f - 10) * 0.08f);
            } else if (f == 26) reveal();
            } else finish();
        }

        @Override public void run() {
            if (wait-- > 0) return;
            if (type.equals("xmas")) { xmas(); return; }
            if (type.equals("snowman")) { snowman(); return; }
            if (type.equals("gifts")) { gifts(); return; }
            if (step >= steps + 10) { finish(); return; }
            if (step < steps) {
                animate(step == steps - 1);
                p.playSound(p.getLocation(), getConfig().getString("animation.tick-sound"), 1f, 1f);
                wait = getConfig().getInt("animation.max-delay") * step * step / (steps * steps);
                step++;
            } else { step = steps + 10; wait = 30; } // пауза на результате
        }

        void finish() {
            if (openings.remove(p.getUniqueId()) == null) return;
            if (type != null && !type.equals("instant")) cancel();
            for (ArmorStand a : scene) a.remove();
            if (win.item) {
                for (ItemStack rest : p.getInventory().addItem(win.icon.clone()).values())
                    p.getWorld().dropItemNaturally(p.getLocation(), rest);
            } else {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), win.command.replace("%player%", p.getName()));
            }
            String name = win.icon.hasItemMeta() && win.icon.getItemMeta().hasDisplayName()
                    ? win.icon.getItemMeta().getDisplayName()
                    : win.icon.getType().name() + " x" + win.icon.getAmount();
            p.sendTitle(color("&6&l✦ Поздравляем! ✦"), name, 10, 60, 20);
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
