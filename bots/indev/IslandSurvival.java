package com.mrmcclean.classicpt.bots;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.mob.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Pack 4: Indev Island Survival (Indev 20100223, Chapter 2 of Through the Ages).
 * - Six finite-island scenarios (/scenario list | /scenario <id>) calling Indev's own generator a(size, shape, type, theme)
 * - Nine survival & settlement goals (/goals or press K), saved in config/indev-goals.properties
 * - Enables bot towns by default when pack mode is active (config/indev-island.properties)
 * - Reports Indev chapter progress to ~/.minecraft-through-the-ages/chapters.properties
 */
public final class IslandSurvival {
    private IslandSurvival() {}

    public static final class Scenario {
        public final String id, title, desc;
        /** Indev Minecraft.a(size, shape, type, theme): size 0=Small/1=Normal/2=Huge, shape 0=Square/1=Long/2=Deep, type 0=Inland/1=Island/2=Floating/3=Flat, theme 0=Normal/1=Hell/2=Paradise/3=Woods */
        public final int size, shape, type, theme;
        public Scenario(String id, String title, String desc, int size, int shape, int type, int theme) {
            this.id = id; this.title = title; this.desc = desc;
            this.size = size; this.shape = shape; this.type = type; this.theme = theme;
        }
    }

    public static final List<Scenario> SCENARIOS = Collections.unmodifiableList(Arrays.asList(
            new Scenario("castaway", "Castaway Island", "Small square island, normal theme (classic survival)", 0, 0, 1, 0),
            new Scenario("paradise", "Paradise Atoll", "Normal square island, sunny paradise theme", 1, 0, 1, 2),
            new Scenario("sky", "Sky Archipelago", "Small floating island suspended in the clouds", 0, 0, 2, 0),
            new Scenario("woods", "Deep Woods Frontier", "Normal inland forest with dense timber", 1, 0, 0, 3),
            new Scenario("hell", "Hellfire Atoll", "Small hell-themed volcanic island (hardcore feel)", 0, 0, 1, 1),
            new Scenario("flat", "Settler's Flat", "Small flat map built for fast bot-town expansion", 0, 0, 3, 0)
    ));

    public static final class Goal {
        public final String id, title, kind;
        public final int target, count;
        public Goal(String id, String title, String kind, int target, int count) {
            this.id = id; this.title = title; this.kind = kind; this.target = target; this.count = count;
        }
    }

    public static final List<Goal> GOALS = Collections.unmodifiableList(Arrays.asList(
            new Goal("table", "First shelter: Craft a Crafting Table", "item", 58, 1),
            new Goal("furnace", "Fire & forge: Craft a Furnace", "item", 61, 1),
            new Goal("torches", "Light the shore: 8 Torches", "item", 50, 8),
            new Goal("iron", "Island ore: Smelt an Iron Ingot", "item", 265, 1),
            new Goal("farm", "Island harvest: Wheat or Bread", "food", 296, 1),
            new Goal("town_start", "Found a settlement: Start a Bot Town", "town_found", 1, 1),
            new Goal("town3", "Growing village: 3 Town Buildings", "town_build", 3, 3),
            new Goal("town5", "Island capital: 5 Town Buildings", "town_build", 5, 5),
            new Goal("lighthouse", "Island lighthouse: Torch beacon at Y >= 50", "lighthouse", 50, 1)
    ));

    public static boolean enabled = false;
    public static String activeScenario = "castaway";
    public static boolean autoTowns = true;
    private static boolean loaded = false;
    private static final Map<String, Set<String>> reachedByScenario = new LinkedHashMap<String, Set<String>>();
    private static int tickCount = 0;

    private static Set<String> currentSet() {
        String key = activeScenario == null || activeScenario.isEmpty() ? "castaway" : activeScenario;
        Set<String> s = reachedByScenario.get(key);
        if (s == null) {
            s = new LinkedHashSet<String>();
            reachedByScenario.put(key, s);
        }
        return s;
    }

    private static File configFile() { return new File("config", "indev-island.properties"); }
    private static File goalsFile() { return new File("config", "indev-goals.properties"); }

    public static void load() {
        if (loaded) return;
        loaded = true;
        File f = configFile();
        if (f.isFile()) {
            Properties p = new Properties();
            try {
                FileInputStream in = new FileInputStream(f);
                try { p.load(in); } finally { in.close(); }
                enabled = "true".equalsIgnoreCase(p.getProperty("enabled", "false").trim());
                activeScenario = p.getProperty("scenario", "castaway").trim().toLowerCase(Locale.ROOT);
                autoTowns = !"false".equalsIgnoreCase(p.getProperty("autoTowns", "true").trim());
            } catch (Throwable ignored) {}
        }
        if (enabled && autoTowns) BotConfig.towns = true;
        loadGoals();
    }

    public static void saveConfig() {
        File f = configFile();
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Properties p = new Properties();
        p.setProperty("enabled", String.valueOf(enabled));
        p.setProperty("scenario", activeScenario);
        p.setProperty("autoTowns", String.valueOf(autoTowns));
        try {
            FileOutputStream out = new FileOutputStream(f);
            try { p.store(out, "Indev Island Survival scenario settings"); } finally { out.close(); }
        } catch (Throwable ignored) {}
    }

    private static void loadGoals() {
        reachedByScenario.clear();
        File f = goalsFile();
        if (!f.isFile()) return;
        Properties p = new Properties();
        try {
            FileInputStream in = new FileInputStream(f);
            try { p.load(in); } finally { in.close(); }
            for (String k : p.stringPropertyNames()) {
                if (!"true".equalsIgnoreCase(p.getProperty(k))) continue;
                int dot = k.indexOf('.');
                String sc = dot > 0 ? k.substring(0, dot) : activeScenario;
                String gid = dot > 0 ? k.substring(dot + 1) : k;
                Set<String> s = reachedByScenario.get(sc);
                if (s == null) { s = new LinkedHashSet<String>(); reachedByScenario.put(sc, s); }
                s.add(gid);
            }
        } catch (Throwable ignored) {}
    }

    private static void saveGoals() {
        File f = goalsFile();
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Properties p = new Properties();
        p.setProperty("_scenario", activeScenario);
        for (Map.Entry<String, Set<String>> e : reachedByScenario.entrySet()) {
            for (String id : e.getValue()) p.setProperty(e.getKey() + "." + id, "true");
        }
        try {
            FileOutputStream out = new FileOutputStream(f);
            try { p.store(out, "Indev Island Survival goals progress (per scenario)"); } finally { out.close(); }
        } catch (Throwable ignored) {}
    }

    public static void resetGoals() {
        load();
        currentSet().clear();
        saveGoals();
    }

    public static Scenario findScenario(String id) {
        if (id == null) return null;
        String q = id.trim().toLowerCase(Locale.ROOT);
        for (Scenario s : SCENARIOS) if (s.id.equals(q)) return s;
        return null;
    }

    public static boolean startScenario(Minecraft mc, Scenario sc) {
        if (mc == null || sc == null) return false;
        load();
        try {
            Method gen = mc.getClass().getMethod("a", int.class, int.class, int.class, int.class);
            gen.invoke(mc, sc.size, sc.shape, sc.type, sc.theme);
            mc.openScreen(null);
            activeScenario = sc.id;
            enabled = true;
            if (autoTowns) BotConfig.towns = true;
            saveConfig();
            BotsClient.show("Island Survival scenario started: " + sc.title + " (" + sc.desc + ")");
            BotsClient.show("Press K or type /goals to see island goals, /bot town start to found your settlement.");
            return true;
        } catch (Throwable t) {
            Bots.log("IslandSurvival startScenario failed: " + t);
            return false;
        }
    }

    public static void tick(Minecraft mc) {
        load();
        if (mc == null || mc.world == null || mc.player == null) return;
        if (!enabled && currentSet().isEmpty()) return;
        if (++tickCount % 40 != 0) return;
        checkGoals(mc.world, mc.player);
    }

    public static Set<String> reachedGoals() {
        load();
        return Collections.unmodifiableSet(currentSet());
    }

    public static int checkGoals(World w, PlayerEntity p) {
        load();
        if (w == null || p == null) return 0;
        Set<String> reached = currentSet();
        int newly = 0;
        int townBuildings = Town.buildingCount(w);
        boolean hasTown = !Town.ALL.isEmpty();
        int py = (int) Math.floor(p.y - p.eyeHeight + 0.01);
        for (Goal g : GOALS) {
            if (reached.contains(g.id)) continue;
            boolean ok = false;
            if ("item".equals(g.kind)) {
                ok = countInv(p, g.target) >= g.count;
            } else if ("food".equals(g.kind)) {
                ok = (countInv(p, 296) + countInv(p, 297)) >= g.count;
            } else if ("town_found".equals(g.kind)) {
                ok = hasTown || townBuildings >= 1;
            } else if ("town_build".equals(g.kind)) {
                ok = townBuildings >= g.target;
            } else if ("lighthouse".equals(g.kind)) {
                ok = py >= g.target && countInv(p, 50) >= 1;
            }
            if (ok) {
                reached.add(g.id);
                newly++;
                Names.tell(p, "Island goal reached (" + reached.size() + "/" + GOALS.size() + "): " + g.title);
            }
        }
        if (newly > 0) {
            saveGoals();
            BotRoster.recordChapter(Names.CHAPTER_KEY, p.name, reached.size(), GOALS.size());
        }
        return newly;
    }

    private static int countInv(PlayerEntity p, int id) {
        int n = 0;
        if (p.inventory == null) return 0;
        for (int i = 0; i < p.inventory.getSize(); i++) {
            ItemStack s = p.inventory.getItem(i);
            if (s != null && s.id == id) n += s.size;
        }
        return n;
    }

    public static void showGoals(PlayerEntity p) {
        load();
        Set<String> reached = currentSet();
        Scenario cur = findScenario(activeScenario);
        String label = cur == null ? activeScenario : cur.title;
        Names.tell(p, "Indev Island Survival [" + label + "] (" + reached.size() + "/" + GOALS.size() + " goals):");
        for (Goal g : GOALS) {
            Names.tell(p, (reached.contains(g.id) ? "  [x] " : "  [ ] ") + g.title);
        }
    }

    /** Handles /scenario and /goals in Indev. Returns true if consumed. */
    public static boolean handleCommand(Minecraft mc, PlayerEntity p, String raw) {
        load();
        if (raw == null) return false;
        String m = raw.trim();
        String lower = m.toLowerCase(Locale.ROOT);
        if (lower.equals("/goals reset")) {
            resetGoals();
            Names.tell(p, "Reset goals for scenario '" + activeScenario + "'.");
            return true;
        }
        if (lower.equals("/goals")) {
            if (mc != null && mc.world != null && p != null) checkGoals(mc.world, p);
            showGoals(p);
            return true;
        }
        if (lower.equals("/scenario") || lower.startsWith("/scenario ")) {
            String arg = m.length() > 9 ? m.substring(9).trim().toLowerCase(Locale.ROOT) : "list";
            if (arg.equals("ui") || arg.equals("menu")) {
                if (mc != null) mc.openScreen(new ScenarioScreen());
                return true;
            }
            if (arg.isEmpty() || arg.equals("list")) {
                Names.tell(p, "Indev Island Survival scenarios (current: " + activeScenario + ", press F8 for menu):");
                for (Scenario s : SCENARIOS) {
                    Names.tell(p, "  /scenario " + s.id + " - " + s.title + ": " + s.desc);
                }
                return true;
            }
            Scenario sc = findScenario(arg);
            if (sc == null) {
                Names.tell(p, "Unknown scenario '" + arg + "'. Type /scenario list to see choices.");
                return true;
            }
            startScenario(mc, sc);
            return true;
        }
        return false;
    }
}
