package net.naive.zoomode.client;

import net.naive.zoomode.ZooModeMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.lifecycle.ClientStartedEvent;
import net.neoforged.neoforge.client.event.lifecycle.ClientStoppedEvent;
import net.neoforged.neoforge.client.event.lifecycle.ClientStoppingEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

/**
 * The single client entrypoint that forwards NeoForge client lifecycle events into
 * {@link ZooModeRuntime}. Nothing else should start or close the control server.
 *
 * <p>All events here fire on the client main thread. Telemetry tick/frame counters remain in the
 * separate single {@code ClientTelemetry} listener; this class's tick hook only manages the input
 * lock and never increments counters.
 */
@EventBusSubscriber(modid = ZooModeMod.MODID, value = Dist.CLIENT)
public final class ZooModeClientLifecycle {
    private ZooModeClientLifecycle() {
    }

    @SubscribeEvent
    static void onClientStarted(ClientStartedEvent event) {
        ZooModeRuntime.start();
    }

    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        ZooModeRuntime.onClientTick();
    }

    @SubscribeEvent
    static void onPlayerLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        ZooModeRuntime.onPlayerLoggedIn();
    }

    @SubscribeEvent
    static void onPlayerLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ZooModeRuntime.onPlayerLoggedOut();
    }

    @SubscribeEvent
    static void onClientStopping(ClientStoppingEvent event) {
        ZooModeRuntime.stop();
    }

    // Backstop for the orderly shutdown path: close the JDK HttpServer even if a different
    // listener tears the client down through GameShuttingDown/ClientStopped instead.
    @SubscribeEvent
    static void onGameShuttingDown(GameShuttingDownEvent event) {
        ZooModeRuntime.stop();
    }

    @SubscribeEvent
    static void onClientStopped(ClientStoppedEvent event) {
        ZooModeRuntime.stop();
    }
}
