package com.mrmcclean.classicpt.bots;

import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.FurnaceBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.entity.mob.player.PlayerEntity;
import net.minecraft.entity.mob.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Mouse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The modern inventory controls in Indev's own screens (IndevInv, InvControls). Armed by the file
 * .minecraft/inventorycontrols-test/run (removed when it starts); report in inventorycontrols-test/report.txt, then
 * the game closes. Keys and mouse buttons are held the way LWJGL reads them; clicks go through the screen's own click.
 */
public final class IndevInvTest {
    private IndevInvTest() {}

    public static boolean ON;
    private static int step, frames, wait, passed, failed;
    private static boolean generated;
    private static final List<String> lines = new ArrayList<>();
    static final int LOG = 17, PLANKS = 5, COBBLE = 4, IRON_ORE = 15, COAL = 263, HELMET = 306;

    static void init(Minecraft mc) {
        File run = new File("inventorycontrols-test", "run");
        if (!run.isFile() || !run.delete()) return;
        ON = true;
        Bots.log("inventory controls test armed (Indev)");
    }

    private static void check(boolean ok, String s) {
        if (ok) passed++; else failed++;
        lines.add((ok ? "PASS " : "FAIL ") + s);
        Bots.log("INVTEST " + (ok ? "PASS " : "FAIL ") + s);
    }

    private static void hold(Class<?> c, String field, int i, boolean down) {
        try { java.lang.reflect.Field f = c.getDeclaredField(field); f.setAccessible(true); ((ByteBuffer) f.get(null)).put(i, (byte) (down ? 1 : 0)); }
        catch (Throwable t) { check(false, "couldn't hold " + field + " " + i + ": " + t); }
    }
    private static void key(int code, boolean down) { hold(org.lwjgl.input.Keyboard.class, "keyDownBuffer", code, down); }

    private static Object screen(String cls, Object... args) throws Exception {
        for (java.lang.reflect.Constructor<?> c : Class.forName(cls, true, Minecraft.class.getClassLoader()).getConstructors())
            if (c.getParameterCount() == args.length) return c.newInstance(args);
        throw new IllegalStateException("no constructor for " + cls);
    }

    private static IndevInv menu(Minecraft mc) { return IndevInv.of(mc.screen); }

    private static Object find(IndevInv m, java.util.function.Predicate<Object> p) { for (Object s : m.slots()) if (p.test(s)) return s; return null; }

    private static int count(IndevInv m, int id) {
        int n = 0;
        for (int i = 0; i < 36; i++) { ItemStack s = m.playerItem(i); if (s != null && s.id == id) n += s.size; }
        if (m.cursor() != null && m.cursor().id == id) n += m.cursor().size;
        return n;
    }
    private static int count(Inventory inv, int id) {
        int n = 0;
        for (int i = 0; i < inv.getSize(); i++) { ItemStack s = inv.getItem(i); if (s != null && s.id == id) n += s.size; }
        return n;
    }

    private static void clear(PlayerInventory inv) { for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, null); }

    private static Object placed(Minecraft mc, PlayerEntity p, int id) {
        int x = (int) Math.floor(p.x) + (id == 54 ? 2 : -2), y = (int) Math.floor(p.y) + 6, z = (int) Math.floor(p.z);
        mc.world.setBlock(x, y, z, id);
        return mc.world.getBlockEntity(x, y, z);
    }

    private static void craftCheck(Minecraft mc, int keyCode, String how, int wantPlanks, int wantLeft) {
        IndevInv m = menu(mc);
        if (m == null) { check(false, how + ": the crafting table's screen isn't open (" + mc.screen + ")"); return; }
        Object grid = find(m, m::isGrid), result = find(m, m::isResult);
        if (grid == null || result == null) { check(false, how + ": no grid or result slot"); return; }
        m.set(grid, new ItemStack(LOG, 20, 0));
        if (m.get(result) == null) { check(false, how + ": no planks in the result for the logs"); m.set(grid, null); return; }
        if (keyCode > 0) key(keyCode, true);
        try { m.vanillaClick(result, 0); } finally { if (keyCode > 0) key(keyCode, false); }
        int planks = count(m, PLANKS), left = m.get(grid) == null ? 0 : m.get(grid).size;
        check(planks == wantPlanks && left == wantLeft, how + ": " + planks + " planks made (want " + wantPlanks + "), " + left + " logs left in the grid (want " + wantLeft + ")");
        m.set(grid, null);
        m.setCursor(null);
        clear(mc.player.inventory);
    }

    private static ChestBlockEntity chest;
    private static FurnaceBlockEntity furnace;

    static void frame(Minecraft mc) {
        if (!ON) return;
        frames++;
        if (Mouse.isCreated() && Mouse.isGrabbed()) Mouse.setGrabbed(false);
        if (mc.world == null) {
            if (mc.screen != null && frames > 100) mc.openScreen(null);
            if (frames > 100 && !generated) { generated = true; try { mc.getClass().getMethod("a", int.class, int.class, int.class, int.class).invoke(mc, 0, 0, 0, 0); mc.openScreen(null); } catch (Exception e) { check(false, "a level: " + e); finish(); } }
            return;
        }
        PlayerEntity p = mc.player;
        if (p == null) return;
        p.health = 20;
        if (mc.screen != null && menu(mc) == null) mc.openScreen(null); // the pause menu (behind other windows)
        wait++;
        PlayerInventory inv = p.inventory;
        try {
            switch (step) {
                case 0: { if (wait > 120) { clear(inv); mc.openScreen((Screen) screen("net.minecraft.client.c.a.b", inv)); next(); } } break;
                case 1: { if (wait > 5) { craftCheck(mc, 42, "shift-click on the crafting result", 80, 0); next(); } } break;
                case 2: { if (wait > 5) { craftCheck(mc, 29, "ctrl-click on the crafting result", 64, 4); next(); } } break;
                case 3: { if (wait > 5) { InvControls.enabled = false; craftCheck(mc, 42, "switched off (enabled=false): shift-click is a plain click", 4, 19); InvControls.enabled = true; mc.openScreen(null); next(); } } break;
                case 4: { if (wait > 5) { clear(inv); inv.setItem(4, new ItemStack(LOG, 20, 0)); chest = (ChestBlockEntity) placed(mc, p, 54); mc.openScreen((Screen) screen("net.minecraft.client.c.a.i", inv, chest)); next(); } } break;
                case 5: {
                    if (wait < 6) return;
                    IndevInv m = menu(mc);
                    Object hot = find(m, s -> m.playerIndex(s) == 4);
                    key(42, true); try { m.vanillaClick(hot, 0); } finally { key(42, false); }
                    check(count((Inventory) chest, LOG) == 20 && count(m, LOG) == 0, "shift-click puts 20 logs into a chest (" + count((Inventory) chest, LOG) + " in, " + count(m, LOG) + " left)");
                    Object in = find(m, s -> m.playerIndex(s) < 0 && m.get(s) != null);
                    if (in != null) { key(42, true); try { m.vanillaClick(in, 0); } finally { key(42, false); } }
                    check(count((Inventory) chest, LOG) == 0 && count(m, LOG) == 20, "and shift-click takes them back out (" + count(m, LOG) + " with you)");
                    mc.openScreen(null); next();
                } break;
                case 6: { if (wait > 5) { clear(inv); inv.setItem(3, new ItemStack(IRON_ORE, 20, 0)); inv.setItem(5, new ItemStack(COAL, 10, 0)); furnace = (FurnaceBlockEntity) placed(mc, p, 61); mc.openScreen((Screen) screen("net.minecraft.client.c.a.c", inv, furnace)); next(); } } break;
                case 7: {
                    if (wait < 6) return;
                    IndevInv m = menu(mc);
                    for (int id : new int[]{3, 5}) { Object s = find(m, q -> m.playerIndex(q) == id); key(42, true); try { m.vanillaClick(s, 0); } finally { key(42, false); } }
                    Inventory f = (Inventory) furnace;
                    ItemStack a = f.getItem(0), b = f.getItem(1);
                    check(a != null && a.id == IRON_ORE && a.size == 20 && b != null && b.id == COAL && b.size == 10,
                            "shift-click into a furnace: iron ore to be smelted (" + (a == null ? "none" : a.id + " x" + a.size) + "), coal as fuel (" + (b == null ? "none" : b.id + " x" + b.size) + ")");
                    mc.openScreen(null); next();
                } break;
                case 8: {
                    if (wait < 6) return;
                    clear(inv);
                    inv.setItem(2, new ItemStack(COBBLE, 30, 0)); inv.setItem(20, new ItemStack(COBBLE, 5, 0)); inv.setItem(6, new ItemStack(HELMET, 1, 0));
                    mc.openScreen((Screen) screen("net.minecraft.client.c.a.f", inv));
                    next();
                } break;
                case 9: {
                    if (wait < 6) return;
                    IndevInv m = menu(mc);
                    key(42, true);
                    try { m.vanillaClick(find(m, s -> m.playerIndex(s) == 2), 0); m.vanillaClick(find(m, s -> m.playerIndex(s) == 6), 0); }
                    finally { key(42, false); }
                    int main = 0; for (int i = 9; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && s.id == COBBLE) main += s.size; }
                    check(inv.getItem(2) == null && main == 35, "shift-click moves a hotbar stack into the rest of your inventory (" + main + " cobblestone there)");
                    boolean worn = false; for (int i = 36; i < inv.getSize(); i++) { ItemStack s = inv.getItem(i); if (s != null && s.id == HELMET) worn = true; }
                    check(worn && inv.getItem(6) == null, "shift-click puts a helmet on");
                    Object five = find(m, s -> m.playerIndex(s) >= 9 && m.playerIndex(s) < 36 && m.get(s) != null && m.get(s).id == COBBLE);
                    int[] at = m.slotPos(five);
                    InvControls.keyDown(m, 2, at[0], at[1]);
                    check(inv.getItem(0) != null && inv.getItem(0).id == COBBLE, "key 1 over a stack moves it to the first hotbar slot");
                    next();
                } break;
                case 10: {
                    if (wait < 4) return;
                    IndevInv m = menu(mc);
                    clear(inv);
                    List<Object> three = new ArrayList<>();
                    for (Object s : m.slots()) if (m.playerIndex(s) >= 9 && m.playerIndex(s) < 12) three.add(s);
                    m.setCursor(new ItemStack(COBBLE, 30, 0));
                    hold(Mouse.class, "buttons", 0, true);
                    m.vanillaClick(three.get(0), 0);
                    for (Object s : three) { int[] at = m.slotPos(s); InvControls.mouseAt(m, at[0], at[1]); }
                    hold(Mouse.class, "buttons", 0, false);
                    int[] end = m.slotPos(three.get(2));
                    InvControls.mouseUp(m, end[0], end[1], 0);
                    String got = sz(m.get(three.get(0))) + "/" + sz(m.get(three.get(1))) + "/" + sz(m.get(three.get(2)));
                    check(m.cursor() == null && got.equals("10/10/10"), "left-click + drag spreads 30 cobblestone over 3 slots (" + got + ")");
                    m.vanillaClick(three.get(0), 0);
                    m.vanillaClick(three.get(0), 0);
                    int inHand = m.cursor() == null ? 0 : m.cursor().size;
                    check(inHand == 30, "double-click gathers them back into your hand (" + inHand + ")");
                    m.setCursor(null);
                    mc.openScreen(null);
                    next();
                } break;
                case 11: {
                    // Pack 4 Indev Island Survival + finite-map bounds + BotRoster checks
                    String prevRoster = BotConfig.rosterFile;
                    try {
                        check(IslandSurvival.SCENARIOS.size() == 6 && IslandSurvival.findScenario("castaway") != null,
                                "Indev Island Survival has 6 scenarios (castaway, paradise, sky, woods, hell, flat)");
                        check(Names.inBounds(mc.world, mc.world.sizeX / 2, mc.world.sizeZ / 2)
                                && !Names.inBounds(mc.world, 2, 2)
                                && !Names.inBounds(mc.world, mc.world.sizeX - 2, mc.world.sizeZ - 2),
                                "Indev finite-map bounds protect island borders (" + mc.world.sizeX + "x" + mc.world.sizeZ + ")");

                        // Goal check: Crafting Table ticks off and resets cleanly per scenario
                        clear(inv);
                        inv.setItem(0, new ItemStack(58, 1, 0));
                        IslandSurvival.checkGoals(mc.world, p);
                        check(IslandSurvival.reachedGoals().contains("table"),
                                "Indev Island Survival goals: Crafting Table ticks off");
                        IslandSurvival.resetGoals();
                        check(!IslandSurvival.reachedGoals().contains("table"),
                                "Indev Island Survival goals: /goals reset clears current scenario");
                        mc.openScreen(new ScenarioScreen());
                        mc.openScreen(null);
                        check(true, "Indev ScenarioScreen opens and closes cleanly");
                        clear(inv);

                        // Cross-era BotRoster export/import round-trip in Indev
                        File tmpRoster = File.createTempFile("indev-tta-roster-", ".properties");
                        tmpRoster.delete();
                        BotConfig.rosterFile = tmpRoster.getAbsolutePath();
                        BotEntity b = Bots.factory.apply(mc.world);
                        b.setBotName("IslandScout");
                        b.owner = p.name;
                        b.setPositionAndAngles(p.x + 2, p.y, p.z, 0, 0);
                        b.inv[0] = new ItemStack(278, 1, 0); // diamond pickaxe
                        mc.world.addEntity(b);
                        String exp = BotRoster.exportBots(mc.world, p, "IslandScout");
                        b.remove();
                        String imp = BotRoster.importBots(mc.world, p, "IslandScout");
                        BotEntity restored = null;
                        for (BotEntity x : Bots.bots(mc.world))
                            if ("IslandScout".equals(x.botName())) restored = x;
                        check(exp.startsWith("Exported 1 bot") && imp.startsWith("Imported 1 bot")
                                && restored != null && restored.inv[0] != null && restored.inv[0].id == 278,
                                "Indev BotRoster export/import preserves name and diamond pickaxe keepsake");
                        if (restored != null) restored.remove();
                        tmpRoster.delete();
                    } finally {
                        BotConfig.rosterFile = prevRoster;
                    }
                    next();
                } break;
                case 12: finish(); break;
                default: break;
            }
        } catch (Throwable t) {
            check(false, "step " + step + " threw " + t);
            Bots.log("INVTEST trace: " + java.util.Arrays.toString(t.getStackTrace()).substring(0, 600));
            next();
        }
    }

    private static String sz(ItemStack s) { return s == null ? "-" : "" + s.size; }
    private static void next() { step++; wait = 0; }

    private static void finish() {
        ON = false;
        lines.add(0, "Inventory controls test (Indev): " + passed + " passed, " + failed + " failed");
        File dir = new File("inventorycontrols-test");
        dir.mkdirs();
        try (PrintWriter pw = new PrintWriter(new FileOutputStream(new File(dir, "report.txt")))) { for (String l : lines) pw.println(l); } catch (Exception ignored) {}
        Bots.log("INVTEST Done: " + passed + " passed, " + failed + " failed");
        System.exit(0);
    }
}
