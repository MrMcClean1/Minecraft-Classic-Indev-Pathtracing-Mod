package com.mrmcclean.classicpt;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * The two games, read through reflection (their class and field names are the obfuscated ones of each jar,
 * found with javap; see the README). Everything the tracer needs: the level's block array and size, the
 * player's eye and view, the window size, each tile's six face textures, and the call that makes a new level.
 *
 *              Classic 0.30 (c0.30-s-1858)          Indev 20100223
 * Minecraft    com.mojang.minecraft.l               net.minecraft.client.d (the hooked renderer's field b)
 * level        field d: Level (named fields)        field d: net.minecraft.a.a.g, a = x size, b = z size, c = y
 * player       field f, Entity x y z xo.. yRot xRot field f, entity fields h i j / e f g / n o / p q
 * window       fields b, c                          fields b, c
 * tiles        level.tile.a.b[], texture b(int)     net.minecraft.a.a.b.x.c[], texture a(int)
 * blocks       index (y * zSize + z) * xSize + x in both
 */
final class Game {
    final String name;
    final boolean indev;
    final Object mc;
    private final Field fLevel, fPlayer, fW, fH;
    private Field lvX, lvY, lvZ, lvBlocks, lvData, lvWater;
    private Field px, py, pz, pxo, pyo, pzo, pyaw, ppitch, pyawO, ppitchO;
    private Object level;

    private Game(Object mc, boolean indev) throws Exception {
        this.mc = mc;
        this.indev = indev;
        this.name = indev ? "Indev 20100223" : "Classic 0.30 survival";
        Class<?> c = mc.getClass();
        fLevel = field(c, "d");
        fPlayer = field(c, "f");
        fW = field(c, "b");
        fH = field(c, "c");
    }

    /** The game for the hooked object (Classic: Minecraft itself; Indev: the frame renderer, whose b is Minecraft). */
    static Game of(Object owner) {
        try {
            String n = owner.getClass().getName();
            if (n.equals("com.mojang.minecraft.l")) return new Game(owner, false);
            if (n.equals("net.minecraft.client.a.e")) return new Game(field(owner.getClass(), "b").get(owner), true);
        } catch (Exception e) {
            Hooks.log("not a supported game: " + e);
        }
        return null;
    }

    static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }

    int width() { try { return fW.getInt(mc); } catch (Exception e) { return 854; } }
    int height() { try { return fH.getInt(mc); } catch (Exception e) { return 480; } }

    /** The level now, or null (title screen, generating). Reads its fields again when it changes. */
    Object level() {
        try {
            Object l = fLevel.get(mc);
            if (l != level && l != null) {
                Class<?> c = l.getClass();
                if (indev) { lvX = field(c, "a"); lvZ = field(c, "b"); lvY = field(c, "c"); lvBlocks = field(c, "d"); lvData = field(c, "e"); lvWater = null; }
                else { lvX = field(c, "width"); lvZ = field(c, "height"); lvY = field(c, "depth"); lvBlocks = field(c, "blocks"); lvData = null; lvWater = field(c, "waterLevel"); }
            }
            level = l;
            return l;
        } catch (Exception e) {
            return null;
        }
    }

    int sizeX() { try { return lvX.getInt(level); } catch (Exception e) { return 0; } }
    int sizeY() { try { return lvY.getInt(level); } catch (Exception e) { return 0; } }
    int sizeZ() { try { return lvZ.getInt(level); } catch (Exception e) { return 0; } }
    byte[] blocks() { try { return (byte[]) lvBlocks.get(level); } catch (Exception e) { return null; } }
    /** Indev's block data array (upper 4 bits are block metadata, e.g. wall torch facing); null on Classic. */
    byte[] data() { try { return lvData == null ? null : (byte[]) lvData.get(level); } catch (Exception e) { return null; } }
    // the level's mobs (bots and you among them), for the tracer's shadows: their list and collision boxes
    //   Classic: level.blockMap.all, entity.bb (x0 y0 z0 x1 y1 z1), entity.removed
    //   Indev:   level.r.e,          entity.r  (a b c d e f),       entity.u
    private Field enMap, enList, enBox, enRemoved;
    private Field[] boxCorner;
    private boolean enBroken;

    /** Up to max collision boxes of the level's live entities, nearest to (cx, cy, cz) first: 8 floats each, min x y z at 0, max x y z at 4. */
    int entityBoxes(float[] out, int max, float cx, float cy, float cz) {
        if (enBroken || level == null) return 0;
        try {
            if (enMap == null) enMap = field(level.getClass(), indev ? "r" : "blockMap");
            Object map = enMap.get(level);
            if (map == null) return 0;
            if (enList == null) enList = field(map.getClass(), indev ? "e" : "all");
            java.util.List<?> all = (java.util.List<?>) enList.get(map);
            if (all == null || all.isEmpty()) return 0;
            java.util.List<float[]> found = new java.util.ArrayList<float[]>();
            Object me = fPlayer.get(mc);
            float[] eye = view(0f);
            if (eye != null) { // you: your own box from where your eyes are (the game's may lag behind a move)
                float[] q = {eye[0] - 0.3f, eye[1] - 1.62f, eye[2] - 0.3f, eye[0] + 0.3f, eye[1] + 0.18f, eye[2] + 0.3f, 0f};
                found.add(q);
            }
            for (Object e : all.toArray()) {
                if (e == null || e == me) continue;
                if (enBox == null) { enBox = field(e.getClass(), indev ? "r" : "bb"); enRemoved = field(e.getClass(), indev ? "u" : "removed"); }
                if (enRemoved.getBoolean(e)) continue;
                Object b = enBox.get(e);
                if (b == null) continue;
                if (boxCorner == null) {
                    String[] n = indev ? new String[]{"a", "b", "c", "d", "e", "f"} : new String[]{"x0", "y0", "z0", "x1", "y1", "z1"};
                    boxCorner = new Field[6];
                    for (int i = 0; i < 6; i++) boxCorner[i] = field(b.getClass(), n[i]);
                }
                float[] q = new float[7];
                for (int i = 0; i < 6; i++) q[i] = boxCorner[i].getFloat(b);
                if (q[3] - q[0] > 4 || q[4] - q[1] > 6 || q[3] < q[0]) continue; // not a mob's box
                float dx = (q[0] + q[3]) / 2 - cx, dy = (q[1] + q[4]) / 2 - cy, dz = (q[2] + q[5]) / 2 - cz;
                q[6] = dx * dx + dy * dy + dz * dz;
                if (q[6] < 24 * 24) found.add(q); // further away their shadows are too small to see
            }
            java.util.Collections.sort(found, new java.util.Comparator<float[]>() { public int compare(float[] a, float[] b) { return Float.compare(a[6], b[6]); } });
            int n = Math.min(max, found.size());
            for (int i = 0; i < n; i++) { System.arraycopy(found.get(i), 0, out, i * 8, 3); System.arraycopy(found.get(i), 3, out, i * 8 + 4, 3); } // min, max as two vec4s
            return n;
        } catch (Throwable t) {
            enBroken = true;
            Hooks.log("mob shadows off: the level's entities weren't found (" + t + ")");
            return 0;
        }
    }

    /** Classic's water level around the map; Indev keeps it elsewhere, so -1 (the tracer looks at the map's edge). */
    int waterLevel() { try { return lvWater == null ? -1 : lvWater.getInt(level); } catch (Exception e) { return -1; } }

    /** The sky's colour: Classic's level says; Indev computes it from the level's theme and time of day. */
    int skyColor() { return skyColor(0f); }

    int skyColor(float partial) {
        try {
            if (indev) {
                Object vec = level.getClass().getMethod("b", float.class).invoke(level, partial);
                return packRgb(vec);
            }
            return field(level.getClass(), "skyColor").getInt(level);
        } catch (Exception e) {
            try { return indev ? field(level.getClass(), "v").getInt(level) : 0x99CCFF; } catch (Exception ignored) { return 0x99CCFF; }
        }
    }

    /** The clouds' colour: Classic's level says; Indev scales its cloud colour by time of day. */
    int cloudColor() { return cloudColor(0f); }

    int cloudColor(float partial) {
        try {
            if (indev) {
                Object vec = level.getClass().getMethod("e", float.class).invoke(level, partial);
                return packRgb(vec);
            }
            return field(level.getClass(), "cloudColor").getInt(level);
        } catch (Exception e) {
            try { return indev ? field(level.getClass(), "x").getInt(level) : 0xFFFFFF; } catch (Exception ignored) { return 0xFFFFFF; }
        }
    }

    /** Indev celestial angle in turns (0 = noon, 0.25 = sunset, 0.5 = midnight, 0.75 = sunrise); Classic has no cycle. */
    float celestialAngle(float partial) {
        if (!indev || level == null) return 0f;
        try { return ((Float) level.getClass().getMethod("c", float.class).invoke(level, partial)).floatValue(); } catch (Exception e) { return 0f; }
    }

    /** Indev: true while F5 third-person camera is active (options field v). Classic has no third-person mode. */
    private Field fOpts, fThirdPerson;
    boolean thirdPerson() {
        if (!indev) return false;
        try {
            if (fOpts == null) fOpts = field(mc.getClass(), "w");
            Object opts = fOpts.get(mc);
            if (opts == null) return false;
            if (fThirdPerson == null) fThirdPerson = field(opts.getClass(), "v");
            return fThirdPerson.getBoolean(opts);
        } catch (Exception e) {
            return false;
        }
    }

    private static int packRgb(Object vec) throws Exception {
        Class<?> c = vec.getClass();
        int r = Math.max(0, Math.min(255, Math.round(field(c, "a").getFloat(vec) * 255f)));
        int g = Math.max(0, Math.min(255, Math.round(field(c, "b").getFloat(vec) * 255f)));
        int b = Math.max(0, Math.min(255, Math.round(field(c, "c").getFloat(vec) * 255f)));
        return (r << 16) | (g << 8) | b;
    }

    Object player() {
        try {
            Object p = fPlayer.get(mc);
            if (p != null && px == null) {
                Class<?> c = p.getClass();
                if (indev) {
                    px = field(c, "h"); py = field(c, "i"); pz = field(c, "j");
                    pxo = field(c, "e"); pyo = field(c, "f"); pzo = field(c, "g");
                    pyaw = field(c, "n"); ppitch = field(c, "o"); pyawO = field(c, "p"); ppitchO = field(c, "q");
                } else {
                    px = field(c, "x"); py = field(c, "y"); pz = field(c, "z");
                    pxo = field(c, "xo"); pyo = field(c, "yo"); pzo = field(c, "zo");
                    pyaw = field(c, "yRot"); ppitch = field(c, "xRot"); pyawO = field(c, "yRotO"); ppitchO = field(c, "xRotO");
                }
            }
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /** Eye position and view angles at this frame's partial tick: x, y, z, yaw, pitch (degrees). */
    float[] view(float a) {
        Object p = player();
        if (p == null) return null;
        try {
            // Indev's camera turns by yaw + 180 (glRotatef(yaw + 180, 0, 1, 0) in its renderer, as Alpha does); Classic's doesn't
            return new float[]{
                    lerp(pxo.getFloat(p), px.getFloat(p), a), lerp(pyo.getFloat(p), py.getFloat(p), a), lerp(pzo.getFloat(p), pz.getFloat(p), a),
                    lerp(pyawO.getFloat(p), pyaw.getFloat(p), a) + (indev ? 180f : 0f), lerp(ppitchO.getFloat(p), ppitch.getFloat(p), a)};
        } catch (Exception e) {
            return null;
        }
    }

    /** Moves the player properly (its collision box too): Classic's setPos, Indev's b(float, float, float). y is the eye. */
    void setPos(float x, float y, float z) {
        Object p = player();
        try {
            Method m = null;
            for (Class<?> k = p.getClass(); k != null && m == null; k = k.getSuperclass())
                try { m = k.getDeclaredMethod(indev ? "b" : "setPos", float.class, float.class, float.class); } catch (NoSuchMethodException ignored) {}
            m.setAccessible(true);
            m.invoke(p, x, y, z);
            pxo.setFloat(p, x); pyo.setFloat(p, y); pzo.setFloat(p, z);
        } catch (Exception e) {
            Hooks.log("could not move the player: " + e);
        }
    }

    /** The game's own level reader and writer (the same classes the game's Load/Save use). */
    Object loadLevel(java.io.File f) throws Exception {
        ClassLoader cl = mc.getClass().getClassLoader();
        java.io.InputStream in = new java.io.FileInputStream(f);
        try {
            if (indev) {
                Class<?> io = Class.forName("net.minecraft.client.f", true, cl);
                Object loader = io.getConstructors()[0].newInstance(mc, null);
                return io.getSuperclass().getMethod("a", java.io.InputStream.class).invoke(loader, in);
            }
            Class<?> io = Class.forName("com.mojang.minecraft.level.a", true, cl);
            Object loader = io.getConstructor(Class.forName("com.mojang.minecraft.i", true, cl)).newInstance((Object) null);
            return io.getMethod("a", java.io.InputStream.class).invoke(loader, in);
        } finally {
            in.close();
        }
    }

    void saveLevel(java.io.File f) throws Exception {
        ClassLoader cl = mc.getClass().getClassLoader();
        java.io.OutputStream o = new java.io.BufferedOutputStream(new java.io.FileOutputStream(f));
        try {
            if (indev) {
                Class<?> io = Class.forName("net.minecraft.client.f", true, cl);
                Object writer = io.getConstructors()[0].newInstance(mc, null);
                io.getSuperclass().getMethod("a", level.getClass(), java.io.OutputStream.class).invoke(writer, level, o);
            } else {
                Class.forName("com.mojang.minecraft.level.a", true, cl).getMethod("a", level.getClass(), java.io.OutputStream.class).invoke(null, level, o);
            }
        } finally {
            o.close();
        }
    }

    /** Opens a level in the game (Minecraft's own setter for its level field). */
    void setLevel(Object lv) throws Exception {
        for (Method m : mc.getClass().getMethods())
            if (m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == fLevel.getType()) { m.invoke(mc, lv); return; }
        throw new NoSuchMethodException("set level");
    }

    private Field health, hurtTime;

    /** The player back to full health and no hurt camera roll (Classic's Mob.health/hurtTime, Indev's W/Y). */
    void keepAlive() {
        Object p = player();
        if (p == null) return;
        try {
            if (health == null) health = field(p.getClass(), indev ? "W" : "health");
            if (health.getInt(p) < 20) health.setInt(p, 20);
            if (hurtTime == null) hurtTime = field(p.getClass(), indev ? "Y" : "hurtTime");
            if (hurtTime.getInt(p) != 0) hurtTime.setInt(p, 0);
        } catch (Exception ignored) {
        }
    }

    void setView(float yaw, float pitch) {
        Object p = player();
        try {
            pyaw.setFloat(p, yaw); pyawO.setFloat(p, yaw);
            ppitch.setFloat(p, pitch); ppitchO.setFloat(p, pitch);
        } catch (Exception ignored) {
        }
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    /** Each tile id's six face textures (terrain.png tile numbers), -1 for no tile. */
    int[][] faces() {
        int[][] out = new int[256][];
        try {
            Class<?> base = Class.forName(indev ? "net.minecraft.a.a.b.x" : "com.mojang.minecraft.level.tile.a", false, mc.getClass().getClassLoader());
            Object[] tiles = (Object[]) field(base, indev ? "c" : "b").get(null);
            // the texture-by-face method is the (int) -> int one the grass tile overrides
            Method tex = null;
            for (Method m : tiles[2].getClass().getDeclaredMethods())
                if (m.getReturnType() == int.class && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == int.class) tex = m;
            Method b = null;
            for (Class<?> k = base; k != null && b == null; k = k.getSuperclass())
                try { b = k.getDeclaredMethod(tex.getName(), int.class); } catch (NoSuchMethodException ignored) {}
            b.setAccessible(true);
            for (int i = 1; i < tiles.length && i < 256; i++) {
                if (tiles[i] == null) continue;
                out[i] = new int[6];
                for (int f = 0; f < 6; f++) out[i][f] = (Integer) b.invoke(tiles[i], f);
            }
        } catch (Exception e) {
            Hooks.log("could not read the tiles' textures: " + e);
        }
        return out;
    }

    /** Places a block through the level's own setter (the test's block-change check). */
    boolean setTile(int x, int y, int z, int id) {
        try {
            if (indev) throw new UnsupportedOperationException(); // Indev's setter isn't named; write the array
            level.getClass().getMethod("setTile", int.class, int.class, int.class, int.class).invoke(level, x, y, z, id);
            return true;
        } catch (Exception e) {
            byte[] b = blocks();
            if (b == null) return false;
            b[(y * sizeZ() + z) * sizeX() + x] = (byte) id;
            return true;
        }
    }

    /** Indev's title screen: make a small level (as its menu's Generate does) and close the menu. */
    void generateLevel() {
        try {
            mc.getClass().getMethod("a", int.class, int.class, int.class, int.class).invoke(mc, 0, 0, 0, 0);
            closeScreen();
        } catch (Exception e) {
            Hooks.log("could not make a level: " + e);
        }
    }

    /** Indev: is the player holding a torch? (inventory = the player's field b: items a[], selected c; id in field c) */
    boolean holdingTorch() {
        if (!indev) return false; // Classic 0.30 has no torches
        try {
            Object p = player();
            Object inv = field(p.getClass(), "b").get(p);
            Object[] items = (Object[]) field(inv.getClass(), "a").get(inv);
            int sel = field(inv.getClass(), "c").getInt(inv);
            Object stack = sel >= 0 && sel < items.length ? items[sel] : null;
            return stack != null && field(stack.getClass(), "c").getInt(stack) == 50;
        } catch (Exception e) {
            return false;
        }
    }

    private Method chat;
    private Object hud;

    /** A line in the game's chat (the HUD's String method); the log only if there is none. */
    void message(String s) {
        try {
            if (chat == null) {
                hud = field(mc.getClass(), indev ? "t" : "w").get(mc);
                for (Method m : hud.getClass().getMethods())
                    if (m.getReturnType() == void.class && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == String.class) chat = m;
            }
            if (chat != null) chat.invoke(hud, s);
        } catch (Exception ignored) {
        }
    }

    /** No menu open (keys only act in the game itself). */
    boolean noScreen() {
        try { if (screen == null) screen = field(mc.getClass(), "o"); return screen.get(mc) == null; } catch (Exception e) { return true; }
    }

    private Method setScreen;
    private Field screen;

    /** The open-screen field o and its setter (the method that takes o's type); found once, whichever asks first. */
    private void findScreen() throws Exception {
        if (screen == null) screen = field(mc.getClass(), "o");
        if (setScreen == null)
            for (Method m : mc.getClass().getMethods())
                if (m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == screen.getType()) setScreen = m;
    }

    /** Closes whatever menu is open. */
    void closeScreen() {
        try {
            findScreen();
            if (setScreen != null && screen.get(mc) != null) setScreen.invoke(mc, (Object) null);
        } catch (Exception ignored) {
        }
    }

    /** Opens Classic PT's settings screen (gui/PtScreen, built for this game). False if it couldn't. */
    boolean openSettings() {
        try {
            findScreen();
            Class<?> c = Class.forName("com.mrmcclean.classicpt.gui." + (indev ? "indev" : "classic") + ".PtScreen", true, mc.getClass().getClassLoader());
            setScreen.invoke(mc, c.getConstructor().newInstance());
            return true;
        } catch (Throwable t) {
            Hooks.log("settings screen: " + t);
            return false;
        }
    }

    /** The open screen's class name, or null. */
    String screenName() {
        try { findScreen(); Object s = screen.get(mc); return s == null ? null : s.getClass().getName(); } catch (Exception e) { return null; }
    }
}
