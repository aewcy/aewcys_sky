#version 330 core

in vec2 vUv;
out vec4 fragColor;

uniform sampler3D uBaseShape3D;   // 128³: R=Perlin-Worley, G/B/A=Worley FBM
uniform sampler3D uDetail3D;      // 64³:  R/G/B=高频反向 Worley 菜花圆包
uniform sampler2D uWeatherMap;    // 256²: R=宏观云群, G=云型高度, B=厚度湿度
uniform sampler2D uSceneDepth;

uniform mat4 uInvProj;
uniform mat4 uInvView;
uniform vec3 uCameraPos;
uniform float uTime;
uniform float uSunAngle;
uniform float uRain;

uniform float uPlanetRadius;      // 260000m（平视近乎平行）
uniform float uCloudBaseY;        // 默认 1050m
uniform float uCloudTopY;         // 默认 2650m（1600m 宏伟空间）

uniform float uDensity;
uniform float uCoverage;
uniform float uCloudSpeed;
uniform float uDetailErosion;
uniform float uSilverLining;
uniform float uEasternTint;
uniform float uCirrusStrength;
uniform float uHideGround;

// 平流锋面双态气象权重：A=(晴空万里, 独峰巨云, 毛卷云, 排云异兆), B=(黑云雷暴, 雨后初霁, 纯阴天)
uniform vec4 uPrevMoodA;
uniform vec3 uPrevMoodB;
uniform vec4 uNextMoodA;
uniform vec3 uNextMoodB;
uniform vec4 uFrontDirPos;      // xy=风向单位向量, z=锋面相对锚点距离, w=半带宽(<=1 表示稳定态)
uniform vec2 uFrontOriginRelXZ; // 世界锚点 - 相机XZ
uniform vec2 uWindOffset;       // 连续风程累计位移（世界米，向 +windDir 飘移）
uniform vec2 uTowerOffset;      // 巨塔云连续风程位移（0.65x）
uniform vec2 uCirrusOffset;     // 高空卷云连续风程位移（1.18x）

// 雷暴期云内三维雷电闪光槽位：xyz=(相机相对X, 世界Y, 相机相对Z), w=散射半径
uniform vec4 uLightningPos0;
uniform vec4 uLightningPos1;
uniform vec2 uLightningPower;

uniform float uExternalMoodBlend;
uniform vec3 uExternalMoodTint;
uniform float uExternalDensityBoost;

uniform int uPrimarySteps;
uniform int uLightSteps;

const float PI = 3.14159265;
const float MASSIF_CELL = 20000.0; // 棋盘错落大格 -> 最近巨云群间距 ~28km，保证单侧巨云+大片留白

float remap(float v, float lo, float hi, float nlo, float nhi) {
    return nlo + (v - lo) / max(1e-5, hi - lo) * (nhi - nlo);
}

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float interleavedNoise(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

vec3 acesSoft(vec3 x) {
    x = max(x, vec3(0.0));
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

float hgPhase(float cosTheta, float g) {
    float g2 = g * g;
    return (1.0 - g2) / (4.0 * PI * pow(max(0.001, 1.0 + g2 - 2.0 * g * cosTheta), 1.5));
}

float dualLobePhase(float cosTheta, float forwardBoost) {
    float fwd = hgPhase(cosTheta, 0.78) * forwardBoost;
    float back = hgPhase(cosTheta, -0.32);
    return mix(back, fwd, 0.66);
}

bool intersectSphere(vec3 ro, vec3 rd, vec3 center, float radius, out float t0, out float t1) {
    vec3 oc = ro - center;
    float b = dot(oc, rd);
    float c = dot(oc, oc) - radius * radius;
    float disc = b * b - c;
    if (disc < 0.0) return false;
    float s = sqrt(disc);
    t0 = -b - s;
    t1 = -b + s;
    return t1 > 0.0;
}

float cloudHeightGradient(float lh, float cloudType) {
    float fairPuff = smoothstep(0.0, 0.20, lh) * smoothstep(1.0, 0.36, lh);
    float cumulusTower = smoothstep(0.0, 0.11, lh) * smoothstep(1.0, 0.56, lh);
    float massif = smoothstep(0.0, 0.05, lh) * smoothstep(1.0, 0.78, lh);

    float wSmall = 1.0 - clamp(cloudType * 2.0, 0.0, 1.0);
    float wMassif = clamp((cloudType - 0.5) * 2.0, 0.0, 1.0);
    float wCum = 1.0 - wSmall - wMassif;
    return fairPuff * wSmall + cumulusTower * wCum + massif * wMassif;
}

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / max(1e-4, k), 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float sdEllipsoidFast(vec3 p, vec3 r) {
    float k0 = length(p / r);
    if (k0 < 1e-4) return -min(r.x, min(r.y, r.z));
    float k1 = length(p / (r * r));
    return k0 * (k0 - 1.0) / max(1e-5, k1);
}

vec2 massifCenterForCell(vec2 c, vec2 drift) {
    vec2 jitter = vec2(hash21(c + 5.1), hash21(c + 29.7)) - 0.5;
    return (c + vec2(0.5) + jitter * 0.34) * MASSIF_CELL + drift;
}

// 评估单座不对称巨云山系骨架（随机主峰形态/偏置肩岭/基座高度/周围破散裙云）
float evalMassifSdf(
        vec2 c, vec2 center, vec2 worldXZ, float heightWorld, float rIn, float rOut,
        out float outTowerH, out float outTowerBaseY, out float outPuffMask) {
    vec2 rel = worldXZ - center;
    float dist2D = length(rel);
    float layerH = max(500.0, rOut - rIn);
    outPuffMask = 0.0;
    outTowerH = 0.0;
    outTowerBaseY = uCloudBaseY;

    if (dist2D > 4700.0) {
        return dist2D - 3650.0;
    }

    float hArch = hash21(c + 83.7);
    float hSide = hash21(c + 19.3) * 2.0 - 1.0;
    float scaleX = mix(0.88, 1.32, hash21(c + 43.1));
    float scaleZ = mix(0.76, 1.18, hash21(c + 57.9));
    float baseY = uCloudBaseY + mix(-20.0, min(190.0, layerH * 0.14), hash21(c + 71.9));
    float tSpan = layerH * mix(0.76, 0.94, hash21(c + 97.3));
    outTowerBaseY = baseY;

    float ang = hash21(c + 31.7) * 6.2831853;
    float ca = cos(ang);
    float sa = sin(ang);
    vec3 lp = vec3(rel.x * ca - rel.y * sa, heightWorld - baseY, rel.x * sa + rel.y * ca);
    float hNormLocal = lp.y / max(100.0, tSpan);
    // 随海拔受高空风切变微倾，形态自然挺拔
    lp.x -= clamp(hNormLocal, 0.0, 1.25) * mix(160.0, 340.0, hash21(c + 11.4));

    float k = 240.0;
    float sAvg = 0.5 * (scaleX + scaleZ);
    // 宽阔不对称底座 + 阶梯肩岭 + 主峰塔冠（随 hArch 出现单侧大翅/双峰错落/巍峨孤峰）
    float wingShift = (hSide >= 0.0 ? 1.0 : -1.0) * mix(920.0, 1480.0, hArch) * scaleX;
    float oppShift = -wingShift * mix(0.55, 0.88, hash21(c + 61.2));

    float d = sdEllipsoidFast(
            lp - vec3(0.0, 0.16 * tSpan, 0.0),
            vec3(1580.0 * scaleX, 0.24 * tSpan, 1340.0 * scaleZ));
    d = smin(d, sdEllipsoidFast(
            lp - vec3(wingShift * 0.24, 0.42 * tSpan, -60.0 * hSide),
            vec3(1080.0 * scaleX, 0.36 * tSpan, 940.0 * scaleZ)), k);
    d = smin(d, sdEllipsoidFast(
            lp - vec3(wingShift * 0.36, 0.68 * tSpan, 90.0 * hSide),
            vec3(720.0 * sAvg, 0.29 * tSpan, 670.0 * sAvg)), k * 0.9);
    d = smin(d, sdEllipsoidFast(
            lp - vec3(wingShift * 0.40 + 130.0 * hSide, 0.86 * tSpan, 40.0),
            vec3(460.0 * sAvg, 0.21 * tSpan, 430.0 * sAvg)), k * 0.78);
    // 强不对称主侧肩峰
    d = smin(d, sdEllipsoidFast(
            lp - vec3(wingShift, 0.29 * tSpan, 170.0 * scaleZ),
            vec3(960.0 * scaleX, 0.30 * tSpan, 780.0 * scaleZ)), k);
    // 另一侧较矮副肩（部分种子较高形成双峰）
    float twinH = mix(0.24, 0.56, smoothstep(0.52, 0.95, hArch));
    d = smin(d, sdEllipsoidFast(
            lp - vec3(oppShift, twinH * tSpan, -180.0 * scaleZ),
            vec3(820.0 * scaleX, mix(0.24, 0.34, hArch) * tSpan, 700.0 * scaleZ)), k);
    // 前后纵深肩包，确保从任何角度绕飞都有真实厚度
    d = smin(d, sdEllipsoidFast(
            lp - vec3(140.0, 0.34 * tSpan, 680.0 * scaleZ),
            vec3(780.0 * scaleX, 0.29 * tSpan, 650.0 * scaleZ)), k);
    d = smin(d, sdEllipsoidFast(
            lp - vec3(-210.0, 0.30 * tSpan, -610.0 * scaleZ),
            vec3(720.0 * scaleX, 0.26 * tSpan, 610.0 * scaleZ)), k);

    // 底部与翼侧的 3 团破散小裙云（衬托主塔巍峨，破除“浮空孤包”塑料感）
    float scud1 = sdEllipsoidFast(
            lp - vec3(wingShift * 1.48, 0.08 * tSpan, 310.0),
            vec3(540.0, 0.11 * tSpan, 390.0));
    float scud2 = sdEllipsoidFast(
            lp - vec3(oppShift * 1.42, 0.06 * tSpan, -240.0),
            vec3(490.0, 0.095 * tSpan, 350.0));
    float scud3 = sdEllipsoidFast(
            lp - vec3(wingShift * 0.18, 0.05 * tSpan, 1340.0 * scaleZ),
            vec3(460.0, 0.085 * tSpan, 340.0));
    float dScud = min(min(scud1, scud2), scud3);
    if (dScud < d) {
        d = dScud;
        outPuffMask = 1.0;
    }

    outTowerH = clamp(hNormLocal, 0.0, 1.0);
    return d;
}

void evalLocalMood(vec2 relXZ, vec2 worldXZ, out vec4 moodA, out vec3 moodB) {
    if (uFrontDirPos.w <= 1.0) {
        moodA = uNextMoodA;
        moodB = uNextMoodB;
        return;
    }
    float along = dot(relXZ - uFrontOriginRelXZ, uFrontDirPos.xy);
    // 随风移动的低频弯折锋面边线（±2200m），告别生硬直线切屏
    float edgeA = texture(uWeatherMap, (worldXZ - uWindOffset) * 0.000020 + vec2(0.19, 0.73)).r - 0.5;
    float edgeB = texture(uWeatherMap, (worldXZ - uWindOffset) * 0.000055 + vec2(0.61, 0.13)).g - 0.5;
    float signedDist = (along + edgeA * 3200.0 + edgeB * 1300.0) - uFrontDirPos.z;
    float f = 1.0 - smoothstep(-uFrontDirPos.w, uFrontDirPos.w, signedDist);
    moodA = mix(uPrevMoodA, uNextMoodA, f);
    moodB = mix(uPrevMoodB, uNextMoodB, f);
    // 晴 -> 雷暴前缘自动涌出「排云异兆」滚云脊
    float stormDelta = max(0.0, uNextMoodB.x - uPrevMoodB.x);
    if (stormDelta > 0.30) {
        float lead = exp(-pow((f - 0.30) / 0.22, 2.0)) * 0.58 * stormDelta;
        if (lead > 0.005) {
            float keep = 1.0 - lead;
            moodA *= keep;
            moodB *= keep;
            moodA.w += lead;
        }
    }
    float s = moodA.x + moodA.y + moodA.z + moodA.w + moodB.x + moodB.y + moodB.z;
    if (s > 1e-4) {
        moodA /= s;
        moodB /= s;
    }
}

float heroTowerSdf(
        vec2 worldXZ, float heightWorld, float rIn, float rOut,
        out float outTowerH, out float outTowerBaseY,
        out vec2 outCell, out vec2 outCenter, out float outPuffMask) {
    vec2 drift = uTowerOffset;
    vec2 gridPos = (worldXZ - drift) / MASSIF_CELL;
    vec2 baseCell = floor(gridPos);
    vec2 fracPos = fract(gridPos);
    int ox = (fracPos.x < 0.5) ? -1 : 1;
    int oz = (fracPos.y < 0.5) ? -1 : 1;

    float best = 1e6;
    outTowerH = 0.0;
    outTowerBaseY = uCloudBaseY;
    outCell = vec2(0.0);
    outCenter = vec2(0.0);
    outPuffMask = 0.0;

    for (int j = 0; j < 2; j++) {
        int dz = (j == 0) ? 0 : oz;
        for (int i = 0; i < 2; i++) {
            int dx = (i == 0) ? 0 : ox;
            vec2 c = baseCell + vec2(float(dx), float(dz));
            // 棋盘错落布局：保证站在世界任意处通常只在一侧看到 1 座庞然巨云，另一大半天际彻底空旷
            if (mod(c.x + c.y, 2.0) > 0.5) continue;

            vec2 center = massifCenterForCell(c, drift);
            float tH, tBaseY, pMask;
            float d = evalMassifSdf(c, center, worldXZ, heightWorld, rIn, rOut, tH, tBaseY, pMask);
            if (d < best) {
                best = d;
                outTowerH = tH;
                outTowerBaseY = tBaseY;
                outCell = c;
                outCenter = center;
                outPuffMask = pMask;
            }
        }
    }
    return best;
}

// 4 级真异频菜花雕刻 + 柔和雾气边缘（无塑料硬切、无爆白实墙）
float carveMassifDensity(
        float sdf, vec2 worldXZ, float heightWorld, float h,
        float towerH, float tBaseY, float puffMask, bool includeDetail) {
    vec3 pW = vec3(worldXZ.x - uTowerOffset.x, heightWorld, worldXZ.y - uTowerOffset.y);

    // 4 个真正分离的空间尺度：大肩穹(~735m) → 中圆包(~350m) → 菜花瓣(~238m/64³) → 细棉边(~65m)
    float b1 = pow(clamp(texture(uBaseShape3D, pW * 0.00034 + vec3(0.11, 0.07, 0.23)).g, 0.0, 1.0), 0.85);
    float b2 = pow(clamp(texture(uBaseShape3D, pW * 0.00072 + vec3(0.37, 0.19, 0.51)).b, 0.0, 1.0), 0.88);
    float b3 = includeDetail ? texture(uDetail3D, pW * 0.00105 - vec3(0.13, 0.41, 0.07)).r : 0.5;
    float b4 = includeDetail ? texture(uDetail3D, pW * 0.00190 + vec3(0.61, 0.29, 0.17)).g : 0.5;

    float sideMask = smoothstep(0.0, 0.16, towerH);
    float billowDisp = (b1 - 0.42) * 290.0
                     + (b2 - 0.46) * 165.0
                     + (b3 - 0.48) * 95.0
                     + (b4 - 0.50) * 42.0;
    billowDisp *= mix(0.28, 1.0, sideMask) * mix(1.0, 0.65, puffMask);

    // 不规则起伏的凝结底面（告别笔直玻璃刀切线）
    float baseRipple = (b1 - 0.5) * 95.0 + (b2 - 0.5) * 60.0;
    float baseCut = (tBaseY + 35.0 - puffMask * 55.0) - heightWorld - baseRipple;
    float dFinal = max(sdf - billowDisp, baseCut);

    // 宽过渡柔和雾边（190m 渐进），再对外缘轻雕棉絮绒毛
    float dens = smoothstep(82.0, -108.0, dFinal);
    if (dens <= 0.002) return 0.0;

    if (includeDetail) {
        float wispErode = (1.0 - b4) * 0.36 * (1.0 - smoothstep(0.18, 0.85, dens) * 0.62);
        dens = clamp(remap(dens, wispErode, 1.0, 0.0, 1.0), 0.0, 1.0);
    }
    dens *= smoothstep(1.0, 0.92, h);
    return dens * mix(1.15, 0.72, puffMask) * uDensity;
}

float sampleHeroTower(
        vec3 localPos, vec3 planetCenter, float rIn, float rOut,
        bool includeDetail, out float outEnvDist, out float outTowerH,
        out vec2 outCell, out vec2 outCenter) {
    float dist = length(localPos - planetCenter);
    float h = (dist - rIn) / max(1.0, rOut - rIn);
    if (h <= 0.0 || h >= 1.0) {
        outEnvDist = 300.0;
        outTowerH = 0.0;
        outCell = vec2(0.0);
        outCenter = vec2(0.0);
        return 0.0;
    }

    vec2 worldXZ = localPos.xz + uCameraPos.xz;
    float heightWorld = dist - uPlanetRadius;
    float tBaseY, puffMask;
    float sdf = heroTowerSdf(worldXZ, heightWorld, rIn, rOut, outTowerH, tBaseY, outCell, outCenter, puffMask);
    outEnvDist = sdf - 490.0;
    if (outEnvDist > 0.0) {
        return 0.0;
    }
    return carveMassifDensity(sdf, worldXZ, heightWorld, h, outTowerH, tBaseY, puffMask, includeDetail);
}

// 阴影专用的单塔极速采样（跳过 2×2 邻格循环，只查命中的那一座巨云群）
float sampleHeroTowerSingle(
        vec3 localPos, vec3 planetCenter, float rIn, float rOut,
        vec2 cell, vec2 center, bool includeDetail) {
    float dist = length(localPos - planetCenter);
    float h = (dist - rIn) / max(1.0, rOut - rIn);
    if (h <= 0.0 || h >= 1.0) return 0.0;

    vec2 worldXZ = localPos.xz + uCameraPos.xz;
    float heightWorld = dist - uPlanetRadius;
    float tH, tBaseY, puffMask;
    float sdf = evalMassifSdf(cell, center, worldXZ, heightWorld, rIn, rOut, tH, tBaseY, puffMask);
    if (sdf > 490.0) return 0.0;
    return carveMassifDensity(sdf, worldXZ, heightWorld, h, tH, tBaseY, puffMask, includeDetail);
}

// 极轻量的低空零散小云（用来点缀晴空、反衬单侧巨云的庞大）
float sampleLowScatterPuffs(vec3 localPos, vec3 planetCenter, float rIn, float rOut, float strength) {
    float dist = length(localPos - planetCenter);
    float h = (dist - rIn) / max(1.0, rOut - rIn);
    if (h <= 0.01 || h >= 0.30) return 0.0;

    vec2 worldXZ = localPos.xz + uCameraPos.xz;
    float heightWorld = dist - uPlanetRadius;
    vec2 advXZ = worldXZ - uWindOffset;
    vec4 wS = texture(uWeatherMap, advXZ * 0.000105 + vec2(0.41, 0.23));
    vec4 wM = texture(uWeatherMap, (worldXZ - uWindOffset * 0.92) * 0.000048 + vec2(0.13, 0.77));
    float cov = smoothstep(0.46, 0.88, wS.r * 0.65 + wM.g * 0.35) * 0.62 * strength;
    if (cov <= 0.03) return 0.0;

    float baseH = 0.03 + wM.b * 0.11;
    float spanH = mix(0.16, 0.28, wS.g);
    float lh = (h - baseH) / max(0.08, spanH);
    if (lh <= 0.0 || lh >= 1.0) return 0.0;

    float hGrad = smoothstep(0.0, 0.20, lh) * smoothstep(1.0, 0.36, lh);
    vec3 p = vec3(advXZ.x, heightWorld, advXZ.y);
    float s = texture(uBaseShape3D, p * vec3(0.00046, 0.00058, 0.00046) + vec3(0.27, 0.09, 0.43)).r;
    // 与图 3 主塔保持同款双频菜花雕刻 + 外缘细绒毛，告别光滑小平饼
    float d1 = pow(clamp(texture(uDetail3D, p * 0.00105 - vec3(0.13, 0.41, 0.07)).r, 0.0, 1.0), 0.88);
    float d2 = texture(uDetail3D, p * 0.00195 + vec3(0.61, 0.29, 0.17)).g;
    float billow = ((d1 - 0.45) * 0.26 + (d2 - 0.48) * 0.16) * smoothstep(0.05, 0.32, lh);
    float shaped = clamp(s * hGrad + billow * smoothstep(0.06, 0.38, hGrad), 0.0, 1.0);
    float f = clamp(remap(shaped, 1.0 - cov, 1.0, 0.0, 1.0), 0.0, 1.0);
    float wispErode = (1.0 - d2) * 0.34 * (1.0 - smoothstep(0.18, 0.82, f) * 0.62);
    f = clamp(remap(f, wispErode, 1.0, 0.0, 1.0), 0.0, 1.0);
    return f * 1.08 * uDensity;
}

// 纯阴天（层积/高层云）专用轻量高细节采样：仅 3~4 次纹理采样，兼顾多层滚动云肚、透光银缝与低层碎云絮
float sampleOvercastDensity(
        vec2 worldXZ, float h, bool includeDetail, out float outThick) {
    outThick = 0.5;
    if (h <= 0.015 || h >= 0.86) return 0.0;

    vec2 advXZ = worldXZ - uWindOffset;
    // 大尺度域扭曲：让阴云长波自然盘绕铺向天边，告别死板平行条纹与平整灰纸
    vec2 oWarp = (texture(uWeatherMap, advXZ * 0.000024 + vec2(0.43, 0.29)).rg - 0.5) * 2100.0;
    vec2 op = advXZ + oWarp;
    // 略带风向拉伸的宽广层积云浪（从头顶一路透视堆叠到山脊地平线）
    float oA = texture(uBaseShape3D, vec3(op.x * 0.000088, 0.34, op.y * 0.000130)).r;
    float oB = texture(uBaseShape3D, vec3(op.x * 0.00023 + 0.31, 0.58, op.y * 0.00029 + 0.17)).r;
    float thickRaw = clamp(oA * 0.62 + oB * 0.38, 0.0, 1.0);
    // 拉开薄厚两极：0.16=透亮银白薄纱，0.96=厚重冷灰云肚（始终保持满天阴云无蓝洞）
    outThick = smoothstep(0.20, 0.80, thickRaw);

    float mainDens = 0.0;
    // 主阴云层：厚云肚天然垂得更低，自然做出立体底面起伏
    float baseD = 0.13 + (1.0 - outThick) * 0.12;
    float spanD = 0.24 + outThick * 0.36;
    float lh = (h - baseD) / max(0.12, spanD);
    if (lh > 0.0 && lh < 1.0) {
        float hGrad = smoothstep(0.0, 0.18, lh) * smoothstep(1.0, 0.62, lh);
        float texDetail = 0.5;
        if (includeDetail) {
            vec2 dt = texture(uDetail3D, vec3(op.x * 0.00058, 0.24 + lh * 0.32, op.y * 0.00062)).rg;
            texDetail = dt.r * 0.64 + dt.g * 0.36;
            // 用细腻羽状纹路微刻云底褶皱，不做气泡膜圆包
            float ripple = (texDetail - 0.48) * mix(0.42, 0.22, outThick);
            mainDens = clamp(hGrad * (0.48 + outThick * 0.88) + ripple * smoothstep(0.0, 0.22, hGrad), 0.0, 1.38);
        } else {
            mainDens = hGrad * (0.48 + outThick * 0.88);
        }
    }

    // 低层稀疏碎阴云（fractus）：飘得稍快的浅灰碎缕，提供强烈的层次纵深感
    float scudDens = 0.0;
    if (h < 0.23) {
        vec2 sXZ = worldXZ - uWindOffset * 1.18;
        float scudMask = smoothstep(0.56, 0.86, texture(uWeatherMap, sXZ * 0.000090 + vec2(0.53, 0.17)).r);
        if (scudMask > 0.04) {
            float sh = smoothstep(0.02, 0.09, h) * smoothstep(0.22, 0.10, h);
            float sf = includeDetail
                    ? texture(uDetail3D, vec3(sXZ.x * 0.00082, 0.67, sXZ.y * 0.00082)).r
                    : 0.65;
            scudDens = scudMask * sh * smoothstep(0.28, 0.84, sf) * 0.72;
            if (scudDens > 0.08) {
                outThick = max(outThick, 0.62);
            }
        }
    }

    return max(mainDens, scudDens) * uDensity;
}

// 采样融合了平流锋面与 7 种情绪云态的世界锁定三维密度
float sampleCloudDensity(
        vec3 localPos, vec3 planetCenter, float rIn, float rOut,
        bool includeDetail, bool singleTowerHint, vec2 hintCell, vec2 hintCenter,
        out float coreBrightBoost, out float outEnvDist, out float outTowerH,
        out bool outHitTower, out vec2 outActiveCell, out vec2 outActiveCenter,
        out vec4 outMoodA, out vec3 outMoodB, out float outOverThick) {
    coreBrightBoost = 0.0;
    outEnvDist = -1.0;
    outTowerH = 0.0;
    outHitTower = false;
    outActiveCell = hintCell;
    outActiveCenter = hintCenter;
    outMoodA = uNextMoodA;
    outMoodB = uNextMoodB;
    outOverThick = 0.5;

    float dist = length(localPos - planetCenter);
    float h = (dist - rIn) / max(1.0, rOut - rIn);
    if (h <= 0.0 || h >= 1.0) return 0.0;

    vec2 worldXZ = localPos.xz + uCameraPos.xz;
    evalLocalMood(localPos.xz, worldXZ, outMoodA, outMoodB);

    float wFair = outMoodA.x;
    float wCong = outMoodA.y;
    float wCirrusOnly = outMoodA.z;
    float wWave = outMoodA.w;
    float wStorm = outMoodB.x;
    float wPost = outMoodB.y;
    float wOver = outMoodB.z;

    // 纯阴天极速高细节通道：跳过所有无关云型采样，帧率提升数倍且层次丰富
    if (wOver >= 0.96) {
        return sampleOvercastDensity(worldXZ, h, includeDetail, outOverThick);
    }

    // 纯「独峰巨云」模式：单侧巨云山系 + 极稀疏低空小碎云衬托，大片晴空彻底留白
    if (wCong >= 0.98) {
        float tDens;
        if (singleTowerHint) {
            tDens = sampleHeroTowerSingle(localPos, planetCenter, rIn, rOut, hintCell, hintCenter, includeDetail);
            outEnvDist = (tDens > 0.002) ? -1.0 : 220.0;
            outTowerH = h;
        } else {
            tDens = sampleHeroTower(localPos, planetCenter, rIn, rOut, includeDetail, outEnvDist, outTowerH, outActiveCell, outActiveCenter);
        }
        if (tDens > 0.002) {
            outHitTower = true;
            return tDens;
        }
        if (!singleTowerHint && h < 0.30) {
            float sc = sampleLowScatterPuffs(localPos, planetCenter, rIn, rOut, 0.85);
            if (sc > 0.002) {
                outTowerH = h;
                return sc;
            }
        }
        return 0.0;
    }

    float towerDens = 0.0;
    float towerEnv = 200.0;
    float towerH = 0.0;
    if (wCong > 0.01) {
        if (singleTowerHint) {
            towerDens = sampleHeroTowerSingle(localPos, planetCenter, rIn, rOut, hintCell, hintCenter, includeDetail);
            towerH = h;
        } else {
            towerDens = sampleHeroTower(localPos, planetCenter, rIn, rOut, includeDetail, towerEnv, towerH, outActiveCell, outActiveCenter);
        }
        if (towerDens > 0.002) {
            outHitTower = true;
        }
    }

    float otherWeight = max(0.0, 1.0 - wCong);
    if (otherWeight <= 0.01) {
        outEnvDist = towerEnv;
        outTowerH = towerH;
        return towerDens;
    }

    float invOther = 1.0 / max(1e-4, otherWeight);
    float nfFair = wFair * invOther;
    float nfCir = wCirrusOnly * invOther;
    float nfWave = wWave * invOther;
    float nfStorm = wStorm * invOther;
    float nfPost = wPost * invOther;
    float nfOver = wOver * invOther;

    float heightWorld = dist - uPlanetRadius;
    // 锋面中若包含纯阴天，直接复用同源 sampleOvercastDensity 混合，交界处零跳变
    float overDens = 0.0;
    if (nfOver > 0.02) {
        overDens = sampleOvercastDensity(worldXZ, h, includeDetail, outOverThick);
    }
    float nonOverWeight = max(0.0, 1.0 - nfOver);
    if (nonOverWeight <= 0.02) {
        outTowerH = mix(h, towerH, wCong);
        return mix(overDens, towerDens, wCong);
    }
    float invNonOver = 1.0 / max(1e-4, nonOverWeight);
    float eFair = nfFair * invNonOver;
    float eCir = nfCir * invNonOver;
    float eWave = nfWave * invNonOver;
    float eStorm = nfStorm * invNonOver;
    float ePost = nfPost * invNonOver;

    // 统一使用连续风程位移 uWindOffset，所有云型同向顺风飘移且切换零跳变
    vec2 advXZ = worldXZ - uWindOffset;
    vec4 wMacro = texture(uWeatherMap, advXZ * 0.000052);
    vec4 wSub = texture(uWeatherMap, (worldXZ - uWindOffset * 1.05) * 2.25 * 0.000052 + vec2(0.37, 0.61));
    vec4 wElev = (eStorm > 0.96)
            ? vec4(0.5)
            : texture(uWeatherMap, advXZ * 0.62 * 0.000080 + vec2(0.67, 0.19));

    // 低频疏密门控（仅疏云/雨后参与计算，纯雷暴跳过节省带宽）
    float fairCluster = 0.0;
    float covFair = 0.0;
    if (eFair > 0.02 || ePost > 0.02) {
        float fairGate = smoothstep(0.50, 0.76, texture(uWeatherMap, advXZ * 0.000024 + vec2(0.29, 0.71)).r);
        float covScale = mix(0.48, 1.30, clamp(uCoverage, 0.0, 1.0));
        fairCluster = smoothstep(0.46, 0.82, wMacro.r) * 0.90 * fairGate;
        float fairSidePuff = smoothstep(0.68, 0.94, wSub.r) * smoothstep(0.48, 0.80, wMacro.r) * fairGate * 0.48;
        covFair = max(fairCluster, fairSidePuff) * covScale;
    }
    float covCir = (eCir > 0.02) ? max(0.0, smoothstep(0.62, 0.92, wSub.r) * 0.18) : 0.0;
    float covPost = (ePost > 0.02) ? (smoothstep(0.44, 0.86, wMacro.r * 0.55 + wSub.r * 0.45) * 0.82) : 0.0;
    float covStorm = (eStorm > 0.02) ? mix(0.72, 1.0, smoothstep(0.14, 0.56, wMacro.r * 0.72 + wSub.g * 0.28)) : 0.0;

    // 排云异兆（仅排云权重 > 0.02 时采样，彻底省掉纯雷暴/晴空下的 3 次额外贴图读取！）
    float covWave = 0.0;
    if (eWave > 0.02) {
        vec2 wCoord = advXZ;
        vec2 wWarpBig = (texture(uWeatherMap, wCoord * 0.000034 + vec2(0.21, 0.43)).rg - 0.5) * 1800.0;
        vec2 wWarpMid = (texture(uWeatherMap, (wCoord + wWarpBig * 0.45) * 0.000095 + vec2(0.63, 0.17)).gb - 0.5) * 680.0;
        float ribAxis = (wCoord.x + wWarpBig.x + wWarpMid.x) * 0.78 + (wCoord.y + wWarpBig.y + wWarpMid.y) * 0.62;
        float ribMain = 0.5 + 0.5 * sin(ribAxis * 0.0030 + wWarpMid.x * 0.0018);
        float ribSub = 0.5 + 0.5 * sin(ribAxis * 0.0067 - wWarpMid.y * 0.0024 + 1.35);
        float ribs = smoothstep(0.28, 0.80, ribMain * 0.68 + ribSub * 0.32);
        float waveCluster = smoothstep(0.18, 0.68, texture(uWeatherMap, wCoord * 0.000034 + vec2(0.51, 0.09)).r);
        float waveBreak = smoothstep(0.14, 0.66, wMacro.r * 0.56 + wSub.g * 0.44);
        covWave = ribs * mix(0.14, 0.90, waveBreak * mix(0.55, 1.0, waveCluster));
    }

    float baseCoverage = clamp(
            covFair * eFair + covCir * eCir + covWave * eWave + covStorm * eStorm + covPost * ePost
                    + uExternalDensityBoost,
            0.0, 1.0);
    if (baseCoverage <= 0.025) {
        outTowerH = mix(h, towerH, wCong);
        return mix(mix(0.0, overDens, nfOver), towerDens, wCong);
    }

    // 黑云翻涌底面：改用大尺度域扭曲 Perlin-Worley 连续云带（彻底告别规则 Worley 气泡膜/鸡蛋托！）
    float stormRoll = 0.5;
    if (eStorm > 0.02) {
        vec2 sWarp = (texture(uWeatherMap, advXZ * 0.000038 + vec2(0.17, 0.61)).rg - 0.5) * 1400.0;
        vec2 sp = (worldXZ - uWindOffset * 0.96) + sWarp;
        float rollA = texture(uBaseShape3D, vec3(sp.x * 0.000095, 0.28, sp.y * 0.000095)).r;
        float rollB = texture(uBaseShape3D, vec3(sp.x * 0.00019 + 0.37, 0.54, sp.y * 0.00019 + 0.19)).r;
        stormRoll = clamp(rollA * 0.68 + rollB * 0.32, 0.0, 1.0);
    }

    float flatten = eWave * 0.48;
    float baseCalm = 0.06 + wElev.b * 0.14 * (1.0 - flatten) + (1.0 - fairCluster) * 0.04 * (1.0 - flatten)
            + eWave * (0.24 + (wElev.r - 0.5) * 0.12);
    float baseStorm = 0.03 + (1.0 - stormRoll) * 0.14;
    float localBaseH = clamp(mix(baseCalm, baseStorm, eStorm), 0.02, 0.56);

    float heightPotential = pow(clamp(wMacro.g * 0.62 + fairCluster * 0.55, 0.0, 1.0), 1.20);
    float spanFair = mix(0.28, 0.54, heightPotential);
    float spanWave = mix(0.14, 0.24, clamp(wSub.g * 0.7 + wMacro.b * 0.3, 0.0, 1.0));
    float spanStorm = mix(0.58, 0.94, wMacro.r * 0.55 + stormRoll * 0.45);
    float spanPost = mix(0.26, 0.48, heightPotential);
    float localSpan = spanFair * eFair + 0.16 * eCir
            + spanWave * eWave + spanStorm * eStorm + spanPost * ePost;

    float localTopH = min(0.98, localBaseH + localSpan);
    float lh = (h - localBaseH) / max(0.10, localTopH - localBaseH);
    if (lh <= 0.0 || lh >= 1.0) {
        outTowerH = mix(h, towerH, wCong);
        return mix(mix(0.0, overDens, nfOver), towerDens, wCong);
    }

    float cloudType = clamp(mix(heightPotential * 0.55, 0.95, eStorm) + 0.20 * eWave, 0.05, 1.0);
    float hGrad = cloudHeightGradient(lh, cloudType);
    if (hGrad <= 0.005) {
        outTowerH = mix(h, towerH, wCong);
        return mix(mix(0.0, overDens, nfOver), towerDens, wCong);
    }

    vec3 pBase = vec3(advXZ.x, heightWorld, advXZ.y);
    float warpAmt = (1.0 - eWave * 0.28) * (1.0 + eStorm * 0.55);
    vec3 convectWarp = (texture(uBaseShape3D, pBase * vec3(0.00018, 0.00014, 0.00018) + vec3(0.23, uTime * uCloudSpeed * 0.008 * eStorm, 0.51)).rgb - 0.5) * warpAmt;
    // 真 3D 菜花坐标扭曲：直接把光滑椭圆轮廓和平底揉成蓬松凹凸云包
    vec3 wWarpA = texture(uBaseShape3D, pBase * 0.00044 + vec3(0.17, 0.31, 0.59)).gba - 0.5;
    vec3 wWarpB = texture(uDetail3D, pBase * 0.00098 - vec3(0.29, 0.13, 0.43)).rgb - 0.5;
    float billowWarpStr = mix(1.0, 0.55, eWave) * (1.0 - eStorm * 0.28);
    vec3 pSample = pBase
            + vec3(lh * 150.0, 0.0, lh * 45.0)
            + convectWarp * vec3(210.0, 135.0 * lh, 210.0)
            + (wWarpA * 175.0 + wWarpB * 85.0) * billowWarpStr;

    vec4 baseLarge = texture(uBaseShape3D, pSample * vec3(0.00024, 0.00018, 0.00024));
    float lowFbm = baseLarge.g * 0.625 + baseLarge.b * 0.25 + baseLarge.a * 0.125;
    float shapeLarge = remap(baseLarge.r, -(1.0 - lowFbm), 1.0, 0.0, 1.0);

    float mainShape = shapeLarge;
    if (eStorm < 0.96) {
        vec4 baseSmall = texture(uBaseShape3D, pSample * vec3(0.00062, 0.00058, 0.00062) + vec3(0.41, 0.12, 0.29));
        float smallShape = clamp(baseSmall.r * 0.68 + baseSmall.g * 0.32, 0.0, 1.0);
        mainShape = mix(smallShape, shapeLarge, smoothstep(0.08, 0.42, fairCluster + eStorm * 0.85));
        mainShape = mix(mainShape, mainShape * 0.58 + smallShape * 0.48, eWave * 0.85);
    }

    if (eStorm > 0.02) {
        float crack = smoothstep(0.32, 0.08, wMacro.r) * smoothstep(0.18, 0.72, lh);
        coreBrightBoost = crack * wStorm * 0.72;
    }

    float turretTaper = mix(1.0, 0.70 + 0.48 * baseLarge.g, smoothstep(0.48, 0.96, lh) * (1.0 - eStorm * 0.45));
    mainShape = clamp(mainShape * hGrad * turretTaper, 0.0, 1.0);
    float cloudWithCov = clamp(remap(mainShape, 1.0 - baseCoverage, 1.0, 0.0, 1.0), 0.0, 1.0)
            * smoothstep(0.0, 0.14, baseCoverage);
    if (cloudWithCov <= 0.002) {
        outTowerH = mix(h, towerH, wCong);
        return mix(mix(0.0, overDens, nfOver), towerDens, wCong);
    }

    float finalCloud = cloudWithCov;
    if (includeDetail) {
        vec3 dPos = pSample;
        float wMed = pow(clamp(texture(uBaseShape3D, dPos * 0.00048 + vec3(0.11, 0.07, 0.23)).g, 0.0, 1.0), 0.86);
        float wFlor = pow(clamp(texture(uDetail3D, dPos * 0.00105 - vec3(0.13, 0.41, 0.07)).r, 0.0, 1.0), 0.88);
        float wWisp = texture(uDetail3D, dPos * 0.00195 + vec3(0.61, 0.29, 0.17)).g;

        float sideMask = mix(0.58, 1.0, smoothstep(0.0, 0.14, lh));
        float billowCarve = ((wMed - 0.44) * 0.36 + (wFlor - 0.46) * 0.28 + (wWisp - 0.50) * 0.14)
                * sideMask * mix(1.0, 0.80, eWave) * (1.0 - eStorm * 0.34);
        float carveMask = smoothstep(0.0, 0.08, cloudWithCov);
        float carved = clamp(cloudWithCov + billowCarve * carveMask, 0.0, 1.0);

        float detailScale = clamp(uDetailErosion / 0.26, 0.65, 1.45);
        float wispErode = (1.0 - wWisp) * 0.34 * detailScale * (1.0 - smoothstep(0.18, 0.84, carved) * 0.58);
        finalCloud = clamp(remap(carved, wispErode, 1.0, 0.0, 1.0), 0.0, 1.0);
    }

    float outerGuard = smoothstep(0.0, 0.03, h) * smoothstep(1.0, 0.90, h);
    finalCloud *= outerGuard * smoothstep(0.0, mix(0.11, 0.07, eStorm), lh) * smoothstep(1.0, 0.86, lh);
    float moisture = mix(wMacro.b, 1.0, eStorm * 0.85);
    float densMul = mix(0.95, 1.48, moisture) * (1.0 + eStorm * 0.36) * mix(1.0, 0.88, eWave) * uDensity;
    float otherDens = mix(max(0.0, finalCloud * densMul), overDens, nfOver);
    outTowerH = mix(h, towerH, wCong);
    return mix(otherDens, towerDens, wCong);
}

// 极淡羽毛状高空毛卷云（按所在位置锋面权重淡入/淡出，并沿 +windDir 平流）
vec4 sampleHighCirrus(vec3 ro, vec3 rd, vec3 planetCenter, float rCirrus, vec3 lightDir, float dayFactor, float dawnMask) {
    if (rd.y < 0.03) return vec4(0.0);
    float t0, t1;
    if (!intersectSphere(ro, rd, planetCenter, rCirrus, t0, t1) || t1 <= 0.0) return vec4(0.0);
    float t = (t0 > 0.0) ? t0 : t1;
    if (t > 28000.0) return vec4(0.0);

    vec3 p = ro + rd * t;
    vec2 worldXZ = p.xz + uCameraPos.xz;
    vec4 cMoodA;
    vec3 cMoodB;
    evalLocalMood(p.xz, worldXZ, cMoodA, cMoodB);
    float effCirrus = max(uCirrusStrength, cMoodA.z * 0.58 + cMoodB.y * 0.20);
    if (effCirrus <= 0.005) return vec4(0.0);

    vec2 wxz = worldXZ - uCirrusOffset;

    vec2 flowWarpA = (texture(uWeatherMap, wxz * 0.000048).rg - 0.5) * 1950.0;
    vec2 flowWarpB = (texture(uWeatherMap, (wxz + flowWarpA * 0.55) * 0.00012 + vec2(0.41, 0.17)).gb - 0.5) * 780.0;
    vec2 uvA = (wxz + flowWarpA + flowWarpB) * vec2(0.000058, 0.00016);
    vec2 rot = vec2(wxz.x * 0.86 - wxz.y * 0.50, wxz.x * 0.50 + wxz.y * 0.86);
    vec2 uvB = (rot + flowWarpA * 0.72) * vec2(0.000085, 0.00020);

    float strandA = texture(uDetail3D, vec3(uvA.x, 0.27, uvA.y)).r;
    float strandB = texture(uBaseShape3D, vec3(uvB.x, 0.63, uvB.y)).r;
    float micro = texture(uDetail3D, vec3(uvA.x * 3.2, 0.71, uvA.y * 2.5)).g;
    float regionMask = mix(
            smoothstep(0.46, 0.88, texture(uWeatherMap, wxz * 0.000038 + vec2(0.11, 0.63)).r),
            smoothstep(0.20, 0.70, texture(uWeatherMap, wxz * 0.000038 + vec2(0.11, 0.63)).r),
            cMoodA.z);

    float raw = max(strandA * 0.62 + micro * 0.38, strandB * 0.58 + micro * 0.42);
    float wisp = pow(smoothstep(0.48, 0.94, raw), 1.90) * regionMask;
    wisp *= smoothstep(0.03, 0.20, rd.y) * (1.0 - smoothstep(15000.0, 28000.0, t));
    wisp *= (1.0 - clamp(cMoodB.x + cMoodB.z, 0.0, 1.0) * 0.92) * effCirrus;
    if (wisp <= 0.002) return vec4(0.0);

    vec3 col = mix(vec3(0.20, 0.25, 0.40), vec3(0.95, 0.97, 1.0), dayFactor);
    col = mix(col, vec3(1.22, 0.80, 0.54), dawnMask * 0.75 * (0.4 + 0.6 * max(0.0, dot(rd, lightDir))));
    return vec4(col, wisp);
}

// 3 阶多重散射 + Beer-Powder + 双瓣银边（纯阴天走 2 步厚度透光，纯雷暴走 3 步提速）
float computeLightEnergy(
        vec3 pos, vec3 lightDir, vec3 planetCenter, float rIn, float rOut,
        float cosLight, float stepDensity, float hNorm, float wCong,
        bool hitTower, vec2 activeCell, vec2 activeCenter, int maxSteps) {
    float layerThick = max(250.0, rOut - rIn);
    float opticalDepth = 0.0;
    float lightStep = layerThick * mix(0.042, 0.044, wCong);
    float stepGrow = mix(1.44, 1.48, wCong);
    float extScale = mix(0.0115, 0.0110, wCong);
    float dummyCore, dummyEnv, dummyTH, dummyOverThick;
    bool dummyHit;
    vec2 dummyCell, dummyCenter;
    vec3 dummyMB;
    vec4 dummyMA;

    for (int i = 0; i < 8; i++) {
        if (i >= maxSteps) break;
        vec3 lp = pos + lightDir * (lightStep * (float(i) + 0.5));
        float d = sampleCloudDensity(
                lp, planetCenter, rIn, rOut, i < 2,
                hitTower, activeCell, activeCenter,
                dummyCore, dummyEnv, dummyTH, dummyHit, dummyCell, dummyCenter, dummyMA, dummyMB, dummyOverThick);
        opticalDepth += d * lightStep * extScale;
        lightStep *= stepGrow;
    }

    float powder = 1.0 - exp(-stepDensity * mix(4.2, 3.4, wCong));
    float powderMix = mix(1.0, clamp(powder * 1.75, 0.36, 1.32), smoothstep(0.06, 0.76, hNorm) * 0.52);
    float phaseVal = dualLobePhase(cosLight, uSilverLining);

    float energy = 0.0;
    float contrib = 1.0;
    float atten = 1.0;
    float eccen = 1.0;
    for (int m = 0; m < 3; m++) {
        float beer = exp(-opticalDepth * atten);
        float p = mix(0.24, phaseVal, eccen);
        energy += contrib * beer * (0.52 + 0.48 * p) * powderMix;
        contrib *= mix(0.48, 0.46, wCong);
        atten *= mix(0.44, 0.42, wCong);
        eccen *= 0.54;
    }
    return clamp(energy, 0.0, 2.2);
}

// 云内三维雷电散射（从黑云肚子里亮出来，厚云边缘形成剪影反差，不晃眼）
vec3 evalLightningScatter(vec3 localPos, float heightWorld, float dens, float hNorm) {
    float pSum = uLightningPower.x + uLightningPower.y;
    if (pSum <= 0.005) return vec3(0.0);

    float totalGlow = 0.0;
    if (uLightningPower.x > 0.005) {
        vec3 d0 = vec3(localPos.x - uLightningPos0.x, heightWorld - uLightningPos0.y, localPos.z - uLightningPos0.z);
        float r0 = max(400.0, uLightningPos0.w);
        float g0 = exp(-dot(d0, d0) / (r0 * r0 * 0.34));
        totalGlow += g0 * uLightningPower.x;
    }
    if (uLightningPower.y > 0.005) {
        vec3 d1 = vec3(localPos.x - uLightningPos1.x, heightWorld - uLightningPos1.y, localPos.z - uLightningPos1.z);
        float r1 = max(400.0, uLightningPos1.w);
        float g1 = exp(-dot(d1, d1) / (r1 * r1 * 0.34));
        totalGlow += g1 * uLightningPower.y;
    }
    if (totalGlow <= 0.001) return vec3(0.0);

    // 较薄褶皱更易透出蓝白电光，极厚云肚保留黑重剪影
    float cavity = 1.0 - smoothstep(0.15, 1.35, dens) * 0.46;
    float heightBias = 0.48 + 0.52 * smoothstep(0.05, 0.65, hNorm);
    return vec3(0.76, 0.88, 1.58) * totalGlow * cavity * heightBias * 1.45;
}

// 天空穹顶/日月/星空已独立拆至 sky_dome.fsh (AFTER_SKY 阶段)，此处仅绘制体积云与卷云，彻底杜绝遮盖低空远景！
void main() {
    vec4 ndcFar = vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
    vec4 viewFar = uInvProj * ndcFar;
    viewFar /= max(1e-5, viewFar.w);
    vec3 rd = normalize((uInvView * vec4(viewFar.xyz, 0.0)).xyz);

    vec3 ro = vec3(0.0, uCameraPos.y, 0.0);
    vec3 planetCenter = vec3(0.0, -uPlanetRadius, 0.0);
    float rIn = uPlanetRadius + uCloudBaseY;
    float rOut = uPlanetRadius + uCloudTopY;
    float rCirrus = uPlanetRadius + uCloudTopY + 750.0;

    float maxSceneDist = 1000000.0;
    bool isTerrainPixel = false;
    // 仅在飞入/高于云底时读原版深度裁剪地形；低空已在 AFTER_SKY 阶段绘制于地形之前
    if (uCameraPos.y >= uCloudBaseY - 10.0) {
        float depthSample = texture(uSceneDepth, vUv).r;
        if (depthSample < 0.999999) {
            isTerrainPixel = true;
            vec4 sNdc = vec4(vUv * 2.0 - 1.0, depthSample * 2.0 - 1.0, 1.0);
            vec4 sView = uInvProj * sNdc;
            sView /= max(1e-5, sView.w);
            maxSceneDist = length(sView.xyz);
        }
    }

    vec3 sunDir = normalize(vec3(-sin(uSunAngle), cos(uSunAngle), 0.0));
    float sunH = sunDir.y;
    float anyCong = max(uPrevMoodA.y, uNextMoodA.y);
    float anyWave = max(uPrevMoodA.w, uNextMoodA.w);
    float anyStorm = max(uPrevMoodB.x, uNextMoodB.x);
    float towerBlend = clamp(anyCong * 1.35, 0.0, 1.0);

    float dayFactor = smoothstep(-0.32, 0.20, sunH);
    float highSunFactor = smoothstep(-0.36, 0.14, sunH);
    vec3 lightDir = (sunH >= -0.30) ? sunDir : -sunDir;
    float cosLight = dot(rd, lightDir);
    float dawnBase = exp(-pow((sunH + 0.05) / 0.27, 2.0));
    float duskBase = exp(-pow((sunH + 0.14) / 0.22, 2.0));
    float dawnMask = dawnBase * (1.0 - anyStorm * 0.35);

    float tIn0, tIn1, tOut0, tOut1;
    float camR = length(ro - planetCenter);
    bool hitOut = intersectSphere(ro, rd, planetCenter, rOut, tOut0, tOut1);
    float tStart = 0.0;
    float tEnd = 0.0;
    bool canMarch = false;
    if (hitOut && tOut1 > 0.0) {
        bool hitIn = intersectSphere(ro, rd, planetCenter, rIn, tIn0, tIn1);
        if (camR < rIn) {
            tStart = max(0.0, hitIn ? tIn1 : 0.0);
            tEnd = tOut1;
        } else if (camR > rOut) {
            tStart = max(0.0, tOut0);
            tEnd = (hitIn && tIn0 > 0.0) ? tIn0 : tOut1;
        } else {
            tStart = 0.0;
            tEnd = (hitIn && tIn0 > 0.0) ? tIn0 : tOut1;
        }
        float maxViewDist = mix(20500.0, 26000.0, towerBlend);
        tEnd = min(tEnd, min(maxSceneDist, maxViewDist));
        canMarch = (tEnd > tStart) && !(camR < rIn && rd.y < -0.14);
    }

    vec3 dayHorCol = vec3(0.51, 0.70, 0.85);
    vec3 clearSkyHor = mix(
            mix(vec3(0.042, 0.052, 0.115), dayHorCol, dayFactor),
            vec3(0.94, 0.56, 0.36),
            dawnBase * 0.68);
    vec3 stormSkyHor = mix(vec3(0.032, 0.044, 0.075), vec3(0.22, 0.27, 0.34), dayFactor);
    vec3 overSkyHor = mix(vec3(0.052, 0.062, 0.088), vec3(0.56, 0.60, 0.66), dayFactor);
    bool isEastSun = sunDir.x >= 0.0;
    vec3 easternDawn = isEastSun ? vec3(1.30, 0.84, 1.04) : vec3(1.52, 0.74, 0.46);
    vec3 moonCol = vec3(0.24, 0.30, 0.44);
    vec3 duskSun = vec3(1.70, 0.92, 0.48);

    vec3 accumLight = vec3(0.0);
    float transmittance = 1.0;

    if (canMarch) {
        bool pureTower = (uPrevMoodA.y >= 0.95 && uNextMoodA.y >= 0.95);
        bool pureOver = (uPrevMoodB.z >= 0.95 && uNextMoodB.z >= 0.95);
        bool pureStorm = (uPrevMoodB.x >= 0.95 && uNextMoodB.x >= 0.95);
        // 统一平缓延展视距：只要锋面任一侧含独峰巨云就放宽视距，防止远端巨塔被截断
        float segLen = min(tEnd - tStart, mix(mix(14500.0, 10800.0, anyWave * (1.0 - towerBlend)), 25500.0, towerBlend));
        float baseStep = pureTower ? 72.0
                : (pureOver ? 140.0 : clamp(segLen / float(max(24, uPrimarySteps)), 80.0, 195.0));
        // 纯阴天与纯雷暴整屏命中云层，用合理步长 + 高消光把帧率拉回流畅区间，疏云/巨塔保持精细雕刻
        float hitStep = pureTower ? clamp(segLen / 260.0, 34.0, 62.0)
                : (pureOver ? 84.0
                : (pureStorm ? clamp(baseStep * 0.42, 62.0, 86.0) : clamp(baseStep * 0.34, 42.0, 62.0)));
        float skipMul = mix(1.62, 1.24, anyWave);
        float jitter = interleavedNoise(gl_FragCoord.xy);
        float t = tStart + (pureTower ? 26.0 : baseStep) * jitter;
        float prevT = t;
        float weightedDist = 0.0;
        float weightSum = 0.0;
        float wCongSum = 0.0;
        float wOverSum = 0.0;
        vec3 skyHorSum = vec3(0.0);
        int zeroHits = 0;
        int stepBudget = pureTower ? 128
                : (pureOver ? 44 : (pureStorm ? min(64, uPrimarySteps) : min(128, uPrimarySteps + int(towerBlend * 40.0))));

        for (int i = 0; i < 128; i++) {
            if (i >= stepBudget || t >= tEnd || transmittance < 0.012) break;
            vec3 p = ro + rd * t;
            float distFromCenter = length(p - planetCenter);
            float heightWorld = distFromCenter - uPlanetRadius;
            float hNorm = clamp((distFromCenter - rIn) / max(1.0, rOut - rIn), 0.0, 1.0);

            bool detail = pureTower ? true : (zeroHits < 2);
            float coreBright, envDist, towerH, overThick;
            bool hitTower;
            vec2 activeCell, activeCenter;
            vec3 hitMB;
            vec4 hitMA;
            float dens = sampleCloudDensity(
                    p, planetCenter, rIn, rOut, detail,
                    false, vec2(0.0), vec2(0.0),
                    coreBright, envDist, towerH, hitTower, activeCell, activeCenter, hitMA, hitMB, overThick);

            if (dens > 0.002) {
                // 近细远省：纯阴天/纯雷暴更快放宽远步避免整屏过采样
                float distStepMul = pureTower ? 1.0
                        : (pureOver ? (1.0 + smoothstep(4500.0, 14500.0, t) * 1.15)
                        : (pureStorm ? (1.0 + smoothstep(5500.0, 14500.0, t) * 1.05)
                        : (1.0 + smoothstep(7000.0, 14500.0, t) * 0.88)));
                float stepLen = hitStep * distStepMul;
                if (zeroHits > (pureTower ? 0 : 2)) {
                    float backT = pureTower ? mix(prevT, t, 0.45) : max(tStart, t - baseStep * 0.55);
                    float backCore, backEnv, backTH, backOverThick;
                    bool backHit;
                    vec2 backCell, backCenter;
                    vec3 backMB;
                    vec4 backMA;
                    float backDens = sampleCloudDensity(
                            ro + rd * backT, planetCenter, rIn, rOut, true,
                            false, vec2(0.0), vec2(0.0),
                            backCore, backEnv, backTH, backHit, backCell, backCenter, backMA, backMB, backOverThick);
                    if (backDens > 0.002) {
                        t = backT;
                        p = ro + rd * t;
                        distFromCenter = length(p - planetCenter);
                        heightWorld = distFromCenter - uPlanetRadius;
                        hNorm = clamp((distFromCenter - rIn) / max(1.0, rOut - rIn), 0.0, 1.0);
                        dens = backDens;
                        coreBright = backCore;
                        towerH = backTH;
                        hitTower = backHit;
                        activeCell = backCell;
                        activeCenter = backCenter;
                        hitMA = backMA;
                        hitMB = backMB;
                        overThick = backOverThick;
                    } else if (!detail) {
                        dens = sampleCloudDensity(
                                p, planetCenter, rIn, rOut, true,
                                false, vec2(0.0), vec2(0.0),
                                coreBright, envDist, towerH, hitTower, activeCell, activeCenter, hitMA, hitMB, overThick);
                    }
                } else if (!detail) {
                    dens = sampleCloudDensity(
                            p, planetCenter, rIn, rOut, true,
                            false, vec2(0.0), vec2(0.0),
                            coreBright, envDist, towerH, hitTower, activeCell, activeCenter, hitMA, hitMB, overThick);
                }
                zeroHits = 0;
                if (dens > 0.002) {
                    float hCong = hitMA.y;
                    float hStorm = hitMB.x;
                    float hPost = hitMB.y;
                    float hOver = hitMB.z;
                    float hDawn = dawnBase * (1.0 - clamp(hStorm * 0.78 + hOver * 0.75, 0.0, 1.0));
                    float hDusk = duskBase * (1.0 - clamp(hStorm * 0.80 + hOver * 0.75, 0.0, 1.0));

                    // 按命中点本地云态着色：同一帧可同时呈现“顺风侧暖白晴云 + 逆风侧银灰阴云/青黑雨墙”
                    vec3 noonSun = mix(vec3(1.28, 1.24, 1.17), vec3(1.28, 1.23, 1.14), hCong * 0.7 + hPost * 0.4);
                    vec3 directCol = mix(moonCol, mix(noonSun, duskSun, max(hDawn * 0.78, hDusk)), highSunFactor);
                    vec3 ambTop = mix(vec3(0.048, 0.070, 0.128), mix(vec3(0.58, 0.72, 0.88), vec3(0.62, 0.74, 0.90), hCong), highSunFactor);
                    vec3 ambBot = mix(vec3(0.020, 0.030, 0.062), mix(vec3(0.26, 0.36, 0.52), vec3(0.21, 0.28, 0.42), hCong), highSunFactor);
                    ambBot = mix(ambBot, vec3(0.14, 0.20, 0.35), hDusk * 0.72);
                    ambTop = mix(ambTop, vec3(0.35, 0.43, 0.60), hDusk * 0.45);
                    if (hOver > 0.02) {
                        // 纯阴天：拉开明暗层次——薄处珍珠银白微透光，厚处冷中板岩灰（绝不糊成一片平灰）
                        directCol = mix(directCol, mix(vec3(0.060, 0.070, 0.100), vec3(0.88, 0.90, 0.95), dayFactor), hOver * 0.90);
                        ambTop = mix(ambTop, mix(vec3(0.065, 0.078, 0.112), vec3(0.92, 0.95, 1.00), dayFactor), hOver * 0.94);
                        ambBot = mix(ambBot, mix(vec3(0.025, 0.032, 0.052), vec3(0.24, 0.28, 0.34), dayFactor), hOver * 0.94);
                    }
                    if (hStorm > 0.02) {
                        directCol = mix(directCol, mix(vec3(0.12, 0.15, 0.21), vec3(0.48, 0.52, 0.58), dayFactor), hStorm * 0.76);
                        ambTop = mix(ambTop, mix(vec3(0.045, 0.055, 0.088), vec3(0.24, 0.28, 0.35), dayFactor), hStorm * 0.86);
                        ambBot = mix(ambBot, mix(vec3(0.016, 0.022, 0.038), vec3(0.065, 0.082, 0.118), dayFactor), hStorm * 0.92);
                    }
                    if (uEasternTint > 0.01) {
                        directCol = mix(directCol, mix(directCol, easternDawn, hDusk), uEasternTint * 0.65);
                        ambBot = mix(ambBot, mix(vec3(0.022, 0.038, 0.072), vec3(0.22, 0.36, 0.46), highSunFactor), uEasternTint * 0.52);
                    }
                    if (uExternalMoodBlend > 0.005) {
                        directCol = mix(directCol, uExternalMoodTint * 1.15, uExternalMoodBlend * 0.65);
                        ambBot = mix(ambBot, uExternalMoodTint * 0.32, uExternalMoodBlend * 0.75);
                    }
                    vec3 localSkyHor = mix(mix(clearSkyHor, overSkyHor, hOver * 0.92), stormSkyHor, hStorm * 0.82);

                    float lightEnergy;
                    if (hOver >= 0.90) {
                        // 纯阴天专用极速厚度透光：1 次阴影粗检 + 厚度透射曲线 + 柔向前散射
                        float thinLight = 1.0 - smoothstep(0.14, 0.88, overThick);
                        float sunSide = 0.72 + 0.34 * max(0.0, cosLight);
                        float dummyC, dummyE, dummyT2, dummyOT;
                        bool dummyH2;
                        vec2 dummyC2, dummyCn2;
                        vec3 dummyMB2;
                        vec4 dummyMA2;
                        float shadowD = sampleCloudDensity(
                                p + lightDir * 280.0, planetCenter, rIn, rOut, false,
                                false, vec2(0.0), vec2(0.0),
                                dummyC, dummyE, dummyT2, dummyH2, dummyC2, dummyCn2, dummyMA2, dummyMB2, dummyOT);
                        float selfShade = exp(-shadowD * 0.85);
                        lightEnergy = clamp(mix(0.18, 1.02, thinLight * 0.72 + selfShade * 0.28) * sunSide, 0.14, 1.35);
                    } else {
                        int effLightSteps = (hStorm > 0.85) ? min(uLightSteps, 3) : uLightSteps;
                        lightEnergy = computeLightEnergy(
                                p, lightDir, planetCenter, rIn, rOut, cosLight, dens, hNorm, hCong,
                                hitTower, activeCell, activeCenter, effLightSteps);
                    }

                    vec3 ambient;
                    if (hCong > 0.01 && hitTower) {
                        vec3 tAmbMid = mix(vec3(0.042, 0.062, 0.118), vec3(0.48, 0.59, 0.76), highSunFactor);
                        tAmbMid = mix(tAmbMid, vec3(0.24, 0.32, 0.50), hDusk * 0.52);
                        vec3 towerAmb = mix(ambBot, mix(tAmbMid, ambTop, smoothstep(0.36, 0.92, towerH)), smoothstep(0.03, 0.25, towerH));
                        vec3 genAmb = mix(ambBot, ambTop, smoothstep(0.0, 0.85, hNorm));
                        ambient = mix(genAmb, towerAmb, hCong);
                    } else if (hOver > 0.02) {
                        vec3 stdAmb = mix(ambBot, ambTop, smoothstep(0.0, 0.85, hNorm));
                        // 阴天云层薄处多吃天顶柔白散射光，厚肚沉为冷板岩灰
                        vec3 overAmb = mix(ambBot, ambTop, clamp(0.14 + (1.0 - overThick) * 0.68 + hNorm * 0.24, 0.0, 1.0));
                        ambient = mix(stdAmb, overAmb, hOver);
                    } else {
                        ambient = mix(ambBot, ambTop, smoothstep(0.0, 0.85, hNorm));
                    }
                    float dirWeight = mix(0.72, 0.76, hCong);
                    float ambWeight = mix(0.56, 0.58, hCong);
                    // 远景（>7.5km）温和抬柔云底阴影，更自然融入天际淡雾
                    float farSoft = smoothstep(7500.0, 16500.0, t) * (1.0 - clamp(hStorm * 0.70 + hOver * 0.35, 0.0, 1.0));
                    ambient = mix(ambient, max(ambient, localSkyHor * 0.92), farSoft * 0.34);
                    vec3 luminance = directCol * lightEnergy * dirWeight + ambient * ambWeight;
                    if (coreBright > 0.01) {
                        luminance += mix(vec3(0.26, 0.31, 0.44), vec3(1.22, 1.18, 1.08), dayFactor) * coreBright * 0.78;
                    }
                    if (hStorm > 0.04) {
                        luminance += evalLightningScatter(p, heightWorld, dens, hNorm) * hStorm;
                    }

                    float sigmaExt = mix(mix(0.022, 0.028, hCong), 0.032, hStorm);
                    sigmaExt = mix(sigmaExt, 0.044, hOver);
                    float contactFade = isTerrainPixel ? smoothstep(0.0, 48.0, maxSceneDist - t) : 1.0;
                    float stepAlpha = 1.0 - exp(-dens * sigmaExt * contactFade * stepLen);
                    float wt = transmittance * stepAlpha;

                    accumLight += wt * luminance;
                    weightedDist += wt * t;
                    wCongSum += wt * hCong;
                    wOverSum += wt * hOver;
                    skyHorSum += wt * localSkyHor;
                    weightSum += wt;
                    transmittance *= (1.0 - stepAlpha);
                }
                prevT = t;
                t += stepLen;
            } else {
                zeroHits++;
                prevT = t;
                if (pureTower && envDist > 120.0) {
                    // 低空保留较细步长以免漏掉零散小碎云；高空大步跳过纯晴空提速
                    float jump = clamp(envDist * 0.74, hitStep, 860.0);
                    t += (hNorm < 0.30) ? min(jump, 220.0) : jump;
                } else if (pureTower) {
                    t += hitStep;
                } else {
                    float emptySkip = (t > 7500.0) ? 1.95 : skipMul;
                    t += baseStep * (zeroHits > 3 ? emptySkip : 1.0);
                }
            }
        }

        float cloudAlpha = clamp(1.0 - transmittance, 0.0, 1.0);
        if (cloudAlpha > 0.001) {
            float invW = 1.0 / max(1e-4, weightSum);
            float avgDist = weightedDist * invW;
            float avgCong = wCongSum * invW;
            float avgOver = wOverSum * invW;
            vec3 avgSkyHor = skyHorSum * invW;
            float aerialK = mix(mix(0.000088, 0.000038, avgCong), 0.000048, avgOver);
            float aerial = 1.0 - exp(-avgDist * aerialK);
            vec3 cloudCol = accumLight / max(1e-4, cloudAlpha);
            // ACES 式柔和高光滚降：奶白顶面立体通透，彻底杜绝纯白死块
            cloudCol = acesSoft(cloudCol * mix(1.04, 1.12, avgCong));
            float aerialCap = mix(mix(0.58, 0.34, avgCong), 0.42, avgOver);
            cloudCol = mix(cloudCol, avgSkyHor, clamp(aerial * aerialCap, 0.0, 0.64));
            float horizFade = (camR < rIn) ? smoothstep(-0.02, mix(0.032, 0.022, avgCong), rd.y) : 1.0;
            float farFade = (1.0 - smoothstep(mix(13500.0, 18000.0, avgCong), mix(20200.0, 25600.0, avgCong), avgDist)) * horizFade;
            cloudAlpha *= farFade;
            accumLight = cloudCol * cloudAlpha;
            transmittance = 1.0 - cloudAlpha;
        }
    }

    if (transmittance > 0.03 && (!isTerrainPixel || maxSceneDist > 2200.0)) {
        vec4 cirrus = sampleHighCirrus(ro, rd, planetCenter, rCirrus, lightDir, dayFactor, dawnMask);
        if (cirrus.a > 0.002) {
            accumLight += transmittance * cirrus.rgb * cirrus.a;
            transmittance *= (1.0 - cirrus.a);
        }
    }

    fragColor = vec4(accumLight, clamp(1.0 - transmittance, 0.0, 1.0));
}
