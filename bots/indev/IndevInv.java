package com.mrmcclean.classicpt.bots;

import net.minecraft.block.entity.FurnaceBlockEntity;
import net.minecraft.entity.mob.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Indev's inventory screens for the modern inventory controls (InvControls, shared with Alpha PT). Indev keeps the
 * stack in your hand in the screen (not the player), and its screen and slot classes have no Alpha names, so they
 * are reached here by their own (obfuscated) names:
 *   screen net.minecraft.client.c.a.j: l the stack in hand, j the slots, a and i the background's width and height,
 *     a(III) its click; slot net.minecraft.client.c.a.g: a its index, b and c where it is, d its inventory,
 *     a(II) mouse over it, b(stack) put a stack in it, a(stack) may it hold that (its b() is its background picture, not a limit);
 *   the crafting result slot is net.minecraft.client.c.a.d, the crafting grid net.minecraft.client.c.a.a;
 *   the furnace's own static d(int) (what an item smelts into, -1 nothing) and a(stack) (how long it burns).
 * Tweak.Hook writes calls to click, render and key into the screen's own methods.
 */
public final class IndevInv implements InvControls.Menu {
    static final String SCREEN = "net.minecraft.client.c.a.j", SLOT = "net.minecraft.client.c.a.g", RESULT = "net.minecraft.client.c.a.d", GRID = "net.minecraft.client.c.a.a";

    private final Object screen;
    private IndevInv(Object screen) { this.screen = screen; }

    private static Class<?> screenClass, slotClass;
    private static Field cursorF, slotsF, bgW, bgH, widthF, heightF, idxF, xF, yF, invF;
    private static Method clickM, overM, setM, allowM, smeltM, fuelM;
    private static boolean ready, broken;

    private static boolean ready(Object screen) {
        if (ready) return true;
        if (broken) return false;
        try {
            ClassLoader cl = screen.getClass().getClassLoader();
            screenClass = Class.forName(SCREEN, false, cl);
            slotClass = Class.forName(SLOT, false, cl);
            cursorF = f(screenClass, "l"); slotsF = f(screenClass, "j"); bgW = f(screenClass, "a"); bgH = f(screenClass, "i");
            widthF = f(screenClass.getSuperclass(), "c"); heightF = f(screenClass.getSuperclass(), "d");
            idxF = f(slotClass, "a"); xF = f(slotClass, "b"); yF = f(slotClass, "c"); invF = f(slotClass, "d");
            clickM = m(screenClass, "a", int.class, int.class, int.class);
            overM = m(slotClass, "a", int.class, int.class);
            setM = m(slotClass, "b", ItemStack.class);
            allowM = m(slotClass, "a", ItemStack.class);
            smeltM = m(FurnaceBlockEntity.class, "d", int.class);
            fuelM = m(FurnaceBlockEntity.class, "a", ItemStack.class);
            ready = true;
        } catch (Throwable t) {
            broken = true;
            Bots.log("Inventory controls: Indev's screen isn't as expected, they're off: " + t);
        }
        return ready;
    }
    private static Field f(Class<?> c, String n) throws Exception { Field x = c.getDeclaredField(n); x.setAccessible(true); return x; }
    private static Method m(Class<?> c, String n, Class<?>... a) throws Exception { Method x = c.getDeclaredMethod(n, a); x.setAccessible(true); return x; }

    static IndevInv of(Object screen) { return screen != null && ready(screen) && screenClass.isInstance(screen) ? new IndevInv(screen) : null; }

    private static boolean on() { return InvControls.on(new java.io.File("config")); }

    // ------------------------------------------------------------------ the hooks (Tweak.Hook)

    private static int mx, my;

    /** The screen's click (true: handled, the game's own is skipped). */
    public static boolean click(Object screen, int x, int y, int button) {
        if (InvControls.busy() || !on()) return false;
        IndevInv m = of(screen);
        return m != null && InvControls.mouseDown(m, x, y, button);
    }

    /** Each frame: where the mouse is (a drag passes over slots; Indev tells no button release, so it's seen here). */
    public static void render(Object screen, int x, int y) {
        mx = x; my = y;
        if (!on()) return;
        IndevInv m = of(screen);
        if (m == null) return;
        InvControls.mouseAt(m, x, y);
        int b = InvControls.dragButton();
        boolean held;
        try { held = b >= 0 && org.lwjgl.input.Mouse.isButtonDown(b); } catch (Throwable t) { held = false; }
        if (b >= 0 && !held) InvControls.mouseUp(m, x, y, b);
    }

    /** A key in the screen (true: handled). */
    public static boolean key(Object screen, int code) {
        if (!on()) return false;
        IndevInv m = of(screen);
        return m != null && InvControls.keyDown(m, code, mx, my);
    }

    // ------------------------------------------------------------------ InvControls.Menu

    private Object get(Field f, Object o) { try { return f.get(o); } catch (Exception e) { throw new RuntimeException(e); } }
    private int getInt(Field f, Object o) { try { return f.getInt(o); } catch (Exception e) { throw new RuntimeException(e); } }
    private Object call(Method m, Object o, Object... a) { try { return m.invoke(o, a); } catch (Exception e) { throw new RuntimeException(e); } }

    @Override public List<?> slots() { return (List<?>) get(slotsF, screen); }
    @Override public Object slotAt(int x, int y) { for (Object s : slots()) if ((Boolean) call(overM, s, x, y)) return s; return null; }
    @Override public int[] slotPos(Object s) {
        return new int[]{(getInt(widthF, screen) - getInt(bgW, screen)) / 2 + getInt(xF, s) + 8, (getInt(heightF, screen) - getInt(bgH, screen)) / 2 + getInt(yF, s) + 8};
    }
    @Override public void vanillaClick(Object s, int button) { int[] at = slotPos(s); call(clickM, screen, at[0], at[1], button); }
    @Override public ItemStack cursor() { return (ItemStack) get(cursorF, screen); }
    @Override public void setCursor(ItemStack s) { try { cursorF.set(screen, s); } catch (Exception e) { throw new RuntimeException(e); } }
    private Inventory inv(Object s) { return (Inventory) get(invF, s); }
    @Override public ItemStack get(Object s) { return inv(s).getItem(getInt(idxF, s)); }
    @Override public void set(Object s, ItemStack st) { call(setM, s, st); }
    @Override public boolean allowed(Object s, ItemStack st) { return (Boolean) call(allowM, s, st); }
    @Override public int limit(Object s, ItemStack st) { return Math.min(maxSize(st), inv(s).getMaxStackSize()); }
    @Override public int maxSize(ItemStack st) { return st.getMaxSize(); }
    @Override public ItemStack copy(ItemStack st, int size) { return new ItemStack(st.id, size, st.metadata); }

    private PlayerInventory player() {
        for (Object s : slots()) if (inv(s) instanceof PlayerInventory) return (PlayerInventory) inv(s);
        return null;
    }
    @Override public int playerIndex(Object s) { return inv(s) instanceof PlayerInventory ? getInt(idxF, s) : -1; }
    @Override public ItemStack playerItem(int i) { PlayerInventory p = player(); return p == null ? null : p.getItem(i); }
    @Override public void setPlayerItem(int i, ItemStack st) { PlayerInventory p = player(); if (p != null) p.setItem(i, st); }
    @Override public boolean isResult(Object s) { return s.getClass().getName().equals(RESULT) || (inv(s) instanceof FurnaceBlockEntity && getInt(idxF, s) == 2); }
    @Override public boolean isGrid(Object s) { return inv(s).getClass().getName().equals(GRID); }
    @Override public int furnaceSlot(Object s) { return inv(s) instanceof FurnaceBlockEntity ? getInt(idxF, s) : -1; }
    @Override public boolean smelts(ItemStack st) { return (Integer) call(smeltM, null, st.id) > 0; }
    @Override public boolean isFuel(ItemStack st) { return (Integer) call(fuelM, null, st) > 0; }
    @Override public int armorType(ItemStack st) {
        for (Object s : slots()) if (playerIndex(s) >= 36 && allowed(s, st)) return 0; // an armour slot takes it
        return -1;
    }
}
