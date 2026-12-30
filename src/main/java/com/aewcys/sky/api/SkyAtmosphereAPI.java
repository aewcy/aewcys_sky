package com.aewcys.sky.api;

import com.aewcys.sky.config.SkyConfig;

/**
 * 零硬依赖对外接口（预留给修仙本体等子模组按需联动）。
 * 目前仅提供基础状态查询与天象氛围覆盖槽位；无外部调用时默认保持自然昼夜天象。
 */
public final class SkyAtmosphereAPI {
    private static volatile float externalMoodBlend = 0.0f;
    private static volatile int externalMoodTintRgb = 0x566778;
    private static volatile float externalCloudDensityBoost = 0.0f;
    private static volatile String externalMoodName = null;

    private SkyAtmosphereAPI() {
    }

    /** 查询当前配置的高云层底界（Y 坐标）。 */
    public static float getHighCloudBottomY() {
        return SkyConfig.get().highCloudMinY;
    }

    /** 查询当前配置的低云/山腰灵岚底界（Y 坐标）。 */
    public static float getLowCloudBottomY() {
        return SkyConfig.get().lowCloudMinY;
    }

    /**
     * 可选外部天象氛围混入（例如未来修仙本体渡劫聚墨云、宗门灵气霞光）。
     *
     * @param blend        混入权重 0.0 ~ 1.0（传 0 解除）
     * @param tintRgb      目标色调 0xRRGGBB
     * @param densityBoost 额外云量密度增量 -0.3 ~ 0.6
     */
    public static void setExternalMoodOverride(float blend, int tintRgb, float densityBoost) {
        externalMoodBlend = Math.max(0.0f, Math.min(1.0f, blend));
        externalMoodTintRgb = tintRgb & 0xFFFFFF;
        externalCloudDensityBoost = Math.max(-0.3f, Math.min(0.6f, densityBoost));
    }

    /**
     * 可选外部云态覆盖（例如未来渡劫前切 WAVE_OMEN 排云异兆，雷劫降临时切 STORM_BREAK 破光雷暴）。
     */
    public static void setCloudMoodOverride(String moodName, float blend) {
        externalMoodName = moodName;
        externalMoodBlend = Math.max(0.0f, Math.min(1.0f, blend));
    }

    public static void clearExternalMoodOverride() {
        externalMoodBlend = 0.0f;
        externalCloudDensityBoost = 0.0f;
        externalMoodName = null;
    }

    public static String getExternalMoodName() {
        return externalMoodName;
    }

    public static float getExternalMoodBlend() {
        return externalMoodBlend;
    }

    public static int getExternalMoodTintRgb() {
        return externalMoodTintRgb;
    }

    public static float getExternalCloudDensityBoost() {
        return externalCloudDensityBoost;
    }
}
