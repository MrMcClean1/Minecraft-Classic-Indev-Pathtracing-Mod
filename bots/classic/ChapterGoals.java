package com.mrmcclean.classicpt.bots;

import net.minecraft.entity.mob.player.PlayerEntity;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.*;

/**
 * Chapter 1 ("The Beginning", Classic 0.30) goals for Through the Ages.
 * Tracks shelter, landmark, companion bot, and roster export, mirroring progress to
 * ~/.minecraft-through-the-ages/chapters.properties so Classic unlocks Indev cleanly.
 */
public final class ChapterGoals {
    private ChapterGoals() {}

    public static final class Goal {
        public final String id, title;
        public Goal(String id, String title) { this.id = id; this.title = title; }
    }

    public static final List<Goal> GOALS = Collections.unmodifiableList(Arrays.asList(
            new Goal("companion", "Recruit a companion bot (/bot spawn)"),
            new Goal("shelter", "Build a shelter (12+ planks, cobble, or bricks nearby)"),
            new Goal("landmark", "Raise a first landmark (built blocks 8+ high near you)"),
            new Goal("explore", "Explore the Classic world (walk 40+ blocks from start)"),
            new Goal("export", "Save your companion for Indev (/bot export)")
    ));

    private static final Set<String> reached = new LinkedHashSet<String>();
    private static boolean loaded = false;
    private static int tickCount = 0;
    private static double startX = Double.NaN, startZ = Double.NaN;

    private static File goalsFile() { return new File("config", "classic-goals.properties"); }

    private static void load() {
        if (loaded) return;
        loaded = true;
        File f = goalsFile();
        if (!f.isFile()) return;
        Properties p = new Properties();
        try {
            FileInputStream in = new FileInputStream(f);
            try { p.load(in); } finally { in.close(); }
            for (String k : p.stringPropertyNames()) {
                if ("true".equalsIgnoreCase(p.getProperty(k))) reached.add(k);
            }
        } catch (Throwable ignored) {}
    }

    private static void save() {
        File f = goalsFile();
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Properties p = new Properties();
        for (String id : reached) p.setProperty(id, "true");
        try {
            FileOutputStream out = new FileOutputStream(f);
            try { p.store(out, "Classic 0.30 Chapter 1 goals"); } finally { out.close(); }
        } catch (Throwable ignored) {}
    }

    public static void markExported(PlayerEntity p) {
        load();
        if (reached.add("export")) {
            save();
            if (p != null) {
                Names.tell(p, "Chapter 1 goal reached (" + reached.size() + "/" + GOALS.size() + "): Save your companion for Indev");
                BotRoster.recordChapter(Names.CHAPTER_KEY, p.name, reached.size(), GOALS.size());
            }
        }
    }

    public static void tick(World w, PlayerEntity p) {
        if (w == null || p == null) return;
        load();
        if (Double.isNaN(startX)) { startX = p.x; startZ = p.z; }
        if (++tickCount % 40 != 0) return;
        check(w, p);
    }

    public static void check(World w, PlayerEntity p) {
        load();
        if (w == null || p == null) return;
        int newly = 0;
        if (!reached.contains("companion") && !Bots.bots(w).isEmpty()) {
            reached.add("companion"); newly++;
            Names.tell(p, "Chapter 1 goal reached (" + reached.size() + "/" + GOALS.size() + "): Recruit a companion bot");
        }
        if (!reached.contains("explore") && !Double.isNaN(startX)) {
            double dist = Math.hypot(p.x - startX, p.z - startZ);
            if (dist >= 40.0) {
                reached.add("explore"); newly++;
                Names.tell(p, "Chapter 1 goal reached (" + reached.size() + "/" + GOALS.size() + "): Explore the Classic world");
            }
        }
        if (!reached.contains("shelter") || !reached.contains("landmark")) {
            int px = (int) Math.floor(p.x), py = (int) Math.floor(p.y), pz = (int) Math.floor(p.z);
            int built = 0;
            int minBuiltY = 999, maxBuiltY = -1;
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -8; dz <= 8; dz++) {
                    int bx = px + dx, bz = pz + dz;
                    if (bx < 1 || bz < 1 || bx >= w.sizeX - 1 || bz >= w.sizeZ - 1) continue;
                    for (int dy = -4; dy <= 14; dy++) {
                        int by = py + dy;
                        if (by < 1 || by >= w.sizeY - 1) continue;
                        int id = w.getBlock(bx, by, bz);
                        if (id == 4 || id == 5 || id == 20 || id == 45 || (id >= 21 && id <= 36)) {
                            built++;
                            if (by < minBuiltY) minBuiltY = by;
                            if (by > maxBuiltY) maxBuiltY = by;
                        }
                    }
                }
            }
            if (!reached.contains("shelter") && built >= 12) {
                reached.add("shelter"); newly++;
                Names.tell(p, "Chapter 1 goal reached (" + reached.size() + "/" + GOALS.size() + "): Build a shelter");
            }
            if (!reached.contains("landmark") && maxBuiltY - minBuiltY >= 7 && built >= 8) {
                reached.add("landmark"); newly++;
                Names.tell(p, "Chapter 1 goal reached (" + reached.size() + "/" + GOALS.size() + "): Raise a first landmark");
            }
        }
        if (newly > 0) {
            save();
            BotRoster.recordChapter(Names.CHAPTER_KEY, p.name, reached.size(), GOALS.size());
        }
    }

    public static void showGoals(PlayerEntity p) {
        load();
        Names.tell(p, "Classic 0.30 Chapter 1 goals (" + reached.size() + "/" + GOALS.size() + "):");
        for (Goal g : GOALS) {
            Names.tell(p, (reached.contains(g.id) ? "  [x] " : "  [ ] ") + g.title);
        }
    }

    public static boolean handleCommand(World w, PlayerEntity p, String raw) {
        if (raw == null) return false;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("/goals")) {
            check(w, p);
            showGoals(p);
            return true;
        }
        return false;
    }
}
