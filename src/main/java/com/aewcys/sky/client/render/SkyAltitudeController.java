package com.aewcys.sky.client.render;

import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.config.SkyConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

/**
 * 高度状态机（适配 Nubis 单层厚体积云 380~980m / 大山预设 760~1460m）：
 * - 低空默认零雾干扰（还给 Voxy + VSS 清晰远山）
 * - 高空超过 groundHideY 停画地面，降回 groundRestoreY 提前恢复（滞回防闪烁）
 */
public final class SkyAltitudeController {
    private static boolean groundHiddenState = false;
    private static float currentVeilStrength = 0.0f;
    private static float currentValleyMist = 0.0f;

    private SkyAltitudeController() {
    }

    public static void reset() {
        groundHiddenState = false;
        currentVeilStrength = 0.0f;
        currentValleyMist = 0.0f;
    }

    public static void update(double cameraY, boolean dimensionActive, RenderEnvDetector.ActiveMode mode) {
        SkyConfig cfg = SkyConfig.get();
        if (!dimensionActive || mode != RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            groundHiddenState = false;
            currentVeilStrength = 0.0f;
            currentValleyMist = 0.0f;
            return;
        }

        if (cfg.hideGroundAtHighAltitude) {
            if (!groundHiddenState && cameraY >= cfg.groundHideY) {
                groundHiddenState = true;
            } else if (groundHiddenState && cameraY <= cfg.groundRestoreY) {
                groundHiddenState = false;
            }
        } else {
            groundHiddenState = false;
        }

        float fadeStart = Math.min(cfg.groundFadeStartY, cfg.groundHideY - 20.0f);
        float veil = 0.0f;
        if (cfg.hideGroundAtHighAltitude && cameraY >= fadeStart && cameraY <= cfg.groundHideY + 60.0f) {
            float tUp = Mth.clamp((float) ((cameraY - fadeStart) / Math.max(10.0f, cfg.groundHideY - fadeStart)), 0.0f, 1.0f);
            float tDown = Mth.clamp((float) ((cfg.groundHideY + 60.0f - cameraY) / 60.0f), 0.0f, 1.0f);
            veil = smoothstep(tUp) * smoothstep(tDown);
        }
        currentVeilStrength = veil * 0.72f;

        if (cfg.valleyMistStrength > 0.005f) {
            float mistBand = 1.0f - Mth.clamp((float) Math.abs(cameraY - (cfg.lowCloudMinY - 120.0f)) / 260.0f, 0.0f, 1.0f);
            currentValleyMist = mistBand * cfg.valleyMistStrength;
        } else {
            currentValleyMist = 0.0f;
        }
    }

    public static boolean shouldHideGround() {
        return groundHiddenState;
    }

    public static float getVeilStrength() {
        return currentVeilStrength;
    }

    public static float getValleyMist() {
        return currentValleyMist;
    }

    public static boolean isOverworldOrEnabledDimension() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return false;
        }
        return SkyConfig.get().isDimensionEnabled(mc.level.dimension().location().toString());
    }

    private static float smoothstep(float x) {
        return x * x * (3.0f - 2.0f * x);
    }
}
