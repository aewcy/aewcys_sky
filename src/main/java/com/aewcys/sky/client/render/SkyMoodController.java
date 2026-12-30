package com.aewcys.sky.client.render;

import com.aewcys.sky.api.SkyAtmosphereAPI;
import com.aewcys.sky.config.SkyConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.Random;

/**
 * 「平流锋面 / 行进气象带」云态调度器：
 * - 不再让整片天空原地同时渐变，而是在世界水平面上维护一条随风推进、边缘自然弯折的锋面；
 * - 旧气象云团顺风飘走，新气象从逆风天边推过来，晴→雨前缘自动涌起「排云异兆」滚云脊；
 * - 统一管理连续风程偏移（云层、巨塔云、高空卷云、锋面方向同向联动），每次新锋面来袭小幅自然换风向；
 * - 区分「头顶本地权重」（控地面暗光/雨丝/雨雾）与「锋面整体乌云存在度」（控远处云墙内闷闪雷电）。
 */
public final class SkyMoodController {
    public enum CloudMood {
        AUTO("自动气象"),
        FAIR_SCATTERED("晴朗疏云"),
        CUMULUS_CONGESTUS("浓积云塔"),
        CIRRUS_FEATHER("毛卷云"),
        WAVE_OMEN("排云异兆"),
        STORM_BREAK("破光雷暴"),
        POST_RAIN("雨后初霁"),
        OVERCAST("纯阴天");

        public final String labelZh;

        CloudMood(String labelZh) {
            this.labelZh = labelZh;
        }
    }

    private static final float PI = (float) Math.PI;
    private static final float FRONT_BASE_START = -16500.0f;
    private static final float FRONT_BASE_END = 17500.0f;
    private static final float FRONT_TOWER_START = -21000.0f;
    private static final float FRONT_TOWER_END = 22000.0f;
    private static final float FRONT_HALF_WIDTH = 3200.0f;

    private static final float AUTO_CROSS_SECONDS = 50.0f;     // 自然天气 ~50s 横穿整片天（~24s 推到头顶）
    private static final float MANUAL_CROSS_SECONDS = 13.5f;   // F8 手动预览 ~13.5s 利落看完整条锋面
    private static final float CALM_WIND_MPS = 14.0f;
    private static final float AUTO_FRONT_WIND_MPS = 64.0f;
    private static final float MANUAL_FRONT_WIND_MPS = 120.0f;

    private static final Random RNG = new Random();

    // 顺风侧（旧气象，正在飘走）与逆风侧（新气象，正在推来）的 7 态权重
    // 索引：0=FAIR, 1=CONGESTUS, 2=CIRRUS, 3=WAVE, 4=STORM, 5=POST_RAIN, 6=OVERCAST
    private static final float[] prevWeights = {1, 0, 0, 0, 0, 0, 0};
    private static final float[] nextWeights = {1, 0, 0, 0, 0, 0, 0};
    private static final float[] localWeights = {1, 0, 0, 0, 0, 0, 0};
    private static final float[] tempTargetWeights = new float[7];

    private static CloudMood prevMood = CloudMood.FAIR_SCATTERED;
    private static CloudMood nextMood = CloudMood.FAIR_SCATTERED;
    private static CloudMood pendingMood = null;
    private static boolean pendingIsManual = false;

    // 锋面几何状态（世界锚点双精度存储，上传 shader 时转为相机相对坐标，杜绝远坐标抖动）
    private static boolean frontActive = false;
    private static boolean frontRetreating = false;
    private static boolean frontIsManual = false;
    private static double frontAnchorX = 0.0;
    private static double frontAnchorZ = 0.0;
    private static float frontStart = FRONT_BASE_START;
    private static float frontEnd = FRONT_BASE_END;
    private static float frontDist = FRONT_BASE_END;

    // 连续风向与风程累积（单位：米，所有云层严格沿着 +windDir 方向前进）
    private static float currentWindAngle = 0.28f;
    private static float targetWindAngle = 0.28f;
    private static float frontDirX = (float) Math.cos(0.28);
    private static float frontDirZ = (float) Math.sin(0.28);
    private static float currentWindSpeedMps = CALM_WIND_MPS;
    private static double windOffsetX = 0.0;
    private static double windOffsetZ = 0.0;
    private static double towerOffsetX = 0.0;
    private static double towerOffsetZ = 0.0;
    private static double cirrusOffsetX = 0.0;
    private static double cirrusOffsetZ = 0.0;

    private static float prevRain = 0.0f;
    private static float slowRain = 0.0f;
    private static float postRainTimerSec = 0.0f;
    private static long lastNanos = 0L;
    private static float localFrontMix = 1.0f;

    private static boolean extActive = false;
    private static CloudMood currentTarget = CloudMood.FAIR_SCATTERED;

    private SkyMoodController() {
    }

    public static void reset() {
        setWeights(prevWeights, CloudMood.FAIR_SCATTERED);
        setWeights(nextWeights, CloudMood.FAIR_SCATTERED);
        setWeights(localWeights, CloudMood.FAIR_SCATTERED);
        prevMood = CloudMood.FAIR_SCATTERED;
        nextMood = CloudMood.FAIR_SCATTERED;
        pendingMood = null;
        pendingIsManual = false;
        frontActive = false;
        frontRetreating = false;
        frontIsManual = false;
        frontAnchorX = 0.0;
        frontAnchorZ = 0.0;
        frontStart = FRONT_BASE_START;
        frontEnd = FRONT_BASE_END;
        frontDist = FRONT_BASE_END;
        currentWindAngle = 0.28f;
        targetWindAngle = 0.28f;
        frontDirX = (float) Math.cos(currentWindAngle);
        frontDirZ = (float) Math.sin(currentWindAngle);
        currentWindSpeedMps = CALM_WIND_MPS;
        windOffsetX = 0.0;
        windOffsetZ = 0.0;
        towerOffsetX = 0.0;
        towerOffsetZ = 0.0;
        cirrusOffsetX = 0.0;
        cirrusOffsetZ = 0.0;
        prevRain = 0.0f;
        slowRain = 0.0f;
        postRainTimerSec = 0.0f;
        lastNanos = 0L;
        localFrontMix = 1.0f;
        extActive = false;
        currentTarget = CloudMood.FAIR_SCATTERED;
    }

    /**
     * 每帧在 AFTER_SKY 阶段调用一次，推进连续风程与行进气象锋面。
     */
    public static void update(ClientLevel level, Vec3 camPos, float partialTick, boolean paused) {
        long now = System.nanoTime();
        if (paused) {
            lastNanos = now;
            return;
        }
        float dt = (lastNanos == 0L) ? 0.016f : Mth.clamp((now - lastNanos) / 1_000_000_000.0f, 0.001f, 0.25f);
        lastNanos = now;

        float rain = level.getRainLevel(partialTick);
        float thunder = level.getThunderLevel(partialTick);
        slowRain = Mth.lerp(1.0f - (float) Math.exp(-dt * 0.8), slowRain, rain);
        boolean rainFalling = (rain < slowRain - 0.015f) && (rain < 0.60f);

        if (prevRain > 0.30f && rain < 0.08f) {
            postRainTimerSec = 90.0f;
        }
        if (rain > 0.20f) {
            postRainTimerSec = 0.0f;
        } else if (postRainTimerSec > 0.0f) {
            postRainTimerSec = Math.max(0.0f, postRainTimerSec - dt);
        }
        prevRain = rain;

        SkyConfig cfg = SkyConfig.get();
        CloudMood override = (cfg.cloudMoodOverride == null) ? CloudMood.AUTO : cfg.cloudMoodOverride;
        boolean isManual = (override != CloudMood.AUTO);

        CloudMood desiredMood;
        if (isManual) {
            desiredMood = override;
        } else {
            // 起雨时直接发起「破光雷暴」锋面——锋面前缘在着色器中会自动涌出「排云异兆」滚云脊
            if (thunder > 0.12f || (rain >= 0.18f && !rainFalling)) {
                desiredMood = CloudMood.STORM_BREAK;
            } else if (postRainTimerSec > 0.0f || (rain >= 0.04f && rainFalling)) {
                desiredMood = CloudMood.POST_RAIN;
            } else {
                // 晴朗周期：约 2 分钟一段节奏，交替推出疏云、独峰巨云、毛卷云与偶发纯阴天
                double cycle = (level.getGameTime() + partialTick) / 2400.0;
                float waveA = (float) Math.sin(cycle * 1.15);
                float waveB = (float) Math.sin(cycle * 0.43 + 1.9);
                if (waveB > 0.85f) {
                    desiredMood = CloudMood.OVERCAST;
                } else if (waveA > 0.45f) {
                    desiredMood = CloudMood.CUMULUS_CONGESTUS;
                } else if (waveA < -0.68f) {
                    desiredMood = CloudMood.CIRRUS_FEATHER;
                } else {
                    desiredMood = CloudMood.FAIR_SCATTERED;
                }
            }
        }

        // 预留外部零依赖接口（如未来修仙渡劫异象）
        String extMoodName = SkyAtmosphereAPI.getExternalMoodName();
        float extBlend = SkyAtmosphereAPI.getExternalMoodBlend();
        boolean hasExt = (extMoodName != null && extBlend > 0.18f);
        if (hasExt) {
            desiredMood = parseMoodOrDefault(extMoodName, CloudMood.STORM_BREAK);
            isManual = false;
        }
        extActive = hasExt;
        currentTarget = desiredMood;

        requestMoodTransition(desiredMood, camPos, isManual);

        // 推进锋面位置
        if (frontActive) {
            float totalSpan = Math.max(1000.0f, frontEnd - frontStart);
            float baseCrossSec = frontIsManual ? MANUAL_CROSS_SECONDS : AUTO_CROSS_SECONDS;
            // 有排队下一段气象时适度加快收尾，避免长时间积压
            float speedBoost = (pendingMood != null) ? 1.85f : 1.0f;
            float speed = (totalSpan / baseCrossSec) * speedBoost;
            if (frontRetreating) {
                frontDist -= speed * dt;
                if (frontDist <= frontStart) {
                    finishFront(prevMood, camPos);
                }
            } else {
                frontDist += speed * dt;
                if (frontDist >= frontEnd) {
                    finishFront(nextMood, camPos);
                }
            }
        }

        // 平滑旋转实际云层风向与增减风速（绝不让云团瞬间跳向或倒退）
        float angleDiff = wrapAngleRad(targetWindAngle - currentWindAngle);
        currentWindAngle += angleDiff * (1.0f - (float) Math.exp(-dt * 0.65));

        float desiredWindMps = CALM_WIND_MPS;
        if (frontActive) {
            desiredWindMps = frontIsManual ? MANUAL_FRONT_WIND_MPS : AUTO_FRONT_WIND_MPS;
            if (frontRetreating) {
                desiredWindMps *= 0.65f;
            }
        }
        currentWindSpeedMps = Mth.lerp(1.0f - (float) Math.exp(-dt * 0.9), currentWindSpeedMps, desiredWindMps);

        double speedScale = Math.max(0.0, cfg.cloudSpeed);
        double vx = Math.cos(currentWindAngle) * currentWindSpeedMps * speedScale;
        double vz = Math.sin(currentWindAngle) * currentWindSpeedMps * speedScale;
        windOffsetX += vx * dt;
        windOffsetZ += vz * dt;
        towerOffsetX += vx * 0.65 * dt;
        towerOffsetZ += vz * 0.65 * dt;
        cirrusOffsetX += vx * 1.18 * dt;
        cirrusOffsetZ += vz * 1.18 * dt;

        // 计算玩家头顶正上方的本地 6 态权重（驱动地面暗光、雨丝与雨雾）
        recomputeLocalWeights(camPos);
    }

    private static void requestMoodTransition(CloudMood desiredMood, Vec3 camPos, boolean isManual) {
        if (!frontActive) {
            if (desiredMood != nextMood) {
                launchFront(nextMood, desiredMood, camPos, isManual);
            }
            return;
        }

        // 正在推向 desiredMood：若原先在撤退则重新向前推进；手动切换可提速
        if (desiredMood == nextMood) {
            frontRetreating = false;
            if (isManual) {
                frontIsManual = true;
            }
            pendingMood = null;
            return;
        }

        // 目标翻回旧气象：如果新锋面还没越过头顶（或者刚开始不久），直接平滑退回逆风天边！
        if (desiredMood == prevMood && frontDist <= 1200.0f) {
            frontRetreating = true;
            if (isManual) {
                frontIsManual = true;
            }
            pendingMood = null;
            return;
        }

        // 新锋面还在远端天边刚冒头时，直接替换即将抵达的目标气象，无任何跳变
        if (!frontRetreating && frontDist < frontStart + 2800.0f) {
            nextMood = desiredMood;
            setWeights(nextWeights, desiredMood);
            frontIsManual = isManual;
            pendingMood = null;
            return;
        }

        // 否则排队，当前锋面利落收尾后立刻从逆风推出下一道气象
        pendingMood = desiredMood;
        pendingIsManual = isManual;
        if (isManual) {
            frontIsManual = true;
        }
    }

    private static void launchFront(CloudMood from, CloudMood to, Vec3 camPos, boolean isManual) {
        prevMood = from;
        nextMood = to;
        setWeights(prevWeights, from);
        setWeights(nextWeights, to);
        frontActive = true;
        frontRetreating = false;
        frontIsManual = isManual;
        frontAnchorX = camPos.x;
        frontAnchorZ = camPos.z;

        boolean involvesTower = (from == CloudMood.CUMULUS_CONGESTUS || to == CloudMood.CUMULUS_CONGESTUS);
        frontStart = involvesTower ? FRONT_TOWER_START : FRONT_BASE_START;
        frontEnd = involvesTower ? FRONT_TOWER_END : FRONT_BASE_END;
        frontDist = frontStart;

        // 每逢新气象锋面来袭，风向在 ±28° 范围内小幅自然偏转，并与云层/卷云/锋面推进同向联动
        float shiftRad = (RNG.nextFloat() - 0.5f) * 0.98f;
        targetWindAngle = wrapAngleRad(targetWindAngle + shiftRad);
        frontDirX = (float) Math.cos(targetWindAngle);
        frontDirZ = (float) Math.sin(targetWindAngle);
    }

    private static void finishFront(CloudMood settledMood, Vec3 camPos) {
        prevMood = settledMood;
        nextMood = settledMood;
        setWeights(prevWeights, settledMood);
        setWeights(nextWeights, settledMood);
        frontActive = false;
        frontRetreating = false;
        frontDist = frontEnd;
        localFrontMix = 1.0f;

        if (pendingMood != null && pendingMood != settledMood) {
            CloudMood next = pendingMood;
            boolean manual = pendingIsManual;
            pendingMood = null;
            pendingIsManual = false;
            launchFront(settledMood, next, camPos, manual);
        } else {
            pendingMood = null;
        }
    }

    private static void recomputeLocalWeights(Vec3 camPos) {
        if (!frontActive) {
            System.arraycopy(nextWeights, 0, localWeights, 0, 7);
            localFrontMix = 1.0f;
            return;
        }
        double camAlong = (camPos.x - frontAnchorX) * frontDirX + (camPos.z - frontAnchorZ) * frontDirZ;
        float signedDist = (float) (camAlong - frontDist);
        float f = 1.0f - smoothstep(-FRONT_HALF_WIDTH, FRONT_HALF_WIDTH, signedDist);
        localFrontMix = f;
        mixMoodWeights(prevWeights, nextWeights, f, localWeights);
    }

    private static void mixMoodWeights(float[] a, float[] b, float f, float[] out) {
        for (int i = 0; i < 7; i++) {
            out[i] = Mth.lerp(f, a[i], b[i]);
        }
        // 晴 -> 雷暴前缘自动补上「排云异兆」滚云脊，和着色器口径一致
        float stormDelta = Math.max(0.0f, b[4] - a[4]);
        if (stormDelta > 0.30f) {
            float lead = (float) Math.exp(-Math.pow((f - 0.30f) / 0.22f, 2.0)) * 0.58f * stormDelta;
            if (lead > 0.005f) {
                float keep = 1.0f - lead;
                for (int i = 0; i < 7; i++) {
                    out[i] *= keep;
                }
                out[3] += lead;
            }
        }
        float sum = 0.0f;
        for (int i = 0; i < 7; i++) {
            sum += out[i];
        }
        if (sum > 1e-4f) {
            for (int i = 0; i < 7; i++) {
                out[i] /= sum;
            }
        }
    }

    private static void setWeights(float[] out, CloudMood mood) {
        for (int i = 0; i < 7; i++) {
            out[i] = 0.0f;
        }
        int idx = switch (mood) {
            case CUMULUS_CONGESTUS -> 1;
            case CIRRUS_FEATHER -> 2;
            case WAVE_OMEN -> 3;
            case STORM_BREAK -> 4;
            case POST_RAIN -> 5;
            case OVERCAST -> 6;
            default -> 0;
        };
        out[idx] = 1.0f;
    }

    private static CloudMood parseMoodOrDefault(String name, CloudMood fallback) {
        return switch (name) {
            case "FAIR_SCATTERED" -> CloudMood.FAIR_SCATTERED;
            case "CUMULUS_CONGESTUS" -> CloudMood.CUMULUS_CONGESTUS;
            case "CIRRUS_FEATHER" -> CloudMood.CIRRUS_FEATHER;
            case "WAVE_OMEN" -> CloudMood.WAVE_OMEN;
            case "STORM_BREAK" -> CloudMood.STORM_BREAK;
            case "POST_RAIN" -> CloudMood.POST_RAIN;
            case "OVERCAST" -> CloudMood.OVERCAST;
            default -> fallback;
        };
    }

    private static float wrapAngleRad(float a) {
        while (a > PI) a -= PI * 2.0f;
        while (a < -PI) a += PI * 2.0f;
        return a;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Mth.clamp((x - edge0) / Math.max(1e-4f, edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * 评估世界水平点 (worldX, worldZ) 处的黑云雷暴权重（供云内闪电严格锚定在乌云那一侧）。
     */
    public static float getStormWeightAt(double worldX, double worldZ) {
        if (!frontActive) {
            return nextWeights[4];
        }
        double along = (worldX - frontAnchorX) * frontDirX + (worldZ - frontAnchorZ) * frontDirZ;
        float signedDist = (float) (along - frontDist);
        float f = 1.0f - smoothstep(-FRONT_HALF_WIDTH, FRONT_HALF_WIDTH, signedDist);
        mixMoodWeights(prevWeights, nextWeights, f, tempTargetWeights);
        return tempTargetWeights[4];
    }

    /**
     * 视野内是否存在值得生成云内闷闪的雷暴区域（含远端逼近中/退走中的黑云雨墙）。
     */
    public static float getStormPresence() {
        if (!frontActive) {
            return nextWeights[4];
        }
        return Math.max(localWeights[4], Math.max(prevWeights[4], nextWeights[4]) * 0.88f);
    }

    public static CloudMood getCurrentEffectiveMood() { return currentTarget; }
    public static boolean isFrontActive() { return frontActive; }
    public static boolean isExternalMoodActive() { return extActive; }

    // 玩家头顶正上方的本地 6 态权重（驱动地面暗光、雨雾、雨丝）
    public static float getWFair() { return localWeights[0]; }
    public static float getWCongestus() { return localWeights[1]; }
    public static float getWCirrus() { return localWeights[2]; }
    public static float getWWave() { return localWeights[3]; }
    public static float getWStorm() { return localWeights[4]; }
    public static float getWPostRain() { return localWeights[5]; }
    public static float getWOvercast() { return localWeights[6]; }
    public static float getLocalFrontMix() { return localFrontMix; }

    // 着色器锋面参数导出
    public static float getPrevWeight(int idx) { return prevWeights[idx]; }
    public static float getNextWeight(int idx) { return nextWeights[idx]; }
    public static float getFrontDirX() { return frontDirX; }
    public static float getFrontDirZ() { return frontDirZ; }
    public static float getFrontDist() { return frontDist; }
    public static float getFrontHalfWidth() { return frontActive ? FRONT_HALF_WIDTH : 0.0f; }
    public static float getFrontOriginRelX(Vec3 camPos) { return (float) (frontAnchorX - camPos.x); }
    public static float getFrontOriginRelZ(Vec3 camPos) { return (float) (frontAnchorZ - camPos.z); }

    // 连续风程偏移（世界米，向 +windDir 正向飘移）
    public static float getWindOffsetX() { return (float) windOffsetX; }
    public static float getWindOffsetZ() { return (float) windOffsetZ; }
    public static float getTowerOffsetX() { return (float) towerOffsetX; }
    public static float getTowerOffsetZ() { return (float) towerOffsetZ; }
    public static float getCirrusOffsetX() { return (float) cirrusOffsetX; }
    public static float getCirrusOffsetZ() { return (float) cirrusOffsetZ; }
}
