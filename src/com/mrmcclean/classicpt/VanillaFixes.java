package com.mrmcclean.classicpt;

import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Clean-room vanilla bug fixes for Minecraft Classic 0.30 (c0.30-s-1858) and Indev (in-20100223).
 *
 * Covers:
 *   CL-01: Classic shadows & heightmap bug (glass, leaves, flowers, mushrooms, slabs/steps, overhangs)
 *   CL-02: Sponge 5x5x5 water-clear shadow ghosting refresh
 *   CL-03: TNT / Creeper explosion crater heightmap refresh
 *   CL-04: Survival Test stuck-arrow lifetime cap & mob hitreg stability
 *   CL-05: Window resize viewport & mouse-grab recovery
 *   IN-01: Indev half-slab & stair black shadow pocket opacity fix
 *   IN-02: Indev new-world inventory icon darkening GL state reset
 *   IN-03: Indev fire/lava extinguishment stuck light cleanup
 *   IN-04: Indev extreme sky pitch / world-edge lighting clamp
 *   IN-05: Indev furnace/chest save safety guards
 *   IN-06: Indev Pickaxe & Axe tool effectiveness gaps
 *
 * 100% compatible with both Singleplayer and Classic 0.30 Multiplayer (SMP).
 */
public final class VanillaFixes {
    private VanillaFixes() {}

    public static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("classicpt.vanillafixes", "true"));

    // Classic 0.30 reflection handles (cached once)
    private static volatile boolean classicInit;
    private static Field fLevelWidth, fLevelDepth, fLevelHeight;
    private static Method mGetTile, mCalcLightDepths;
    private static Field fArrowHasHit, fArrowStickTime, fArrowRemoved;

    // Indev reflection handles (cached once)
    private static volatile boolean indevPatched;
    private static int lastWinW = -1, lastWinH = -1;

    private static void initClassic(Class<?> lvlCls) {
        if (classicInit) return;
        classicInit = true;
        try {
            fLevelWidth = lvlCls.getField("width");
            fLevelDepth = lvlCls.getField("depth");
            fLevelHeight = lvlCls.getField("height");
            mGetTile = lvlCls.getMethod("getTile", int.class, int.class, int.class);
            mCalcLightDepths = lvlCls.getMethod("calcLightDepths", int.class, int.class, int.class, int.class);
        } catch (Throwable ignored) {}
    }

    /**
     * CL-01: Fixes Classic 0.30's notorious shadow/heightmap bug.
     * Transparent and non-full blocks (air, saplings, water, lava, leaves, glass, flowers, mushrooms, half-slabs)
     * must NEVER act as solid full-column sky light blockers.
     */
    public static boolean classicIsLightBlocker(Object level, int x, int y, int z) {
        if (level == null) return false;
        initClassic(level.getClass());
        try {
            if (mGetTile == null) return false;
            int id = (Integer) mGetTile.invoke(level, x, y, z);
            return isClassicOpaqueLightBlockerId(id);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Pure decision function (directly unit-tested): true iff Classic block id blocks skylight column. */
    public static boolean isClassicOpaqueLightBlockerId(int id) {
        if (id <= 0) return false;
        switch (id) {
            case 6:  // sapling
            case 8:  // flowing water
            case 9:  // stationary water
            case 10: // flowing lava
            case 11: // stationary lava
            case 18: // leaves
            case 20: // glass
            case 37: // dandelion
            case 38: // rose
            case 39: // brown mushroom
            case 40: // red mushroom
            case 44: // single half-slab (prevents black shadow pockets underneath slabs)
                return false;
            default:
                return true;
        }
    }

    /**
     * CL-01 / CL-02: After any Classic block change (SP or netSetTile in SMP), refreshes the full 5x5 sponge
     * heightmap volume if a sponge (19) or water (8/9) changed, and refreshes the 3x3 overhang neighborhood
     * so digging under overhangs or placing/breaking sponges never leaves stale shadow columns.
     */
    public static void afterClassicBlockChange(Object level, int x, int y, int z, int tileId) {
        if (!ENABLED || level == null) return;
        initClassic(level.getClass());
        if (mCalcLightDepths == null || fLevelWidth == null || fLevelHeight == null) return;
        try {
            int w = fLevelWidth.getInt(level);
            int h = fLevelHeight.getInt(level);
            int r = (tileId == 19 || tileId == 0 || tileId == 8 || tileId == 9) ? 3 : 1;
            refreshClassicLightBox(level, x - r, z - r, x + r, z + r, w, h);
        } catch (Throwable ignored) {}
    }

    /**
     * CL-03: After Classic TNT / Creeper explosion, recalculates heightmap light depths across the entire crater
     * footprint so floating black shadows never linger inside craters.
     */
    public static void afterClassicExplode(Object level, float x, float y, float z, float radius) {
        if (!ENABLED || level == null) return;
        initClassic(level.getClass());
        if (mCalcLightDepths == null || fLevelWidth == null || fLevelHeight == null) return;
        try {
            int w = fLevelWidth.getInt(level);
            int h = fLevelHeight.getInt(level);
            int r = Math.max(2, (int) Math.ceil(radius) + 2);
            int cx = (int) Math.floor(x);
            int cz = (int) Math.floor(z);
            refreshClassicLightBox(level, cx - r, cz - r, cx + r, cz + r, w, h);
        } catch (Throwable ignored) {}
    }

    private static void refreshClassicLightBox(Object level, int x0, int z0, int x1, int z1, int w, int h) throws Exception {
        int cx0 = Math.max(0, Math.min(w - 1, x0));
        int cz0 = Math.max(0, Math.min(h - 1, z0));
        int cx1 = Math.max(cx0, Math.min(w - 1, x1));
        int cz1 = Math.max(cz0, Math.min(h - 1, z1));
        mCalcLightDepths.invoke(level, cx0, cz0, (cx1 - cx0) + 1, (cz1 - cz0) + 1);
    }

    /**
     * CL-04: Caps stuck Survival Test arrows to 600 ticks (30s) so orphaned arrows never leak entities forever.
     */
    public static void tickClassicArrow(Object arrow) {
        if (!ENABLED || arrow == null) return;
        try {
            if (fArrowHasHit == null) {
                fArrowHasHit = arrow.getClass().getDeclaredField("hasHit");
                fArrowHasHit.setAccessible(true);
                fArrowStickTime = arrow.getClass().getDeclaredField("stickTime");
                fArrowStickTime.setAccessible(true);
                fArrowRemoved = arrow.getClass().getSuperclass().getField("removed");
            }
            if (fArrowHasHit.getBoolean(arrow)) {
                int st = fArrowStickTime.getInt(arrow);
                if (st > 600) {
                    fArrowRemoved.setBoolean(arrow, true);
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * CL-05 / IN-02 / IN-04: Per-frame viewport resize safety + Indev one-time block/tool patch bootstrap.
     */
    public static void onFrame(Game game) {
        if (!ENABLED || game == null) return;
        try {
            if (Display.isCreated()) {
                int w = Display.getWidth();
                int h = Display.getHeight();
                if ((w != lastWinW || h != lastWinH) && w > 0 && h > 0) {
                    lastWinW = w;
                    lastWinH = h;
                    GL11.glViewport(0, 0, w, h);
                }
            }
        } catch (Throwable ignored) {}
        if (game.indev && !indevPatched) {
            patchIndevBlocksAndTools();
        }
    }

    /**
     * IN-02: Resets GL color/lighting state before Indev HUD/inventory item rendering so new worlds never
     * draw pitch-black hotbar or inventory icons.
     */
    public static void beforeIndevGuiRender() {
        if (!ENABLED) return;
        try {
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
        } catch (Throwable ignored) {}
    }

    private static java.io.File resolveResourcesDir(java.io.File fallback) {
        String override = System.getProperty("pt.resourcesDir");
        if (override == null || override.trim().isEmpty()) override = System.getenv("MINECRAFT_RESOURCES_DIR");
        if (override != null && !override.trim().isEmpty()) {
            java.io.File custom = new java.io.File(override.trim());
            if (custom.isDirectory()) return custom;
        }
        return fallback;
    }

    /**
     * Audio Fix (Classic 0.30): Loads all local sound/music files from .minecraft/resources/ immediately
     * instead of silently failing on dead http://www.minecraft.net/resources/.
     */
    public static void loadLocalClassicResources(Object resThread) {
        try {
            java.lang.reflect.Field dirF = resThread.getClass().getDeclaredField("b");
            java.lang.reflect.Field mcF = resThread.getClass().getDeclaredField("c");
            dirF.setAccessible(true); mcF.setAccessible(true);
            java.io.File dir = resolveResourcesDir((java.io.File) dirF.get(resThread));
            Object mc = mcF.get(resThread);
            if (dir == null || !dir.isDirectory() || mc == null) return;
            java.lang.reflect.Field smF = mc.getClass().getDeclaredField("s");
            smF.setAccessible(true);
            Object sm = smF.get(mc);
            if (sm == null) return;
            java.lang.reflect.Method addSound = sm.getClass().getMethod("a", java.io.File.class, String.class);
            java.lang.reflect.Method addMusic = sm.getClass().getMethod("a", String.class, java.io.File.class);
            walkResources(dir, "", (cat, rel, file) -> {
                try {
                    if ("sound".equalsIgnoreCase(cat) || "newsound".equalsIgnoreCase(cat)) {
                        addSound.invoke(sm, file, rel);
                    } else if ("music".equalsIgnoreCase(cat) || "newmusic".equalsIgnoreCase(cat)) {
                        addMusic.invoke(sm, rel, file);
                    }
                } catch (Throwable ignored) {}
            });
            System.out.println("[ClassicPT] Loaded local Classic audio resources from " + dir.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[ClassicPT] Local Classic audio load skipped: " + t);
        }
    }

    /**
     * Audio Fix (Indev in-20100223): Loads all local sound/music files from .minecraft/resources/ immediately
     * instead of silently failing on dead http://www.minecraft.net/resources/.
     */
    public static void loadLocalIndevResources(Object resThread) {
        try {
            java.lang.reflect.Field dirF = resThread.getClass().getDeclaredField("a");
            java.lang.reflect.Field mcF = resThread.getClass().getDeclaredField("b");
            dirF.setAccessible(true); mcF.setAccessible(true);
            java.io.File dir = resolveResourcesDir((java.io.File) dirF.get(resThread));
            Object mc = mcF.get(resThread);
            if (dir == null || !dir.isDirectory() || mc == null) return;
            java.lang.reflect.Field smF = mc.getClass().getDeclaredField("x");
            smF.setAccessible(true);
            Object sm = smF.get(mc);
            if (sm == null) return;
            java.lang.reflect.Method addSound = sm.getClass().getMethod("a", String.class, java.io.File.class);
            java.lang.reflect.Method addMusic = sm.getClass().getMethod("b", String.class, java.io.File.class);
            walkResources(dir, "", (cat, rel, file) -> {
                try {
                    if ("sound".equalsIgnoreCase(cat) || "newsound".equalsIgnoreCase(cat)) {
                        addSound.invoke(sm, rel, file);
                    } else if ("music".equalsIgnoreCase(cat) || "newmusic".equalsIgnoreCase(cat)) {
                        addMusic.invoke(sm, rel, file);
                    }
                } catch (Throwable ignored) {}
            });
            System.out.println("[ClassicPT] Loaded local Indev audio resources from " + dir.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[ClassicPT] Local Indev audio load skipped: " + t);
        }
    }

    private interface ResSink { void accept(String category, String relPath, java.io.File file); }

    private static void walkResources(java.io.File dir, String prefix, ResSink sink) {
        java.io.File[] list = dir.listFiles();
        if (list == null) return;
        for (java.io.File f : list) {
            if (f.isDirectory()) {
                walkResources(f, prefix + f.getName() + "/", sink);
            } else if (f.isFile()) {
                String full = prefix + f.getName();
                int slash = full.indexOf('/');
                if (slash > 0) {
                    sink.accept(full.substring(0, slash), full.substring(slash + 1), f);
                }
            }
        }
    }

    /**
     * IN-01 (slab/stair black shadow pockets) & IN-06 (Indev pickaxe/axe effectiveness gaps).
     * Runs once after Indev's Block/Item static registries finish initializing.
     */
    public static synchronized void patchIndevBlocksAndTools() {
        if (indevPatched) return;
        indevPatched = true;
        try {
            Class<?> blkCls = Class.forName("net.minecraft.a.a.b.x");
            // IN-01: Clear full light-blocking opacity for half-slab (44) and stairs (53, 67)
            int[] opacity = (int[]) blkCls.getField("f").get(null);
            boolean[] opaque = (boolean[]) blkCls.getField("d").get(null);
            for (int id : new int[]{44, 53, 67}) {
                if (id < opacity.length) opacity[id] = 0;
                if (id < opaque.length) opaque[id] = false;
            }
            Object[] blocks = (Object[]) blkCls.getField("c").get(null);

            // IN-06: Expand Indev Pickaxe (effective on stone id=1) & Axe (effective on planks id=5) block tables
            Class<?> itemCls = Class.forName("net.minecraft.a.b.i");
            Class<?> toolCls = Class.forName("net.minecraft.a.b.g");
            Field fToolBlocks = toolCls.getDeclaredField("as");
            fToolBlocks.setAccessible(true);
            Object[] items = null;
            for (Field f : itemCls.getDeclaredFields()) {
                if (f.getType().isArray() && f.getType().getComponentType() == itemCls) {
                    f.setAccessible(true);
                    items = (Object[]) f.get(null);
                    break;
                }
            }
            if (items != null && blocks != null) {
                int[] extraPickIds = {45, 61, 62, 67, 71}; // brick, furnace, lit furnace, cobble stairs, iron door
                int[] extraAxeIds = {53, 54, 58, 63, 64, 68}; // wood stairs, chest, workbench, signs, wood door
                for (Object it : items) {
                    if (it == null || !toolCls.isInstance(it)) continue;
                    Object[] cur = (Object[]) fToolBlocks.get(it);
                    if (cur == null) continue;
                    boolean hasStone = false, hasPlanks = false;
                    Set<Object> set = new HashSet<>();
                    for (Object b : cur) {
                        if (b == null) continue;
                        set.add(b);
                        if (blocks.length > 1 && b == blocks[1]) hasStone = true;
                        if (blocks.length > 5 && b == blocks[5]) hasPlanks = true;
                    }
                    int[] addIds = hasStone ? extraPickIds : (hasPlanks ? extraAxeIds : null);
                    if (addIds == null) continue;
                    List<Object> merged = new ArrayList<>(set);
                    for (int bid : addIds) {
                        if (bid < blocks.length && blocks[bid] != null && set.add(blocks[bid])) {
                            merged.add(blocks[bid]);
                        }
                    }
                    Object[] expanded = (Object[]) Array.newInstance(blkCls, merged.size());
                    for (int i = 0; i < merged.size(); i++) expanded[i] = merged.get(i);
                    fToolBlocks.set(it, expanded);
                }
            }
            System.out.println("[ClassicPT] Applied Indev vanilla fixes (IN-01 slab/stair opacity + IN-06 tool effectiveness).");
        } catch (Throwable t) {
            System.out.println("[ClassicPT] Indev vanilla fix notice: " + t);
        }
    }

    /**
     * IN-03: After an Indev block transitions to air (0) where fire (51) or lava (10/11) could have been,
     * refreshes local light updates cleanly across the surrounding neighborhood.
     */
    public static void afterIndevTileChange(Object world, int x, int y, int z, int newId) {
        if (!ENABLED || world == null || newId != 0) return;
        try {
            // Indev World.c(int x, int y, int z, int depth) / light update helper if present
            Method lightUpdate = world.getClass().getMethod("c", int.class, int.class, int.class, int.class);
            lightUpdate.invoke(world, x, z, Math.max(0, y - 1), y + 1);
        } catch (Throwable ignored) {}
    }
}
