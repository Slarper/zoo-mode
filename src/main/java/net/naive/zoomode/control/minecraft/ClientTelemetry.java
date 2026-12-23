package net.naive.zoomode.control.minecraft;

import net.naive.zoomode.ZooModeMod;
import net.naive.zoomode.control.ControlObservability;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/**
 * The single listener that advances the status loop counters. Both events fire on
 * the client main thread. The runtime entrypoint is owned by the architect; this
 * subscriber only feeds {@link ControlObservability}.
 */
@EventBusSubscriber(modid = ZooModeMod.MODID, value = Dist.CLIENT)
public final class ClientTelemetry {
    private ClientTelemetry() {
    }

    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        ControlObservability.onClientTick();
        MinecraftGameControl.updateCachedStatus();
    }

    @SubscribeEvent
    static void onRenderFrame(RenderFrameEvent.Post event) {
        ControlObservability.onRenderedFrame();
    }
}
