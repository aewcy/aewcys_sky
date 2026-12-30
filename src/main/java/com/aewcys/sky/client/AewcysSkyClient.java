package com.aewcys.sky.client;

import com.aewcys.sky.AewcysSkyMod;
import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.client.gui.SkyTuningScreen;
import com.aewcys.sky.client.render.SkyAltitudeController;
import com.aewcys.sky.client.render.SkyFogHandler;
import com.aewcys.sky.client.render.SkyMoodController;
import com.aewcys.sky.client.render.SkyStormEffectController;
import com.aewcys.sky.client.render.VolumetricCloudRenderer;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/**
 * 「天象云海」客户端事件接线总入口。
 */
public final class AewcysSkyClient {
    public static final KeyMapping OPEN_TUNING_KEY = new KeyMapping(
            "key.aewcys_sky.open_tuning",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            "key.categories.aewcys_sky"
    );

    private AewcysSkyClient() {
    }

    public static void init(IEventBus modEventBus) {
        modEventBus.addListener(AewcysSkyClient::onRegisterKeyMappings);
        modEventBus.addListener(AewcysSkyClient::onRegisterReloadListeners);

        IEventBus gameBus = NeoForge.EVENT_BUS;
        gameBus.addListener(AewcysSkyClient::onClientTick);
        gameBus.addListener(AewcysSkyClient::onRenderLevelStage);
        gameBus.addListener(SkyFogHandler::onComputeFogColor);
        gameBus.addListener(SkyFogHandler::onRenderFog);
        gameBus.addListener(AewcysSkyClient::onLoggingOut);
    }

    private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(OPEN_TUNING_KEY);
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) rm -> {
            // F3+T 资源重载时清空旧着色器并允许重新尝试编译
            Minecraft.getInstance().execute(() -> {
                VolumetricCloudRenderer.dispose();
                RenderEnvDetector.resetShaderBrokenFlag();
            });
        });
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        while (OPEN_TUNING_KEY.consumeClick()) {
            if (mc.screen instanceof SkyTuningScreen) {
                mc.setScreen(null);
            } else if (mc.player != null) {
                mc.setScreen(new SkyTuningScreen());
            }
        }
    }

    private static void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        RenderEnvDetector.ensureGpuInspected();
        boolean dimActive = SkyAltitudeController.isOverworldOrEnabledDimension();
        RenderEnvDetector.ActiveMode mode = RenderEnvDetector.getActiveMode();

        double camY = event.getCamera().getPosition().y;
        boolean belowClouds = camY < (com.aewcys.sky.config.SkyConfig.get().lowCloudMinY - 10.0);

        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            SkyAltitudeController.update(camY, dimActive, mode);
            if (dimActive && mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
                float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
                // 每帧仅推进一次连续风程与平流锋面，避免 sky/cloud 双通道重复步进
                SkyMoodController.update(level, event.getCamera().getPosition(), partialTick, mc.isPaused());
                VolumetricCloudRenderer.renderSky(
                        level,
                        event.getCamera(),
                        event.getModelViewMatrix(),
                        event.getProjectionMatrix(),
                        partialTick
                );
                // 人在云底下方时紧跟天空绘制体积云，确保原版区块和 Voxy 远山自然遮挡云层（零穿帮）
                if (belowClouds) {
                    VolumetricCloudRenderer.render(
                            level,
                            event.getCamera(),
                            event.getModelViewMatrix(),
                            event.getProjectionMatrix(),
                            partialTick
                    );
                }
            }
            return;
        }

        if (!dimActive || mode != RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            VolumetricCloudRenderer.notifyInactive();
            return;
        }
        if (belowClouds) {
            return;
        }

        // 普通/高品质画面在 AFTER_PARTICLES（与原版云同时段，雨雪可画在云前）；极佳光影透明链下推迟到 AFTER_LEVEL 确保主缓冲绑定
        boolean fabulous = Minecraft.useShaderTransparency();
        RenderLevelStageEvent.Stage cloudStage = fabulous
                ? RenderLevelStageEvent.Stage.AFTER_LEVEL
                : RenderLevelStageEvent.Stage.AFTER_PARTICLES;

        if (event.getStage() == cloudStage) {
            float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            VolumetricCloudRenderer.render(
                    level,
                    event.getCamera(),
                    event.getModelViewMatrix(),
                    event.getProjectionMatrix(),
                    partialTick
            );
        }
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        SkyAltitudeController.reset();
        SkyMoodController.reset();
        SkyStormEffectController.reset();
        AewcysSkyMod.LOGGER.debug("[天象云海] 已复位高度与云态状态机");
    }
}
