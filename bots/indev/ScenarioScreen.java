package com.mrmcclean.classicpt.bots;

import net.minecraft.client.gui.DrawableHelper;
import net.minecraft.client.gui.screen.Screen;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Visual 6-card Indev Island Survival scenario picker (opened via F8 or /scenario ui).
 * Click any card or press keys 1-6 to generate that scenario; ESC closes.
 */
public class ScenarioScreen extends Screen {
    private boolean mouseWasDown = true;

    @Override
    protected void keyPressed(char c, int key) {
        if (key == Keyboard.KEY_ESCAPE) {
            minecraft.openScreen(null);
            return;
        }
        int pick = -1;
        if (c >= '1' && c <= '6') pick = c - '1';
        if (pick >= 0 && pick < IslandSurvival.SCENARIOS.size()) {
            IslandSurvival.Scenario sc = IslandSurvival.SCENARIOS.get(pick);
            minecraft.openScreen(null);
            IslandSurvival.startScenario(minecraft, sc);
        }
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        DrawableHelper.fill(0, 0, width, height, 0xC010141C);
        int cx = width / 2;
        String title = "Indev Island Survival - Pick a Scenario (1-6 or Click, ESC to close)";
        textRenderer.drawWithShadow(title, cx - textRenderer.getWidth(title) / 2, 12, 0xFFFFFF);

        int cardW = Math.min(340, width - 24);
        int cardH = 26;
        int x0 = cx - cardW / 2;
        int y0 = 32;
        boolean down = Mouse.isCreated() && Mouse.isButtonDown(0);
        boolean clicked = down && !mouseWasDown;
        mouseWasDown = down;

        for (int i = 0; i < IslandSurvival.SCENARIOS.size(); i++) {
            IslandSurvival.Scenario sc = IslandSurvival.SCENARIOS.get(i);
            int y = y0 + i * (cardH + 5);
            boolean hover = mouseX >= x0 && mouseX <= x0 + cardW && mouseY >= y && mouseY <= y + cardH;
            boolean active = sc.id.equalsIgnoreCase(IslandSurvival.activeScenario);
            int bg = hover ? 0xE0284B36 : (active ? 0xD01F2E44 : 0xD01B222C);
            DrawableHelper.fill(x0, y, x0 + cardW, y + cardH, bg);
            int headCol = hover ? 0x7EE787 : (active ? 0x79C0FF : 0xFFFFFF);
            String head = (i + 1) + ". " + sc.title + (active ? " [Active]" : "");
            textRenderer.drawWithShadow(head, x0 + 6, y + 4, headCol);
            textRenderer.drawWithShadow(sc.desc, x0 + 16, y + 15, 0xB0B8C4);
            if (clicked && hover) {
                minecraft.openScreen(null);
                IslandSurvival.startScenario(minecraft, sc);
                return;
            }
        }
    }

    @Override
    public boolean shouldPauseGame() {
        return true;
    }
}
