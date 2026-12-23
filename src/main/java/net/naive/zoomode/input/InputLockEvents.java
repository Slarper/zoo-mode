package net.naive.zoomode.input;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPauseChangeEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.lifecycle.ClientStoppingEvent;

/**
 * NeoForge event guards that make the lock robust even if a mod tries to open
 * another screen or a vanilla path reaches an input handler before the lock
 * screen does.
 *
 * <p>The lock screen alone already consumes input. These handlers matter for the
 * gaps around it:
 * <ul>
 *   <li>mouse-button input is processed by NeoForge's cancellable
 *       {@link InputEvent.MouseButton.Pre} before any global key handling;</li>
 *   <li>screen input events are cancellable and cover key/char/IME/mouse paths
 *       even if another screen somehow becomes active;</li>
 *   <li>foreign screen openings are vetoed while locked, so the full-screen lock
 *       screen cannot be replaced by chat, inventory, pause, or mod screens;</li>
 *   <li>a pause transition is vetoed as a second line of defence behind the
 *       non-pausing screen.</li>
 * </ul>
 *
 * <p>{@link InputEvent.Key} is deliberately not used: it is fired after vanilla
 * input handling and is not cancellable. Keyboard blocking therefore relies on
 * the screen (and, for pre-screen global shortcuts, on temporarily unbound key
 * mappings in {@link MinecraftInputLock}).
 */
public final class InputLockEvents {
    private final MinecraftInputLock owner;

    InputLockEvents(MinecraftInputLock owner) {
        this.owner = owner;
    }

    @SubscribeEvent
    public void onScreenOpening(ScreenEvent.Opening event) {
        if (!this.owner.isLocked()) {
            return;
        }
        if (event.getNewScreen() instanceof InputLockScreen) {
            return;
        }
        event.setCanceled(true);
        this.owner.recordSuppressedScreenOpening();
    }

    @SubscribeEvent
    public void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedKeyPress();
        }
    }

    @SubscribeEvent
    public void onKeyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedKeyRelease();
        }
    }

    @SubscribeEvent
    public void onCharacterTyped(ScreenEvent.CharacterTyped.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedCharacterInput();
        }
    }

    @SubscribeEvent
    public void onPreedit(ScreenEvent.Preedit.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedCharacterInput();
        }
    }

    @SubscribeEvent
    public void onMouseButtonPressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseButton();
        }
    }

    @SubscribeEvent
    public void onMouseButtonReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseButton();
        }
    }

    @SubscribeEvent
    public void onMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseButton();
        }
    }

    @SubscribeEvent
    public void onMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseScroll();
        }
    }

    @SubscribeEvent
    public void onMouseButtonInput(InputEvent.MouseButton.Pre event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseButton();
        }
    }

    @SubscribeEvent
    public void onMouseScrollInput(InputEvent.MouseScrollingEvent event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseScroll();
        }
    }

    @SubscribeEvent
    public void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (this.owner.isLocked()) {
            event.setCanceled(true);
            this.owner.recordSuppressedMouseButton();
        }
    }

    @SubscribeEvent
    public void onPauseChange(ClientPauseChangeEvent.Pre event) {
        if (this.owner.isLocked() && event.isPaused()) {
            event.setCanceled(true);
            this.owner.recordSuppressedPauseTransition();
        }
    }

    @SubscribeEvent
    public void onClientStopping(ClientStoppingEvent event) {
        this.owner.onClientStopping();
    }
}
