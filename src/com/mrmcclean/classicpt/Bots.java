package com.mrmcclean.classicpt;

import java.lang.reflect.Method;

/**
 * The way to Classic Bots (Alpha PT's bots, compiled per game against its own classes; see bots/ and build.ps1). Classic
 * PT itself is built without the game's classes, so the bots' entry class is found by name in the game's class loader.
 */
final class Bots {
    private Bots() {}

    private static Method frame, entity, chat;
    private static boolean tried;

    private static boolean load(ClassLoader cl, boolean indev) {
        if (tried) return frame != null;
        tried = true;
        try {
            Class<?> c = Class.forName("com.mrmcclean.classicpt.bots." + (indev ? "indev" : "classic") + ".Entry", true, cl);
            frame = c.getMethod("frame", Object.class);
            entity = c.getMethod("entity", Object.class, String.class);
            try { chat = c.getMethod("chat", String.class); } catch (NoSuchMethodException ignored) {}
            return true;
        } catch (Throwable t) {
            Hooks.botsError(t);
            return false;
        }
    }

    static void frame(Game g) throws Exception {
        if (load(g.mc.getClass().getClassLoader(), g.indev)) frame.invoke(null, g.mc);
    }

    static boolean chat(Game g, String s) {
        try {
            if (g != null && load(g.mc.getClass().getClassLoader(), g.indev) && chat != null) {
                chat.invoke(null, s);
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static Object entity(Object level, String id) throws Exception {
        if (!tried) load(level.getClass().getClassLoader(), level.getClass().getName().startsWith("net.minecraft.a."));
        return entity == null ? null : entity.invoke(null, level, id);
    }
}
