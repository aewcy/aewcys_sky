package com.aewcys.sky.client.compat;

import com.aewcys.sky.AewcysSkyMod;
import com.aewcys.sky.config.SkyConfig;
import net.neoforged.fml.ModList;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * 零硬依赖渲染环境检测：
 * 1) 反射检查 Iris 是否已加载且当前启用了外部光影包；
 * 2) 根据显卡名称粗判独显 / 核显（允许用户在 F8 面板手动覆盖）；
 * 3) 着色器编译异常时自动降级到核显简化档，绝不闪退。
 */
public final class RenderEnvDetector {
    public enum ActiveMode {
        HIGH_VOLUMETRIC("独显体积云"),
        LIGHT_FALLBACK("核显简化档"),
        SHADER_YIELD("光影退让档"),
        DISABLED("已关闭");

        public final String labelZh;

        ActiveMode(String labelZh) {
            this.labelZh = labelZh;
        }
    }

    private static boolean irisChecked = false;
    private static Object irisApiInstance = null;
    private static Method isShaderPackInUseMethod = null;

    private static boolean gpuChecked = false;
    private static String gpuRenderer = "未知显卡";
    private static boolean discreteGpu = true;

    private static volatile boolean volumetricShaderBroken = false;
    private static volatile String brokenReason = "";

    private static long lastIrisPollNanos = 0L;
    private static boolean cachedIrisInUse = false;

    private RenderEnvDetector() {
    }

    public static void ensureGpuInspected() {
        if (gpuChecked) {
            return;
        }
        gpuChecked = true;
        try {
            String renderer = GL11.glGetString(GL11.GL_RENDERER);
            if (renderer != null && !renderer.isBlank()) {
                gpuRenderer = renderer;
            }
            String lower = gpuRenderer.toLowerCase(Locale.ROOT);
            boolean obviousSoftwareOrIntegrated = lower.contains("swiftshader")
                    || lower.contains("llvmpipe")
                    || lower.contains("microsoft basic")
                    || lower.contains("intel(r) uhd")
                    || lower.contains("intel(r) hd graphics")
                    || lower.contains("intel(r) iris(r)")
                    || lower.contains("intel arc a3")
                    || lower.contains("radeon(tm) graphics")
                    || lower.contains("vega 8")
                    || lower.contains("vega 7");
            boolean obviousDiscrete = lower.contains("nvidia")
                    || lower.contains("geforce")
                    || lower.contains("rtx")
                    || lower.contains("gtx")
                    || lower.contains("radeon rx")
                    || lower.contains("radeon pro")
                    || lower.contains("intel(r) arc(tm) a5")
                    || lower.contains("intel(r) arc(tm) a7")
                    || lower.contains("intel(r) arc(tm) b5");
            if (obviousDiscrete) {
                discreteGpu = true;
            } else if (obviousSoftwareOrIntegrated) {
                discreteGpu = false;
            } else {
                // 无法明确识别时保守走简化档，用户可在 F8 手动强开独显体积云
                discreteGpu = false;
            }
            AewcysSkyMod.LOGGER.info("[天象云海] 检测到显卡: {} -> 默认判定为 {}",
                    gpuRenderer, discreteGpu ? "独立显卡(高质量档)" : "核显/未知显卡(简化档)");
        } catch (Throwable ex) {
            gpuRenderer = "读取失败";
            discreteGpu = false;
            AewcysSkyMod.LOGGER.warn("[天象云海] 读取显卡信息失败，自动使用简化档: {}", ex.getMessage());
        }
    }

    public static boolean isIrisShaderActive() {
        long now = System.nanoTime();
        // 每 0.25s 最多查询一次，既跟得上玩家切光影，又零反射开销
        if (irisChecked && (now - lastIrisPollNanos) < 250_000_000L) {
            return cachedIrisInUse;
        }
        lastIrisPollNanos = now;

        if (!irisChecked) {
            irisChecked = true;
            if (ModList.get().isLoaded("iris") || ModList.get().isLoaded("oculus")) {
                try {
                    Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                    Method getInstance = apiClass.getMethod("getInstance");
                    irisApiInstance = getInstance.invoke(null);
                    isShaderPackInUseMethod = apiClass.getMethod("isShaderPackInUse");
                    AewcysSkyMod.LOGGER.info("[天象云海] 已检测到 Iris/Oculus 光影接口，将自动避让启用的外部光影");
                } catch (Throwable ex) {
                    irisApiInstance = null;
                    isShaderPackInUseMethod = null;
                    AewcysSkyMod.LOGGER.warn("[天象云海] 检测 Iris 接口失败: {}", ex.getMessage());
                }
            }
        }

        if (irisApiInstance != null && isShaderPackInUseMethod != null) {
            try {
                Object result = isShaderPackInUseMethod.invoke(irisApiInstance);
                cachedIrisInUse = Boolean.TRUE.equals(result);
            } catch (Throwable ex) {
                cachedIrisInUse = false;
            }
        } else {
            cachedIrisInUse = false;
        }
        return cachedIrisInUse;
    }

    public static ActiveMode getActiveMode() {
        SkyConfig cfg = SkyConfig.get();
        if (!cfg.enabled) {
            return ActiveMode.DISABLED;
        }
        return switch (cfg.qualityOverride) {
            case SHADER_YIELD -> ActiveMode.SHADER_YIELD;
            case LIGHT_FALLBACK -> ActiveMode.LIGHT_FALLBACK;
            case HIGH_VOLUMETRIC -> volumetricShaderBroken ? ActiveMode.LIGHT_FALLBACK : ActiveMode.HIGH_VOLUMETRIC;
            case AUTO -> {
                if (isIrisShaderActive()) {
                    yield ActiveMode.SHADER_YIELD;
                }
                if (!discreteGpu || volumetricShaderBroken) {
                    yield ActiveMode.LIGHT_FALLBACK;
                }
                yield ActiveMode.HIGH_VOLUMETRIC;
            }
        };
    }

    public static void markVolumetricShaderBroken(String reason) {
        if (!volumetricShaderBroken) {
            volumetricShaderBroken = true;
            brokenReason = reason == null ? "未知错误" : reason;
            AewcysSkyMod.LOGGER.error("[天象云海] 体积云着色器初始化失败，已安全降级为核显简化档: {}", brokenReason);
        }
    }

    public static void resetShaderBrokenFlag() {
        volumetricShaderBroken = false;
        brokenReason = "";
    }

    public static boolean isVolumetricShaderBroken() {
        return volumetricShaderBroken;
    }

    public static String getBrokenReason() {
        return brokenReason;
    }

    public static String getGpuRenderer() {
        return gpuRenderer;
    }

    public static boolean isDiscreteGpu() {
        return discreteGpu;
    }
}
