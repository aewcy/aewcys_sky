package com.aewcys.sky.config;

import com.aewcys.sky.AewcysSkyMod;
import com.aewcys.sky.client.render.SkyMoodController;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 「天象云海」客户端独立配置（UTF-8 无 BOM JSON）。
 * 内置两套高度预设：「原版高度」与「宏伟山脉 700m+」。
 */
public final class SkyConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Path CONFIG_PATH = FMLPaths.CONFIGDIR.get().resolve("aewcys_sky-client.json");
    private static SkyConfig instance = new SkyConfig();

    public enum QualityOverride {
        AUTO,
        HIGH_VOLUMETRIC,
        LIGHT_FALLBACK,
        SHADER_YIELD
    }

    public enum AltitudePreset {
        VANILLA,
        MOUNTAIN_700
    }

    public int configVersion = 6;
    public boolean enabled = true;
    public QualityOverride qualityOverride = QualityOverride.AUTO;
    public AltitudePreset activePreset = AltitudePreset.VANILLA;
    public SkyMoodController.CloudMood cloudMoodOverride = SkyMoodController.CloudMood.AUTO;

    // 仅在白名单维度生效（防止主世界的云飘进地狱/末地）
    public List<String> enabledDimensions = new ArrayList<>(List.of("minecraft:overworld"));

    // 核心 Nubis v6 默认抬高至 1050m 以上（1050~2650m，垂直空间 1600m，大山预设 1250~3050m）
    public float lowCloudMinY = 1050.0f;
    public float lowCloudMaxY = 2650.0f;
    public float midCloudMinY = 2650.0f;
    public float midCloudMaxY = 3100.0f;
    public float highCloudMinY = 3100.0f;
    public float highCloudMaxY = 3600.0f;

    // 高空隐藏原版近景区块（保留云缝下 Voxy 远景隐约可见大地）
    public boolean hideGroundAtHighAltitude = true;
    public float groundFadeStartY = 2580.0f;
    public float groundHideY = 2780.0f;
    public float groundRestoreY = 2660.0f;

    // 写实 Nubis v6 参数
    public boolean easternPalette = false;
    public boolean enableCirrus = true;
    public float cirrusStrength = 0.24f;
    public float cloudDensity = 1.35f;
    public float cloudCoverage = 0.45f;
    public float cloudSpeed = 1.0f;
    public float sunScatterWarmth = 1.55f;
    public float indigoShadowStrength = 0.26f;
    public float valleyMistStrength = 0.0f;
    public float duskPurpleStrength = 0.0f;

    // 性能档位（先在 RTX 4070 上默认 75% 高清 + 72 步，质量达标后再专项优化 3060）
    public float renderScale = 0.75f;
    public int raymarchStepsLow = 72;          // 主光线步数（32 ~ 112）
    public int raymarchStepsMid = 6;           // 光照步数（4 ~ 8）
    public int raymarchStepsHigh = 20;

    // 核显/光影退让时的轻雾色选项
    public boolean tintFogInFallback = false;

    public static SkyConfig get() {
        return instance;
    }

    public void applyPreset(AltitudePreset preset) {
        this.activePreset = preset;
        if (preset == AltitudePreset.MOUNTAIN_700) {
            lowCloudMinY = 1250.0f;
            lowCloudMaxY = 3050.0f;
            midCloudMinY = 3050.0f;
            midCloudMaxY = 3550.0f;
            highCloudMinY = 3550.0f;
            highCloudMaxY = 4050.0f;
            groundFadeStartY = 2960.0f;
            groundHideY = 3180.0f;
            groundRestoreY = 3060.0f;
        } else {
            lowCloudMinY = 1050.0f;
            lowCloudMaxY = 2650.0f;
            midCloudMinY = 2650.0f;
            midCloudMaxY = 3100.0f;
            highCloudMinY = 3100.0f;
            highCloudMaxY = 3600.0f;
            groundFadeStartY = 2580.0f;
            groundHideY = 2780.0f;
            groundRestoreY = 2660.0f;
        }
        sanitize();
    }

    public void resetDefaults() {
        SkyConfig fresh = new SkyConfig();
        this.enabled = fresh.enabled;
        this.qualityOverride = fresh.qualityOverride;
        this.cloudMoodOverride = fresh.cloudMoodOverride;
        this.enabledDimensions = new ArrayList<>(fresh.enabledDimensions);
        this.applyPreset(AltitudePreset.VANILLA);
        this.easternPalette = fresh.easternPalette;
        this.enableCirrus = fresh.enableCirrus;
        this.cirrusStrength = fresh.cirrusStrength;
        this.cloudDensity = fresh.cloudDensity;
        this.cloudCoverage = fresh.cloudCoverage;
        this.cloudSpeed = fresh.cloudSpeed;
        this.sunScatterWarmth = fresh.sunScatterWarmth;
        this.indigoShadowStrength = fresh.indigoShadowStrength;
        this.valleyMistStrength = fresh.valleyMistStrength;
        this.duskPurpleStrength = fresh.duskPurpleStrength;
        this.renderScale = fresh.renderScale;
        this.raymarchStepsLow = fresh.raymarchStepsLow;
        this.raymarchStepsMid = fresh.raymarchStepsMid;
        this.raymarchStepsHigh = fresh.raymarchStepsHigh;
        this.hideGroundAtHighAltitude = fresh.hideGroundAtHighAltitude;
        this.tintFogInFallback = fresh.tintFogInFallback;
    }

    public void sanitize() {
        if (enabledDimensions == null || enabledDimensions.isEmpty()) {
            enabledDimensions = new ArrayList<>(List.of("minecraft:overworld"));
        }
        if (qualityOverride == null) {
            qualityOverride = QualityOverride.AUTO;
        }
        if (activePreset == null) {
            activePreset = AltitudePreset.VANILLA;
        }
        if (cloudMoodOverride == null) {
            cloudMoodOverride = SkyMoodController.CloudMood.AUTO;
        }
        lowCloudMinY = clamp(lowCloudMinY, 200.0f, 2400.0f);
        lowCloudMaxY = clamp(Math.max(lowCloudMaxY, lowCloudMinY + 300.0f), 500.0f, 3800.0f);
        midCloudMinY = clamp(Math.max(midCloudMinY, lowCloudMaxY), 500.0f, 4200.0f);
        midCloudMaxY = clamp(Math.max(midCloudMaxY, midCloudMinY + 120.0f), 620.0f, 4600.0f);
        highCloudMinY = clamp(Math.max(highCloudMinY, midCloudMaxY), 620.0f, 4800.0f);
        highCloudMaxY = clamp(Math.max(highCloudMaxY, highCloudMinY + 120.0f), 740.0f, 5200.0f);

        groundFadeStartY = clamp(groundFadeStartY, lowCloudMaxY - 160.0f, 4600.0f);
        groundHideY = clamp(Math.max(groundHideY, groundFadeStartY + 20.0f), 600.0f, 4800.0f);
        groundRestoreY = clamp(Math.min(groundRestoreY, groundHideY - 10.0f), 500.0f, groundHideY - 10.0f);

        cirrusStrength = clamp(cirrusStrength, 0.0f, 1.0f);
        cloudDensity = clamp(cloudDensity, 0.15f, 2.40f);
        cloudCoverage = clamp(cloudCoverage, 0.15f, 0.90f);
        cloudSpeed = clamp(cloudSpeed, 0.0f, 5.0f);
        sunScatterWarmth = clamp(sunScatterWarmth, 0.20f, 2.60f);
        indigoShadowStrength = clamp(indigoShadowStrength, 0.08f, 0.65f);
        valleyMistStrength = clamp(valleyMistStrength, 0.0f, 1.00f);
        duskPurpleStrength = clamp(duskPurpleStrength, 0.0f, 1.00f);
        renderScale = clamp(renderScale, 0.35f, 1.0f);
        raymarchStepsLow = (int) clamp(raymarchStepsLow, 24, 112);
        raymarchStepsMid = (int) clamp(raymarchStepsMid, 3, 8);
        raymarchStepsHigh = (int) clamp(raymarchStepsHigh, 8, 64);
    }

    public boolean isDimensionEnabled(String dimensionId) {
        if (!enabled || dimensionId == null) {
            return false;
        }
        return enabledDimensions.contains(dimensionId);
    }

    public static void load() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                String json = Files.readString(CONFIG_PATH, StandardCharsets.UTF_8);
                if (!json.isEmpty() && json.charAt(0) == '\uFEFF') {
                    json = json.substring(1);
                }
                JsonObject raw = JsonParser.parseString(json).getAsJsonObject();
                int fileVer = (raw.has("configVersion") && raw.get("configVersion").isJsonPrimitive())
                        ? raw.get("configVersion").getAsInt() : 0;
                if (fileVer < 6) {
                    AewcysSkyMod.LOGGER.info("[天象云海] 检测到旧版配置 (v{})，已强制升级至 Nubis v6 情绪云态默认配置", fileVer);
                    instance = new SkyConfig();
                    instance.sanitize();
                    save();
                    return;
                }
                SkyConfig loaded = GSON.fromJson(raw, SkyConfig.class);
                if (loaded != null) {
                    loaded.configVersion = 6;
                    loaded.sanitize();
                    instance = loaded;
                    AewcysSkyMod.LOGGER.info("[天象云海] 已读取配置 (v6): {}", CONFIG_PATH);
                    return;
                }
            }
        } catch (Exception ex) {
            AewcysSkyMod.LOGGER.warn("[天象云海] 读取配置失败，将使用默认配置: {}", ex.getMessage());
        }
        instance = new SkyConfig();
        instance.sanitize();
        save();
    }

    public static void save() {
        try {
            instance.sanitize();
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(instance), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            AewcysSkyMod.LOGGER.warn("[天象云海] 保存配置失败: {}", ex.getMessage());
        }
    }

    public static Path getConfigPath() {
        return CONFIG_PATH;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
