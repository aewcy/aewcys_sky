package com.aewcys.sky.client.render;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 雷暴期「云内雷电翻涌 + 延时低沉闷雷」客户端氛围控制器：
 * - 仅在破光雷暴（原版雷雨或 F8 手动预览）生效时，在前方/头顶的黑云内部随机触发 1~2 处三维闷闪；
 * - 按模拟声速延迟 0.7~3.8 秒播放降调原版雷声（pitch 0.50~0.72），营造远处“咕噜咕噜”滚动的闷雷感；
 * - 纯客户端视觉/听觉演出，绝不劈真闪电、不伤害实体、不引燃方块、不改服务端天气。
 */
public final class SkyStormEffectController {
    private static final int MAX_PULSES = 2;

    private static final class LightningPulse {
        boolean active = false;
        double worldX;
        double worldY;
        double worldZ;
        float radius = 2600.0f;
        float ageSec = 0.0f;
        float durationSec = 0.75f;
        float strength = 1.0f;
        boolean doubleFlash = false;
        float flickerSeed = 0.0f;
        float currentPower = 0.0f;

        void reset() {
            active = false;
            currentPower = 0.0f;
            ageSec = 0.0f;
        }
    }

    private static final class PendingThunder {
        float waitSec;
        float dirX;
        float dirZ;
        float volume;
        float pitch;

        PendingThunder(float waitSec, float dirX, float dirZ, float volume, float pitch) {
            this.waitSec = waitSec;
            this.dirX = dirX;
            this.dirZ = dirZ;
            this.volume = volume;
            this.pitch = pitch;
        }
    }

    private static final LightningPulse[] PULSES = {new LightningPulse(), new LightningPulse()};
    private static final List<PendingThunder> THUNDER_QUEUE = new ArrayList<>();
    private static final Random RNG = new Random();

    private static long lastNanos = 0L;
    private static float nextFlashTimerSec = 1.8f;
    private static float groundFlashPulse = 0.0f;

    private SkyStormEffectController() {
    }

    public static void reset() {
        for (LightningPulse p : PULSES) {
            p.reset();
        }
        THUNDER_QUEUE.clear();
        lastNanos = 0L;
        nextFlashTimerSec = 1.8f;
        groundFlashPulse = 0.0f;
    }

    public static void update(
            ClientLevel level, Vec3 camPos, Vec3 lookDir,
            float cloudBaseY, float cloudTopY, float wStorm, boolean paused) {
        long now = System.nanoTime();
        if (paused) {
            lastNanos = now;
            return;
        }
        float dt = (lastNanos == 0L) ? 0.016f : Mth.clamp((now - lastNanos) / 1_000_000_000.0f, 0.001f, 0.25f);
        lastNanos = now;

        // 推进尚未响起的延时闷雷队列
        if (!THUNDER_QUEUE.isEmpty()) {
            for (int i = THUNDER_QUEUE.size() - 1; i >= 0; i--) {
                PendingThunder t = THUNDER_QUEUE.get(i);
                t.waitSec -= dt;
                if (t.waitSec <= 0.0f) {
                    // 靠近玩家 4m 内播放并保留方向感，避免原版距离衰减把远雷静音
                    double sx = camPos.x + t.dirX * 4.0;
                    double sy = camPos.y + 6.0;
                    double sz = camPos.z + t.dirZ * 4.0;
                    level.playLocalSound(
                            sx, sy, sz,
                            SoundEvents.LIGHTNING_BOLT_THUNDER,
                            SoundSource.WEATHER,
                            t.volume, t.pitch, false);
                    THUNDER_QUEUE.remove(i);
                }
            }
        }

        float maxPower = 0.0f;
        for (LightningPulse p : PULSES) {
            if (!p.active) {
                continue;
            }
            p.ageSec += dt;
            if (p.ageSec >= p.durationSec) {
                p.reset();
                continue;
            }
            float t = p.ageSec / p.durationSec;
            float env;
            if (p.doubleFlash) {
                // 预闪 -> 微暗间歇 -> 饱满主闪 -> 柔和余辉
                float pre = pulseBump(t, 0.06f, 0.055f) * 0.68f;
                float main = pulseBump(t, 0.34f, 0.085f) * 1.0f;
                float tail = (t > 0.36f) ? (float) Math.exp(-(t - 0.36f) * 4.2) * 0.38f : 0.0f;
                env = Math.max(Math.max(pre, main), tail);
            } else {
                float rise = Mth.clamp(t / 0.11f, 0.0f, 1.0f);
                float decay = (float) Math.exp(-Math.max(0.0f, t - 0.11f) * 3.8);
                env = rise * decay;
            }
            float ripple = 0.86f + 0.14f * (float) Math.sin(p.ageSec * 39.0f + p.flickerSeed);
            // 按闪电本身强度与头顶乌云存在度衰减（远端压来的黑云里依然能闪出电光）
            p.currentPower = Mth.clamp(env * ripple * p.strength, 0.0f, 1.35f);
            if (p.currentPower > maxPower) {
                maxPower = p.currentPower;
            }
        }

        // 仅当黑云真正盖到头顶附近时才闪亮地面天空光
        float overheadScale = Mth.clamp(SkyMoodController.getWStorm() * 1.15f, 0.0f, 1.0f);
        groundFlashPulse = Mth.lerp(1.0f - (float) Math.exp(-dt * 10.0), groundFlashPulse, Math.min(0.14f, maxPower * 0.11f * overheadScale));

        if (wStorm < 0.32f) {
            nextFlashTimerSec = Math.min(nextFlashTimerSec, 1.4f);
            return;
        }

        nextFlashTimerSec -= dt;
        if (nextFlashTimerSec <= 0.0f) {
            float vanillaThunder = level.getThunderLevel(1.0f);
            spawnPulse(camPos, lookDir, cloudBaseY, cloudTopY, wStorm, vanillaThunder);

            // 原版真雷雨已在劈雷时拉长间隔，避免双倍太吵
            float baseMin = (vanillaThunder > 0.25f) ? 6.5f : 3.2f;
            float baseSpan = (vanillaThunder > 0.25f) ? 8.5f : 6.2f;
            float calmFactor = Mth.lerp(Mth.clamp((wStorm - 0.32f) / 0.68f, 0.0f, 1.0f), 1.45f, 0.90f);
            nextFlashTimerSec = (baseMin + RNG.nextFloat() * baseSpan) * calmFactor;
        }
    }

    private static void spawnPulse(
            Vec3 camPos, Vec3 lookDir, float cloudBaseY, float cloudTopY, float wStorm, float vanillaThunder) {
        LightningPulse slot = !PULSES[0].active ? PULSES[0] : (!PULSES[1].active ? PULSES[1] : null);
        if (slot == null) {
            return;
        }

        // 优先生成在玩家视线前方 ±75° 的黑云侧天域；若前方暂无乌云则扩展至全周搜索逼近中的雨墙
        float horizLen = (float) Math.hypot(lookDir.x, lookDir.z);
        float baseYaw = (horizLen > 0.05f)
                ? (float) Math.atan2(lookDir.z, lookDir.x)
                : (RNG.nextFloat() * Mth.TWO_PI);
        float yaw = baseYaw;
        float dist = 3600.0f;
        float dirX = (float) Math.cos(yaw);
        float dirZ = (float) Math.sin(yaw);
        double spawnX = camPos.x;
        double spawnZ = camPos.z;
        float localStorm = 0.0f;
        boolean found = false;
        for (int attempt = 0; attempt < 16; attempt++) {
            float spread = (attempt < 10) ? 2.6f : Mth.TWO_PI;
            float candYaw = baseYaw + (RNG.nextFloat() - 0.5f) * spread;
            float candDist = (attempt < 10)
                    ? (1800.0f + RNG.nextFloat() * 7600.0f)
                    : (3200.0f + RNG.nextFloat() * 11500.0f);
            float cx = (float) Math.cos(candYaw);
            float cz = (float) Math.sin(candYaw);
            double wx = camPos.x + cx * candDist;
            double wz = camPos.z + cz * candDist;
            float sw = SkyMoodController.getStormWeightAt(wx, wz);
            if (sw >= 0.48f) {
                yaw = candYaw;
                dist = candDist;
                dirX = cx;
                dirZ = cz;
                spawnX = wx;
                spawnZ = wz;
                localStorm = sw;
                found = true;
                break;
            }
        }
        if (!found) {
            return;
        }
        float thick = Math.max(400.0f, cloudTopY - cloudBaseY);

        slot.active = true;
        slot.worldX = spawnX;
        slot.worldY = cloudBaseY + thick * (0.14f + RNG.nextFloat() * 0.42f);
        slot.worldZ = spawnZ;
        slot.radius = 2200.0f + RNG.nextFloat() * 1900.0f;
        slot.ageSec = 0.0f;
        slot.doubleFlash = RNG.nextFloat() < 0.56f;
        slot.durationSec = slot.doubleFlash
                ? (0.85f + RNG.nextFloat() * 0.50f)
                : (0.48f + RNG.nextFloat() * 0.36f);
        slot.strength = (0.85f + RNG.nextFloat() * 0.40f) * Mth.clamp(localStorm, 0.55f, 1.0f);
        slot.flickerSeed = RNG.nextFloat() * 62.8f;
        slot.currentPower = 0.0f;

        // 模拟光快声慢：先在乌云墙里闪光，再滚来低沉“咕噜咕噜”的闷雷
        float soundScale = (vanillaThunder > 0.25f) ? 0.58f : 1.0f;
        float distNorm = Mth.clamp((dist - 1800.0f) / 11000.0f, 0.0f, 1.0f);
        float delaySec = 0.72f + distNorm * 2.85f + RNG.nextFloat() * 0.45f;
        float volume = Mth.clamp(Mth.lerp(distNorm, 0.52f, 0.14f) * Math.max(wStorm, localStorm * 0.85f) * soundScale, 0.11f, 0.52f);
        float pitch = 0.50f + RNG.nextFloat() * 0.19f; // 明显压低音调成滚雷低频
        THUNDER_QUEUE.add(new PendingThunder(delaySec, dirX, dirZ, volume, pitch));

        // 较近且较强的双闪附加一记更低沉的远尾回响，拉长滚动“咕噜”余韵
        if (slot.doubleFlash && distNorm < 0.72f && vanillaThunder <= 0.25f) {
            float tailDelay = delaySec + 0.62f + RNG.nextFloat() * 0.48f;
            THUNDER_QUEUE.add(new PendingThunder(
                    tailDelay,
                    dirX, dirZ,
                    Math.max(0.10f, volume * 0.52f),
                    Math.max(0.45f, pitch - 0.08f)));
        }
    }

    private static float pulseBump(float t, float center, float width) {
        float x = (t - center) / width;
        return (float) Math.exp(-x * x);
    }

    public static float getRelX(int idx, Vec3 camPos) {
        LightningPulse p = PULSES[idx];
        return p.active ? (float) (p.worldX - camPos.x) : 0.0f;
    }

    public static float getWorldY(int idx) {
        LightningPulse p = PULSES[idx];
        return p.active ? (float) p.worldY : 0.0f;
    }

    public static float getRelZ(int idx, Vec3 camPos) {
        LightningPulse p = PULSES[idx];
        return p.active ? (float) (p.worldZ - camPos.z) : 0.0f;
    }

    public static float getRadius(int idx) {
        return PULSES[idx].radius;
    }

    public static float getPower(int idx) {
        LightningPulse p = PULSES[idx];
        return p.active ? p.currentPower : 0.0f;
    }

    public static float getGroundFlashPulse() {
        return groundFlashPulse;
    }
}
