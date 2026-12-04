package com.mrmcclean.classicpt.bots;

import net.minecraft.client.Minecraft;
import org.lwjgl.input.Keyboard;

/**
 * Where Classic PT's hooks come in (by reflection: Classic PT itself is built without the game's classes). Classic has
 * no mod loader and its chat box is for servers only, so this is the Fabric mixins' job for Alpha:
 *  - frame(mc): every frame. Bots on, the T key (or /) opens the bots' chat box, their lines go to the HUD's chat, the
 *    bot test.
 *  - entity(level, id): nothing on Classic (a level is saved with Java serialization, which knows the bot's class).
 */
public final class Entry {
    private Entry() {}

    private static boolean started, tWas, slashWas, kWas;

    public static void frame(Object o) {
        Minecraft mc = (Minecraft) o;
        if (!started) {
            started = true;
            Bots.init();
            BotsClient.chat = ChatLines::add; // drawn by ChatLines (wrapped to the screen, above a tall chat box), not Classic's own chat
            BotTest.init(mc);
        }
        BotTest.frame(mc);
        if (mc.world != null && mc.player != null) ChapterGoals.tick(mc.world, mc.player);
        boolean t = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_T),
                slash = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_SLASH),
                k = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_K);
        if (mc.world != null && mc.player != null && mc.screen == null && !BotTest.ON) {
            if (t && !tWas) mc.openScreen(new ChatScreen(""));
            else if (slash && !slashWas) mc.openScreen(new ChatScreen("/"));
            else if (k && !kWas) { ChapterGoals.check(mc.world, mc.player); ChapterGoals.showGoals(mc.player); }
        }
        tWas = t; slashWas = slash; kWas = k;
        VoiceChat.tick(mc.world != null && mc.screen == null, mc.player, new java.io.File(".")); // optional voice chat (the game runs in .minecraft)
        if (mc.world != null && mc.screen == null) BotList.nametags(mc); // names over the bots (nametags=true by default)
        if (mc.world != null && mc.screen == null && Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_TAB)) BotList.draw(mc); // hold Tab: the bots
        ChatLines.draw(mc);
    }

    public static Object entity(Object level, String id) { return null; }

    public static void chat(String s) { ChatLines.add(s); }

    /** What the player typed (the chat box's Enter). */
    static void said(Minecraft mc, String msg) {
        if (msg.trim().isEmpty() || mc.player == null) return;
        if (tryPresetCommand(msg)) return;
        net.minecraft.entity.mob.player.PlayerEntity p = mc.player;
        if (ChapterGoals.handleCommand(mc.world, p, msg)) return;
        if (!msg.trim().toLowerCase(java.util.Locale.ROOT).startsWith("/bot")) Bots.broadcast(Names.world(p), "<" + p.name + "> " + msg);
        Bots.chat(p, msg);
    }

    private static boolean tryPresetCommand(String msg) {
        if (!msg.trim().toLowerCase(java.util.Locale.ROOT).startsWith("/preset")) return false;
        try {
            Class<?> h = Class.forName("com.mrmcclean.classicpt.Hooks", false, Entry.class.getClassLoader());
            return Boolean.TRUE.equals(h.getMethod("presetCommand", String.class).invoke(null, msg));
        } catch (Throwable t) { return false; }
    }
}
