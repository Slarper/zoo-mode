package net.naive.zoomode.input;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Full-screen, transparent, non-pausing screen that eats local input.
 *
 * <p>This is the baseline barrier, not the only one. The controller also cancels
 * screen input and mouse-button events while locked, and temporarily removes the
 * key mappings that Minecraft handles before the active screen (fullscreen,
 * screenshot, friends, debug-crash modifier). The screen exists so that:
 * <ul>
 *   <li>local gameplay key mappings and keybinds are never run while it is active;</li>
 *   <li>Escape opens no pause menu and chat/inventory keybinds cannot open screens;</li>
 *   <li>the cursor is released by {@code Gui.setScreen} (mouse look cannot turn the player);</li>
 *   <li>the player can see that Zoo Mode owns the client.</li>
 * </ul>
 *
 * <p>The screen intentionally does not pause: {@link #isPauseScreen()} returns
 * {@code false}, and {@link #isInGameUi()} makes it an in-world UI. The
 * background is not drawn at all, so the normal world rendering remains visible.
 * It also cannot be closed with Escape, and its title is used for logs.
 */
final class InputLockScreen extends Screen {
    private static final Component LABEL = Component.literal("ZOO MODE  |  LOCAL INPUT LOCKED");

    private final MinecraftInputLock owner;

    InputLockScreen(MinecraftInputLock owner) {
        super(Component.literal("Zoo Mode local input lock"));
        this.owner = owner;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean isInGameUi() {
        return true;
    }

    @Override
    public boolean isInputCaptured() {
        return true;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void onClose() {
        // The lock is released only through the control API, never by local input.
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        return true;
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return true;
    }

    @Override
    public boolean preeditUpdated(@Nullable PreeditEvent event) {
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        return true;
    }

    @Override
    public void mouseMoved(double x, double y) {
        // There is no cancellable NeoForge event for raw motion. This screen is
        // always on top while locked, so the motion dies here instead of reaching
        // any gameplay handler. Gui.setScreen has already released mouse capture.
        this.owner.recordSuppressedMouseMove();
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        // File drops route to the active screen. Swallow them while locked.
        this.owner.recordSuppressedFileDrop();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        // Deliberately empty: do not blur, dim, or replace the world render. The
        // world is already drawn underneath the screen layer by the renderer.
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // Small explicit mode marker; it is the only thing this screen draws. The
        // rest of the frame remains the normal in-game rendering.
        int x = 8;
        int y = 8;
        int width = this.font.width(LABEL);
        graphics.fill(x - 4, y - 4, x + width + 4, y + 9 + 4, 0xB0000000);
        graphics.fill(x - 4, y - 4, x + width + 4, y - 3, 0xFFFFB000);
        graphics.text(this.font, LABEL, x, y, 0xFFFFD866, true);
    }
}
