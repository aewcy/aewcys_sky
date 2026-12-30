package com.aewcys.sky;

import com.aewcys.sky.client.AewcysSkyClient;
import com.aewcys.sky.config.SkyConfig;
import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

@Mod(AewcysSkyMod.MODID)
public class AewcysSkyMod {
    public static final String MODID = "aewcys_sky";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AewcysSkyMod(IEventBus modEventBus) {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            SkyConfig.load();
            AewcysSkyClient.init(modEventBus);
            LOGGER.info("[天象云海] 已初始化客户端独立天象与云海系统");
        }
    }
}
