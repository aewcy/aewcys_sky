package com.aewcys.sky.client.render;

import com.aewcys.sky.api.SkyAtmosphereAPI;
import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.config.SkyConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import net.neoforged.neoforge.client.event.ViewportEvent;

/**
 * 按天气情绪动态控雾：
 * - 晴朗/浓积云塔/毛卷云/雨后初霁：默认零额外雾，并温和放宽原版近景雾距，把清晰视野还给 Voxy + VSS；
 * - 排云异兆（将雨前）：仅起很轻的淡远雾，中远山轮廓依旧清楚；
 * - 破光雷暴/降雨：平滑收近雾距并染冷灰青雨雾色，雨停后随「雨后初霁」迅速散雾；
 * - 高空穿云隐藏地面阈值与 F8 手动「环境薄雾」滑条照常生效。
 */
public final class SkyFogHandler {
    private SkyFogHandler() {
    }

    public static void onComputeFogColor(ViewportEvent.ComputeFogColor event) {
        if (!(event.getCamera().getEntity() != null
                && event.getCamera().getEntity().level() instanceof ClientLevel level)) {
            return;
        }
        if (event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        RenderEnvDetector.ActiveMode mode = RenderEnvDetector.getActiveMode();
        if (mode == RenderEnvDetector.ActiveMode.DISABLED || mode == RenderEnvDetector.ActiveMode.SHADER_YIELD) {
            return;
        }
        SkyConfig cfg = SkyConfig.get();
        if (!cfg.isDimensionEnabled(level.dimension().location().toString())) {
            return;
        }
        if (mode == RenderEnvDetector.ActiveMode.LIGHT_FALLBACK && !cfg.tintFogInFallback) {
            return;
        }

        float partialTick = (float) event.getPartialTick();
        float timeAngle = level.getTimeOfDay(partialTick);
        float sunHeight = Mth.cos(timeAngle * Mth.TWO_PI);
        float dayFactor = smoothstep(Mth.clamp((sunHeight + 0.14f) / 0.42f, 0.0f, 1.0f));

        float r = event.getRed();
        float g = event.getGreen();
        float b = event.getBlue();

        // 仅在显式开启东方韵味/微调雾色时温和染一点天色，不再强行刷掉原版晴空
        if (cfg.easternPalette || cfg.duskPurpleStrength > 0.01f) {
            float amt = (cfg.easternPalette ? Math.max(0.25f, cfg.duskPurpleStrength) : cfg.duskPurpleStrength) * 0.35f;
            boolean isDawn = timeAngle > 0.72f || timeAngle < 0.06f;
            float dawnBand = Math.max(0.0f, 1.0f - Math.abs(sunHeight - 0.04f) / 0.22f);
            if (isDawn) {
                r = Mth.lerp(dawnBand * amt, r, 0.74f);
                g = Mth.lerp(dawnBand * amt, g, 0.62f);
                b = Mth.lerp(dawnBand * amt, b, 0.80f);
            } else {
                r = Mth.lerp(dawnBand * amt, r, 0.86f);
                g = Mth.lerp(dawnBand * amt, g, 0.58f);
                b = Mth.lerp(dawnBand * amt, b, 0.46f);
            }
        }

        // 将雨前微雾 / 纯阴天轻灰远雾 / 阴雨雷暴冷灰青雨雾色（高画质下严格跟头顶本地云态走）
        float rain = level.getRainLevel(partialTick);
        float wWave = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWWave() : 0.0f;
        float wStorm = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWStorm() : 0.0f;
        float wOvercast = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWOvercast() : 0.0f;
        float stormVis = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC)
                ? Mth.clamp(wStorm, 0.0f, 1.0f)
                : Mth.clamp(rain * 0.95f, 0.0f, 1.0f);
        float overcastVis = Mth.clamp(wOvercast * (1.0f - stormVis), 0.0f, 1.0f);
        float omenVis = Mth.clamp(wWave * (1.0f - stormVis), 0.0f, 1.0f);
        if (overcastVis > 0.02f) {
            float cr = Mth.lerp(dayFactor, 0.055f, 0.60f);
            float cg = Mth.lerp(dayFactor, 0.064f, 0.64f);
            float cb = Mth.lerp(dayFactor, 0.088f, 0.69f);
            r = Mth.lerp(overcastVis * 0.55f, r, cr);
            g = Mth.lerp(overcastVis * 0.55f, g, cg);
            b = Mth.lerp(overcastVis * 0.55f, b, cb);
        }
        if (omenVis > 0.02f) {
            float or = Mth.lerp(dayFactor, 0.08f, 0.50f);
            float og = Mth.lerp(dayFactor, 0.10f, 0.56f);
            float ob = Mth.lerp(dayFactor, 0.17f, 0.65f);
            r = Mth.lerp(omenVis * 0.22f, r, or);
            g = Mth.lerp(omenVis * 0.22f, g, og);
            b = Mth.lerp(omenVis * 0.22f, b, ob);
        }
        if (stormVis > 0.02f) {
            float sr = Mth.lerp(dayFactor, 0.055f, 0.34f);
            float sg = Mth.lerp(dayFactor, 0.075f, 0.40f);
            float sb = Mth.lerp(dayFactor, 0.115f, 0.47f);
            r = Mth.lerp(stormVis * 0.58f, r, sr);
            g = Mth.lerp(stormVis * 0.58f, g, sg);
            b = Mth.lerp(stormVis * 0.58f, b, sb);
            float flash = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC)
                    ? SkyStormEffectController.getGroundFlashPulse() : 0.0f;
            if (flash > 0.002f) {
                r += flash * 0.72f;
                g += flash * 0.80f;
                b += flash * 1.15f;
            }
        }

        // 高空穿云柔和过渡色（子夜压暗，防止白屏）
        float veil = SkyAltitudeController.getVeilStrength();
        if (veil > 0.05f && cfg.hideGroundAtHighAltitude) {
            float vr = Mth.lerp(dayFactor, 0.14f, 0.84f);
            float vg = Mth.lerp(dayFactor, 0.18f, 0.88f);
            float vb = Mth.lerp(dayFactor, 0.26f, 0.94f);
            r = Mth.lerp(veil * 0.50f, r, vr);
            g = Mth.lerp(veil * 0.50f, g, vg);
            b = Mth.lerp(veil * 0.50f, b, vb);
        }

        float mood = SkyAtmosphereAPI.getExternalMoodBlend();
        if (mood > 0.005f) {
            int rgb = SkyAtmosphereAPI.getExternalMoodTintRgb();
            r = Mth.lerp(mood * 0.55f, r, ((rgb >> 16) & 0xFF) / 255.0f);
            g = Mth.lerp(mood * 0.55f, g, ((rgb >> 8) & 0xFF) / 255.0f);
            b = Mth.lerp(mood * 0.55f, b, (rgb & 0xFF) / 255.0f);
        }

        event.setRed(Mth.clamp(r, 0.0f, 1.0f));
        event.setGreen(Mth.clamp(g, 0.0f, 1.0f));
        event.setBlue(Mth.clamp(b, 0.0f, 1.0f));
    }

    public static void onRenderFog(ViewportEvent.RenderFog event) {
        if (!(event.getCamera().getEntity() != null
                && event.getCamera().getEntity().level() instanceof ClientLevel level)) {
            return;
        }
        if (event.getType() != FogType.NONE) {
            return;
        }
        RenderEnvDetector.ActiveMode mode = RenderEnvDetector.getActiveMode();
        if (mode == RenderEnvDetector.ActiveMode.DISABLED || mode == RenderEnvDetector.ActiveMode.SHADER_YIELD) {
            return;
        }
        SkyConfig cfg = SkyConfig.get();
        if (!cfg.isDimensionEnabled(level.dimension().location().toString())) {
            return;
        }

        float far = event.getFarPlaneDistance();
        float near = event.getNearPlaneDistance();
        boolean changed = false;

        if (!SkyAltitudeController.shouldHideGround()) {
            float partialTick = (float) event.getPartialTick();
            float rain = level.getRainLevel(partialTick);
            float wWave = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWWave() : 0.0f;
            float wStorm = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWStorm() : 0.0f;
            float wOvercast = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) ? SkyMoodController.getWOvercast() : 0.0f;
            // 高画质下仅随头顶本地雷暴/阴天/排云收近雾距，确保晴空站位能远眺天边压来的黑云雨墙
            float stormVis = (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC)
                    ? Mth.clamp(wStorm, 0.0f, 1.0f)
                    : Mth.clamp(rain * 0.95f, 0.0f, 1.0f);
            float overcastVis = Mth.clamp(wOvercast * (1.0f - stormVis), 0.0f, 1.0f);
            float omenVis = Mth.clamp(wWave * (1.0f - stormVis), 0.0f, 1.0f);

            // 晴空/雨后：彻底放开原版雾距（4096m+）；纯阴天保留远山轮廓并铺淡灰轻远雾（2600m / 1400m）
            float clearFar = Math.max(far, 4096.0f);
            float clearNear = Math.max(near, clearFar * 0.85f);
            float baseFar = Mth.lerp(overcastVis, clearFar, Math.min(clearFar, 2600.0f));
            float baseNear = Mth.lerp(overcastVis, clearNear, Math.min(clearNear, 1400.0f));

            if (stormVis > 0.02f) {
                float targetFar = Mth.lerp(stormVis, baseFar, 220.0f);
                float targetNear = Mth.lerp(stormVis, baseNear, 48.0f);
                near = Math.min(targetNear, targetFar - 24.0f);
                far = Math.max(64.0f, targetFar);
                changed = true;
            } else if (omenVis > 0.02f) {
                // 将雨前排云：只起一层温和远雾，中远山依然清晰可见
                float targetFar = Mth.lerp(omenVis, baseFar, Math.min(baseFar, 1100.0f));
                float targetNear = Mth.lerp(omenVis, baseNear, Math.min(baseNear, 420.0f));
                near = Math.min(targetNear, targetFar - 60.0f);
                far = Math.max(160.0f, targetFar);
                changed = true;
            } else if (overcastVis > 0.02f) {
                near = Math.min(baseNear, baseFar - 120.0f);
                far = baseFar;
                changed = true;
            } else if (mode == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
                near = clearNear;
                far = clearFar;
                changed = true;
            }
        }

        // 用户手动拉高“环境薄雾”时叠加上层薄雾，默认 0 完全不干扰晴空
        float mist = SkyAltitudeController.getValleyMist();
        if (mist > 0.02f && !SkyAltitudeController.shouldHideGround()) {
            float targetNear = Math.min(near, far * Mth.lerp(mist, 0.78f, 0.32f));
            near = Math.max(24.0f, targetNear);
            changed = true;
        }

        // 穿云隐藏地面瞬间的极柔和雾遮
        float veil = SkyAltitudeController.getVeilStrength();
        if (veil > 0.08f && cfg.hideGroundAtHighAltitude && !SkyAltitudeController.shouldHideGround()) {
            float targetFar = Mth.lerp(veil, far, Math.min(far, 240.0f));
            near = Math.min(near, targetFar * 0.25f);
            far = Math.max(80.0f, targetFar);
            changed = true;
        }

        if (changed) {
            event.setNearPlaneDistance(near);
            event.setFarPlaneDistance(far);
            event.setCanceled(true);
        }
    }

    private static float smoothstep(float x) {
        return x * x * (3.0f - 2.0f * x);
    }
}
