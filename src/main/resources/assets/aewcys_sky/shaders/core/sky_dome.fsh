#version 330 core

in vec2 vUv;
out vec4 fragColor;

uniform sampler3D uBaseShape3D;
uniform sampler3D uDetail3D;

uniform mat4 uInvProj;
uniform mat4 uInvView;
uniform float uTime;
uniform float uSunAngle;
uniform float uEasternTint;

// 平流锋面双态气象权重：A=(晴空万里, 独峰巨云, 毛卷云, 排云异兆), B=(黑云雷暴, 雨后初霁, 纯阴天)
uniform vec4 uPrevMoodA;
uniform vec3 uPrevMoodB;
uniform vec4 uNextMoodA;
uniform vec3 uNextMoodB;
uniform vec4 uFrontDirPos;      // xy=风向单位向量, z=锋面相对锚点距离, w=半带宽(<=1 表示稳定态)
uniform vec2 uFrontOriginRelXZ; // 世界锚点 - 相机XZ
uniform vec2 uLightningPower;

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

void evalSkyMood(vec3 rd, out vec4 moodA, out vec3 moodB) {
    if (uFrontDirPos.w <= 1.0) {
        moodA = uNextMoodA;
        moodB = uNextMoodB;
        return;
    }
    float hLen = max(1e-4, length(rd.xz));
    vec2 hDir = rd.xz / hLen;
    float refDist = min(18000.0, 1050.0 / max(0.058, rd.y));
    vec2 relXZ = hDir * refDist;
    float along = dot(relXZ - uFrontOriginRelXZ, uFrontDirPos.xy);
    float skyHalfW = uFrontDirPos.w * 1.55;
    float f = 1.0 - smoothstep(-skyHalfW, skyHalfW, along - uFrontDirPos.z);
    moodA = mix(uPrevMoodA, uNextMoodA, f);
    moodB = mix(uPrevMoodB, uNextMoodB, f);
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

// 独立在 AFTER_SKY 阶段绘制的天空穹顶：彻底位于原版地形与 Voxy 远山之前，绝不遮挡任何低空远景！
void main() {
    vec4 ndcFar = vec4(vUv * 2.0 - 1.0, 1.0, 1.0);
    vec4 viewFar = uInvProj * ndcFar;
    viewFar /= max(1e-5, viewFar.w);
    vec3 rd = normalize((uInvView * vec4(viewFar.xyz, 0.0)).xyz);

    vec4 moodA;
    vec3 moodB;
    evalSkyMood(rd, moodA, moodB);

    vec3 sunDir = normalize(vec3(-sin(uSunAngle), cos(uSunAngle), 0.0));
    vec3 moonDir = -sunDir;
    float sunH = sunDir.y;
    float dayFactor = smoothstep(-0.32, 0.20, sunH);
    float dawnMask = exp(-pow((sunH + 0.05) / 0.27, 2.0)) * (1.0 - clamp(moodB.x * 0.78 + moodB.z * 0.72, 0.0, 1.0));

    float h = clamp(rd.y, 0.0, 1.0);
    float sunDot = dot(rd, sunDir);
    float moonDot = dot(rd, moonDir);
    float nightFactor = (1.0 - dayFactor) * (1.0 - clamp(moodB.x + moodB.z, 0.0, 1.0) * 0.90);

    // 平缓蔚蓝晴空（略贴近 Voxy 远山青灰淡雾，无水平亮线）
    vec3 dayZenith = mix(vec3(0.11, 0.31, 0.66), vec3(0.10, 0.32, 0.67), moodA.y * 0.65 + moodB.y * 0.5);
    vec3 dayHorizon = vec3(0.51, 0.70, 0.85);
    vec3 daySky = mix(dayHorizon, dayZenith, pow(h, 0.76));

    vec3 dawnHorizon = mix(vec3(0.96, 0.56, 0.34), vec3(0.80, 0.56, 0.86), sunDir.x >= 0.0 ? max(0.2, uEasternTint * 0.75) : 0.0);
    vec3 dawnZenith = vec3(0.11, 0.19, 0.44);
    vec3 dawnSky = mix(dawnHorizon, dawnZenith, pow(h, 0.56));

    vec3 nightZenith = vec3(0.010, 0.018, 0.052);
    vec3 nightHorizon = vec3(0.042, 0.052, 0.115);
    vec3 nightSky = mix(nightHorizon, nightZenith, pow(h, 0.58));

    float sunBlock = smoothstep(0.9994, 0.9986, sunDot);
    float moonBlock = smoothstep(0.9994, 0.9986, moonDot);
    if (nightFactor > 0.05 && rd.y > -0.02) {
        vec3 ard = abs(rd);
        vec2 faceUv;
        float faceId;
        if (ard.x >= ard.y && ard.x >= ard.z) {
            faceUv = rd.yz / ard.x;
            faceId = rd.x > 0.0 ? 0.0 : 1.0;
        } else if (ard.y >= ard.x && ard.y >= ard.z) {
            faceUv = rd.xz / ard.y;
            faceId = rd.y > 0.0 ? 2.0 : 3.0;
        } else {
            faceUv = rd.xy / ard.z;
            faceId = rd.z > 0.0 ? 4.0 : 5.0;
        }
        vec2 starGrid = faceUv * 96.0;
        vec2 sCell = floor(starGrid);
        vec2 sFrac = fract(starGrid) - 0.5;
        float rnd = hash21(sCell + faceId * 137.0);
        if (rnd > 0.962) {
            float rnd2 = hash21(sCell * 1.7 + faceId * 53.0);
            vec2 offset = (vec2(rnd2, fract(rnd2 * 13.7)) - 0.5) * 0.54;
            float d = length(sFrac - offset);
            float size = mix(0.065, 0.135, pow(hash21(sCell + 19.3), 3.0));
            float twinkle = 0.78 + 0.22 * sin(uTime * (1.2 + rnd2 * 2.0) + rnd * 91.0);
            float mag = mix(0.32, 1.0, pow(rnd2, 2.2));
            vec3 starTint = mix(vec3(0.76, 0.85, 1.0), vec3(1.0, 0.92, 0.78), hash21(sCell + 71.1));
            float s = smoothstep(size, 0.0, d) * twinkle * mag * smoothstep(0.02, 0.18, rd.y);
            nightSky += starTint * s * nightFactor * 0.95 * moonBlock * sunBlock;
        }

        float bandAxis = dot(rd, normalize(vec3(0.28, 0.80, -0.53)));
        float milkyWide = exp(-bandAxis * bandAxis * 5.2) * smoothstep(0.04, 0.30, rd.y);
        float mBroad = texture(uDetail3D, rd * 0.85 + vec3(0.17, 0.41, 0.63)).r;
        float mFine = texture(uDetail3D, rd * 2.40 - vec3(0.31, 0.09, 0.47)).g;
        float dustRift = 1.0 - 0.42 * exp(-bandAxis * bandAxis * 65.0) * smoothstep(0.35, 0.78, mFine);
        float milkyMask = milkyWide * smoothstep(0.24, 0.82, mBroad * 0.65 + mFine * 0.35) * dustRift;
        nightSky += vec3(0.032, 0.042, 0.088) * milkyMask * nightFactor;
    }

    vec3 sky = mix(nightSky, daySky, dayFactor);
    sky = mix(sky, dawnSky, dawnMask * 0.78);

    float sunVis = smoothstep(-0.08, 0.06, sunDir.y) * (1.0 - clamp(moodB.x * 0.90 + moodB.z * 0.96, 0.0, 1.0));
    float sunGlowWide = pow(max(0.0, sunDot), 18.0);
    float sunGlowTight = pow(max(0.0, sunDot), 650.0);
    float sunDisk = smoothstep(0.99974, 0.99982, sunDot);
    sky += mix(vec3(1.12, 0.88, 0.62), vec3(1.45, 0.68, 0.32), dawnMask) * sunGlowWide * (0.14 + 0.42 * dawnMask) * sunVis;
    sky += vec3(1.22, 1.08, 0.88) * sunGlowTight * 0.42 * sunVis;
    sky = mix(sky, vec3(2.00, 1.90, 1.66), sunDisk * sunVis);

    float moonVis = smoothstep(-0.10, 0.08, moonDir.y) * (1.0 - clamp(moodB.x + moodB.z, 0.0, 1.0) * 0.92);
    float moonHalo = pow(max(0.0, moonDot), 96.0) * 0.22;
    float moonDisk = smoothstep(0.99980, 0.99986, moonDot);
    sky += vec3(0.28, 0.36, 0.54) * moonHalo * moonVis * (1.0 - moonDisk);
    if (moonDisk > 0.001) {
        vec3 mSide = normalize(cross(moonDir, vec3(0.0, 0.0, 1.0)));
        vec3 mUp = cross(mSide, moonDir);
        vec2 mPos = vec2(dot(rd - moonDir, mSide), dot(rd - moonDir, mUp)) / 0.0195;
        float r2 = dot(mPos, mPos);
        float limbZ = sqrt(max(0.0, 1.0 - min(1.0, r2)));
        float mare = texture(uBaseShape3D, vec3(mPos.x * 0.35 + 0.5, mPos.y * 0.35 + 0.5, 0.22 + limbZ * 0.18)).r;
        float mareShade = smoothstep(0.22, 0.86, mare);
        vec3 moonCol = mix(vec3(0.68, 0.72, 0.80), vec3(0.94, 0.96, 1.00), mareShade) * (0.84 + 0.16 * limbZ);
        sky = mix(sky, moonCol, moonDisk * moonVis);
    }

    if (moodB.z > 0.02) {
        vec3 overHorizon = mix(vec3(0.048, 0.056, 0.080), vec3(0.62, 0.65, 0.70), dayFactor);
        vec3 overZenith = mix(vec3(0.028, 0.036, 0.056), vec3(0.52, 0.56, 0.62), dayFactor);
        vec3 overSky = mix(overHorizon, overZenith, pow(h, 0.65));
        float softSunVeil = pow(max(0.0, sunDot), 7.0) * 0.14 * smoothstep(-0.08, 0.10, sunDir.y);
        overSky += vec3(0.90, 0.92, 0.95) * softSunVeil;
        sky = mix(sky, overSky, moodB.z * 0.92);
    }
    if (moodB.x > 0.02) {
        vec3 stormSky = mix(vec3(0.032, 0.044, 0.075), vec3(0.20, 0.25, 0.32), dayFactor);
        stormSky += vec3(0.10, 0.13, 0.22) * clamp(uLightningPower.x + uLightningPower.y, 0.0, 1.0) * 0.55;
        sky = mix(sky, stormSky, moodB.x * 0.82);
    }

    float skyAlpha = clamp(smoothstep(-0.18, -0.02, rd.y), 0.0, 1.0);
    fragColor = vec4(sky, skyAlpha);
}
