package net.naive.zoomode;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

/**
 * Zoo Mode: a client control layer for Minecraft 26.4 / NeoForge 26.4.
 *
 * <p>There are no registries. The mod exists only to let an AI operate a normal rendered dev
 * client through the loopback HTTP control plane. It is enabled explicitly through
 * {@link net.naive.zoomode.config.ZooModeConfig}. The client lifecycle lives in
 * {@code net.naive.zoomode.client}.</p>
 */
@Mod(ZooModeMod.MODID)
public class ZooModeMod {
    public static final String MODID = "zoomode";

    public ZooModeMod(IEventBus modBus) {
        ZooModeLog.info("ZooModeMod constructed (enable with -Dzoomode.enabled=true)");
    }
}
