package com.aewcys.sky.client.render;

import com.aewcys.sky.AewcysSkyMod;
import com.aewcys.sky.api.SkyAtmosphereAPI;
import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.config.SkyConfig;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 独立 GL33 Nubis 写实体积云渲染器（仅在无外部光影启用时运行）：
 * - 绑定三套 Nubis 噪声贴图（128³ Perlin-Worley + 32³ Worley 细节 + 256² 天气分布图）
 * - 先在离屏缓冲光线步进（默认 0.75x，可调 0.35x~1.0x），再预乘 Alpha 双线性贴回主缓冲
 * - 全量保存/恢复 GL 状态，切回体积云时防抖 10 帧避开 Iris/Voxy 切管线脏状态
 */
public final class VolumetricCloudRenderer {
    private static final float PLANET_RADIUS = 260000.0f;
    private static final int SHADER_SETTLE_FRAMES = 10;

    private static final ResourceLocation VERT_RES = ResourceLocation.fromNamespaceAndPath(AewcysSkyMod.MODID, "shaders/core/volumetric_clouds.vsh");
    private static final ResourceLocation FRAG_SKY_RES = ResourceLocation.fromNamespaceAndPath(AewcysSkyMod.MODID, "shaders/core/sky_dome.fsh");
    private static final ResourceLocation FRAG_CLOUD_RES = ResourceLocation.fromNamespaceAndPath(AewcysSkyMod.MODID, "shaders/core/volumetric_clouds.fsh");
    private static final ResourceLocation FRAG_COMP_RES = ResourceLocation.fromNamespaceAndPath(AewcysSkyMod.MODID, "shaders/core/cloud_composite.fsh");

    private static boolean initialized = false;
    private static int settleFramesRemaining = SHADER_SETTLE_FRAMES;
    private static int skyProgram = 0;
    private static int cloudProgram = 0;
    private static int compositeProgram = 0;
    private static int emptyVao = 0;
    private static CloudNoiseGenerator.TextureSuite noiseSuite = null;
    private static int offscreenFbo = 0;
    private static int offscreenColorTex = 0;
    private static int fboWidth = 0;
    private static int fboHeight = 0;

    private static int uBaseShape3D, uDetail3D, uWeatherMap, uSceneDepth;
    private static int uInvProj, uInvView, uCameraPos, uTime, uSunAngle, uRain;
    private static int uPlanetRadius, uCloudBaseY, uCloudTopY;
    private static int uDensity, uCoverage, uCloudSpeed, uDetailErosion, uSilverLining, uEasternTint, uCirrusStrength, uHideGround;
    private static int uPrevMoodA, uPrevMoodB, uNextMoodA, uNextMoodB;
    private static int uFrontDirPos, uFrontOriginRelXZ, uWindOffset, uTowerOffset, uCirrusOffset;
    private static int uLightningPos0, uLightningPos1, uLightningPower;
    private static int uExternalMoodBlend, uExternalMoodTint, uExternalDensityBoost;
    private static int uPrimarySteps, uLightSteps, uCloudTex;
    private static int uSkyBaseShape3D, uSkyDetail3D, uSkyInvProj, uSkyInvView;
    private static int uSkyTime, uSkySunAngle, uSkyEasternTint, uSkyLightningPower;
    private static int uSkyPrevMoodA, uSkyPrevMoodB, uSkyNextMoodA, uSkyNextMoodB;
    private static int uSkyFrontDirPos, uSkyFrontOriginRelXZ;

    private static final Matrix4f INV_PROJ = new Matrix4f();
    private static final Matrix4f INV_VIEW = new Matrix4f();
    private static final FloatBuffer MAT_BUF = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT_BUF = BufferUtils.createIntBuffer(4);
    private static final ByteBuffer MASK_BUF = BufferUtils.createByteBuffer(4);

    private VolumetricCloudRenderer() {
    }

    /**
     * 在 AFTER_SKY 阶段独立绘制全分辨率天空穹顶/日月/星空/银河（严格在地形与 Voxy 远山之前，零遮挡）。
     */
    public static void renderSky(
            ClientLevel level, Camera camera, Matrix4f modelViewMatrix, Matrix4f projectionMatrix, float partialTick) {
        if (RenderEnvDetector.getActiveMode() != RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            settleFramesRemaining = SHADER_SETTLE_FRAMES;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }
        if (!initialized && settleFramesRemaining > 0) {
            settleFramesRemaining--;
            return;
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        VIEWPORT_BUF.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT_BUF);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        MASK_BUF.clear();
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, MASK_BUF);
        int prevBlendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int prevBlendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int prevBlendSrcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int prevBlendDstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);

        try {
            if (!ensureInitialized(mc.getResourceManager())) {
                return;
            }
            SkyConfig cfg = SkyConfig.get();
            Vec3 camPos = camera.getPosition();

            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL30.glBindVertexArray(emptyVao);

            GL20.glUseProgram(skyProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, noiseSuite.baseShape3D());
            GL20.glUniform1i(uSkyBaseShape3D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, noiseSuite.detailErosion3D());
            GL20.glUniform1i(uSkyDetail3D, 1);

            INV_PROJ.set(projectionMatrix).invert();
            INV_VIEW.set(modelViewMatrix).invert();
            uploadMat4(uSkyInvProj, INV_PROJ);
            uploadMat4(uSkyInvView, INV_VIEW);
            GL20.glUniform1f(uSkyTime, (level.getGameTime() + partialTick) / 20.0f);
            GL20.glUniform1f(uSkySunAngle, level.getTimeOfDay(partialTick) * Mth.TWO_PI);
            GL20.glUniform1f(uSkyEasternTint, cfg.easternPalette ? Math.max(0.45f, cfg.duskPurpleStrength) : cfg.duskPurpleStrength);
            GL20.glUniform4f(uSkyPrevMoodA,
                    SkyMoodController.getPrevWeight(0),
                    SkyMoodController.getPrevWeight(1),
                    SkyMoodController.getPrevWeight(2),
                    SkyMoodController.getPrevWeight(3));
            GL20.glUniform3f(uSkyPrevMoodB,
                    SkyMoodController.getPrevWeight(4),
                    SkyMoodController.getPrevWeight(5),
                    SkyMoodController.getPrevWeight(6));
            GL20.glUniform4f(uSkyNextMoodA,
                    SkyMoodController.getNextWeight(0),
                    SkyMoodController.getNextWeight(1),
                    SkyMoodController.getNextWeight(2),
                    SkyMoodController.getNextWeight(3));
            GL20.glUniform3f(uSkyNextMoodB,
                    SkyMoodController.getNextWeight(4),
                    SkyMoodController.getNextWeight(5),
                    SkyMoodController.getNextWeight(6));
            GL20.glUniform4f(uSkyFrontDirPos,
                    SkyMoodController.getFrontDirX(),
                    SkyMoodController.getFrontDirZ(),
                    SkyMoodController.getFrontDist(),
                    SkyMoodController.getFrontHalfWidth());
            GL20.glUniform2f(uSkyFrontOriginRelXZ,
                    SkyMoodController.getFrontOriginRelX(camPos),
                    SkyMoodController.getFrontOriginRelZ(camPos));
            GL20.glUniform2f(uSkyLightningPower,
                    SkyStormEffectController.getPower(0),
                    SkyStormEffectController.getPower(1));

            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } catch (Throwable ex) {
            RenderEnvDetector.markVolumetricShaderBroken(ex.getMessage());
            dispose();
        } finally {
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            GL13.glActiveTexture(prevActiveTex);

            GL30.glBindVertexArray(prevVao);
            GL20.glUseProgram(prevProgram);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
            GL11.glViewport(VIEWPORT_BUF.get(0), VIEWPORT_BUF.get(1), VIEWPORT_BUF.get(2), VIEWPORT_BUF.get(3));
            GL14.glBlendFuncSeparate(prevBlendSrcRgb, prevBlendDstRgb, prevBlendSrcA, prevBlendDstA);
            setCap(GL11.GL_BLEND, prevBlend);
            setCap(GL11.GL_DEPTH_TEST, prevDepthTest);
            setCap(GL11.GL_CULL_FACE, prevCull);
            GL11.glDepthMask(prevDepthMask);
            GL11.glColorMask(MASK_BUF.get(0) != 0, MASK_BUF.get(1) != 0, MASK_BUF.get(2) != 0, MASK_BUF.get(3) != 0);
            GlStateManager._bindTexture(0);
        }
    }

    public static void render(
            ClientLevel level, Camera camera, Matrix4f modelViewMatrix, Matrix4f projectionMatrix, float partialTick) {
        if (RenderEnvDetector.getActiveMode() != RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            settleFramesRemaining = SHADER_SETTLE_FRAMES;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }
        if (!initialized && settleFramesRemaining > 0) {
            settleFramesRemaining--;
            return;
        }

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        VIEWPORT_BUF.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT_BUF);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        MASK_BUF.clear();
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, MASK_BUF);
        int prevBlendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int prevBlendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int prevBlendSrcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int prevBlendDstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);

        try {
            if (!ensureInitialized(mc.getResourceManager())) {
                return;
            }
            SkyConfig cfg = SkyConfig.get();
            int targetW = Math.max(64, Math.round(mainTarget.width * cfg.renderScale));
            int targetH = Math.max(64, Math.round(mainTarget.height * cfg.renderScale));
            if (!ensureOffscreenTarget(targetW, targetH)) {
                return;
            }

            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glColorMask(true, true, true, true);
            GL30.glBindVertexArray(emptyVao);

            // ---------- Pass 1: Nubis 球壳体积云光线步进 ----------
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, offscreenFbo);
            GL11.glViewport(0, 0, fboWidth, fboHeight);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

            GL20.glUseProgram(cloudProgram);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, noiseSuite.baseShape3D());
            GL20.glUniform1i(uBaseShape3D, 0);

            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, noiseSuite.detailErosion3D());
            GL20.glUniform1i(uDetail3D, 1);

            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseSuite.weatherMap2D());
            GL20.glUniform1i(uWeatherMap, 2);

            GL13.glActiveTexture(GL13.GL_TEXTURE3);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, mainTarget.getDepthTextureId());
            GL20.glUniform1i(uSceneDepth, 3);

            INV_PROJ.set(projectionMatrix).invert();
            INV_VIEW.set(modelViewMatrix).invert();
            uploadMat4(uInvProj, INV_PROJ);
            uploadMat4(uInvView, INV_VIEW);

            Vec3 camPos = camera.getPosition();
            GL20.glUniform3f(uCameraPos, (float) camPos.x, (float) camPos.y, (float) camPos.z);
            GL20.glUniform1f(uTime, (level.getGameTime() + partialTick) / 20.0f);
            GL20.glUniform1f(uSunAngle, level.getTimeOfDay(partialTick) * Mth.TWO_PI);
            GL20.glUniform1f(uRain, level.getRainLevel(partialTick));

            GL20.glUniform1f(uPlanetRadius, PLANET_RADIUS);
            GL20.glUniform1f(uCloudBaseY, cfg.lowCloudMinY);
            GL20.glUniform1f(uCloudTopY, cfg.lowCloudMaxY);

            GL20.glUniform1f(uDensity, cfg.cloudDensity);
            GL20.glUniform1f(uCoverage, cfg.cloudCoverage);
            GL20.glUniform1f(uCloudSpeed, cfg.cloudSpeed);
            GL20.glUniform1f(uDetailErosion, cfg.indigoShadowStrength);
            GL20.glUniform1f(uSilverLining, cfg.sunScatterWarmth);
            GL20.glUniform1f(uEasternTint, cfg.easternPalette ? Math.max(0.45f, cfg.duskPurpleStrength) : cfg.duskPurpleStrength);
            GL20.glUniform1f(uCirrusStrength, cfg.enableCirrus ? cfg.cirrusStrength : 0.0f);
            GL20.glUniform1f(uHideGround, SkyAltitudeController.shouldHideGround() ? 1.0f : 0.0f);
            GL20.glUniform4f(uPrevMoodA,
                    SkyMoodController.getPrevWeight(0),
                    SkyMoodController.getPrevWeight(1),
                    SkyMoodController.getPrevWeight(2),
                    SkyMoodController.getPrevWeight(3));
            GL20.glUniform3f(uPrevMoodB,
                    SkyMoodController.getPrevWeight(4),
                    SkyMoodController.getPrevWeight(5),
                    SkyMoodController.getPrevWeight(6));
            GL20.glUniform4f(uNextMoodA,
                    SkyMoodController.getNextWeight(0),
                    SkyMoodController.getNextWeight(1),
                    SkyMoodController.getNextWeight(2),
                    SkyMoodController.getNextWeight(3));
            GL20.glUniform3f(uNextMoodB,
                    SkyMoodController.getNextWeight(4),
                    SkyMoodController.getNextWeight(5),
                    SkyMoodController.getNextWeight(6));
            GL20.glUniform4f(uFrontDirPos,
                    SkyMoodController.getFrontDirX(),
                    SkyMoodController.getFrontDirZ(),
                    SkyMoodController.getFrontDist(),
                    SkyMoodController.getFrontHalfWidth());
            GL20.glUniform2f(uFrontOriginRelXZ,
                    SkyMoodController.getFrontOriginRelX(camPos),
                    SkyMoodController.getFrontOriginRelZ(camPos));
            GL20.glUniform2f(uWindOffset,
                    SkyMoodController.getWindOffsetX(),
                    SkyMoodController.getWindOffsetZ());
            GL20.glUniform2f(uTowerOffset,
                    SkyMoodController.getTowerOffsetX(),
                    SkyMoodController.getTowerOffsetZ());
            GL20.glUniform2f(uCirrusOffset,
                    SkyMoodController.getCirrusOffsetX(),
                    SkyMoodController.getCirrusOffsetZ());

            org.joml.Vector3f lookVec = camera.getLookVector();
            SkyStormEffectController.update(
                    level, camPos, new Vec3(lookVec.x, lookVec.y, lookVec.z),
                    cfg.lowCloudMinY, cfg.lowCloudMaxY, SkyMoodController.getStormPresence(), mc.isPaused());
            GL20.glUniform4f(uLightningPos0,
                    SkyStormEffectController.getRelX(0, camPos),
                    SkyStormEffectController.getWorldY(0),
                    SkyStormEffectController.getRelZ(0, camPos),
                    SkyStormEffectController.getRadius(0));
            GL20.glUniform4f(uLightningPos1,
                    SkyStormEffectController.getRelX(1, camPos),
                    SkyStormEffectController.getWorldY(1),
                    SkyStormEffectController.getRelZ(1, camPos),
                    SkyStormEffectController.getRadius(1));
            GL20.glUniform2f(uLightningPower,
                    SkyStormEffectController.getPower(0),
                    SkyStormEffectController.getPower(1));

            int moodRgb = SkyAtmosphereAPI.getExternalMoodTintRgb();
            GL20.glUniform1f(uExternalMoodBlend, SkyAtmosphereAPI.getExternalMoodBlend());
            GL20.glUniform3f(uExternalMoodTint,
                    ((moodRgb >> 16) & 0xFF) / 255.0f,
                    ((moodRgb >> 8) & 0xFF) / 255.0f,
                    (moodRgb & 0xFF) / 255.0f);
            GL20.glUniform1f(uExternalDensityBoost, SkyAtmosphereAPI.getExternalCloudDensityBoost());

            GL20.glUniform1i(uPrimarySteps, cfg.raymarchStepsLow);
            GL20.glUniform1i(uLightSteps, cfg.raymarchStepsMid);

            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            // ---------- Pass 2: 预乘 Alpha 合成回主缓冲 ----------
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
            GL11.glViewport(VIEWPORT_BUF.get(0), VIEWPORT_BUF.get(1), VIEWPORT_BUF.get(2), VIEWPORT_BUF.get(3));
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL20.glUseProgram(compositeProgram);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, offscreenColorTex);
            GL20.glUniform1i(uCloudTex, 0);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } catch (Throwable ex) {
            RenderEnvDetector.markVolumetricShaderBroken(ex.getMessage());
            dispose();
        } finally {
            GL13.glActiveTexture(GL13.GL_TEXTURE3);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL13.glActiveTexture(prevActiveTex);

            GL30.glBindVertexArray(prevVao);
            GL20.glUseProgram(prevProgram);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
            GL11.glViewport(VIEWPORT_BUF.get(0), VIEWPORT_BUF.get(1), VIEWPORT_BUF.get(2), VIEWPORT_BUF.get(3));
            GL14.glBlendFuncSeparate(prevBlendSrcRgb, prevBlendDstRgb, prevBlendSrcA, prevBlendDstA);
            setCap(GL11.GL_BLEND, prevBlend);
            setCap(GL11.GL_DEPTH_TEST, prevDepthTest);
            setCap(GL11.GL_CULL_FACE, prevCull);
            GL11.glDepthMask(prevDepthMask);
            GL11.glColorMask(MASK_BUF.get(0) != 0, MASK_BUF.get(1) != 0, MASK_BUF.get(2) != 0, MASK_BUF.get(3) != 0);
            GlStateManager._bindTexture(0);
        }
    }

    private static boolean ensureInitialized(ResourceManager rm) {
        if (initialized) {
            return skyProgram != 0 && cloudProgram != 0 && compositeProgram != 0 && noiseSuite != null;
        }
        initialized = true;
        try {
            String vertSrc = readResource(rm, VERT_RES);
            String skyFragSrc = readResource(rm, FRAG_SKY_RES);
            String cloudFragSrc = readResource(rm, FRAG_CLOUD_RES);
            String compFragSrc = readResource(rm, FRAG_COMP_RES);

            skyProgram = linkProgram(vertSrc, skyFragSrc, "sky_dome");
            cloudProgram = linkProgram(vertSrc, cloudFragSrc, "volumetric_clouds");
            compositeProgram = linkProgram(vertSrc, compFragSrc, "cloud_composite");
            emptyVao = GL30.glGenVertexArrays();
            noiseSuite = CloudNoiseGenerator.createSuite();

            uSkyBaseShape3D = GL20.glGetUniformLocation(skyProgram, "uBaseShape3D");
            uSkyDetail3D = GL20.glGetUniformLocation(skyProgram, "uDetail3D");
            uSkyInvProj = GL20.glGetUniformLocation(skyProgram, "uInvProj");
            uSkyInvView = GL20.glGetUniformLocation(skyProgram, "uInvView");
            uSkyTime = GL20.glGetUniformLocation(skyProgram, "uTime");
            uSkySunAngle = GL20.glGetUniformLocation(skyProgram, "uSunAngle");
            uSkyEasternTint = GL20.glGetUniformLocation(skyProgram, "uEasternTint");
            uSkyPrevMoodA = GL20.glGetUniformLocation(skyProgram, "uPrevMoodA");
            uSkyPrevMoodB = GL20.glGetUniformLocation(skyProgram, "uPrevMoodB");
            uSkyNextMoodA = GL20.glGetUniformLocation(skyProgram, "uNextMoodA");
            uSkyNextMoodB = GL20.glGetUniformLocation(skyProgram, "uNextMoodB");
            uSkyFrontDirPos = GL20.glGetUniformLocation(skyProgram, "uFrontDirPos");
            uSkyFrontOriginRelXZ = GL20.glGetUniformLocation(skyProgram, "uFrontOriginRelXZ");
            uSkyLightningPower = GL20.glGetUniformLocation(skyProgram, "uLightningPower");

            uBaseShape3D = GL20.glGetUniformLocation(cloudProgram, "uBaseShape3D");
            uDetail3D = GL20.glGetUniformLocation(cloudProgram, "uDetail3D");
            uWeatherMap = GL20.glGetUniformLocation(cloudProgram, "uWeatherMap");
            uSceneDepth = GL20.glGetUniformLocation(cloudProgram, "uSceneDepth");
            uInvProj = GL20.glGetUniformLocation(cloudProgram, "uInvProj");
            uInvView = GL20.glGetUniformLocation(cloudProgram, "uInvView");
            uCameraPos = GL20.glGetUniformLocation(cloudProgram, "uCameraPos");
            uTime = GL20.glGetUniformLocation(cloudProgram, "uTime");
            uSunAngle = GL20.glGetUniformLocation(cloudProgram, "uSunAngle");
            uRain = GL20.glGetUniformLocation(cloudProgram, "uRain");
            uPlanetRadius = GL20.glGetUniformLocation(cloudProgram, "uPlanetRadius");
            uCloudBaseY = GL20.glGetUniformLocation(cloudProgram, "uCloudBaseY");
            uCloudTopY = GL20.glGetUniformLocation(cloudProgram, "uCloudTopY");
            uDensity = GL20.glGetUniformLocation(cloudProgram, "uDensity");
            uCoverage = GL20.glGetUniformLocation(cloudProgram, "uCoverage");
            uCloudSpeed = GL20.glGetUniformLocation(cloudProgram, "uCloudSpeed");
            uDetailErosion = GL20.glGetUniformLocation(cloudProgram, "uDetailErosion");
            uSilverLining = GL20.glGetUniformLocation(cloudProgram, "uSilverLining");
            uEasternTint = GL20.glGetUniformLocation(cloudProgram, "uEasternTint");
            uCirrusStrength = GL20.glGetUniformLocation(cloudProgram, "uCirrusStrength");
            uHideGround = GL20.glGetUniformLocation(cloudProgram, "uHideGround");
            uPrevMoodA = GL20.glGetUniformLocation(cloudProgram, "uPrevMoodA");
            uPrevMoodB = GL20.glGetUniformLocation(cloudProgram, "uPrevMoodB");
            uNextMoodA = GL20.glGetUniformLocation(cloudProgram, "uNextMoodA");
            uNextMoodB = GL20.glGetUniformLocation(cloudProgram, "uNextMoodB");
            uFrontDirPos = GL20.glGetUniformLocation(cloudProgram, "uFrontDirPos");
            uFrontOriginRelXZ = GL20.glGetUniformLocation(cloudProgram, "uFrontOriginRelXZ");
            uWindOffset = GL20.glGetUniformLocation(cloudProgram, "uWindOffset");
            uTowerOffset = GL20.glGetUniformLocation(cloudProgram, "uTowerOffset");
            uCirrusOffset = GL20.glGetUniformLocation(cloudProgram, "uCirrusOffset");
            uLightningPos0 = GL20.glGetUniformLocation(cloudProgram, "uLightningPos0");
            uLightningPos1 = GL20.glGetUniformLocation(cloudProgram, "uLightningPos1");
            uLightningPower = GL20.glGetUniformLocation(cloudProgram, "uLightningPower");
            uExternalMoodBlend = GL20.glGetUniformLocation(cloudProgram, "uExternalMoodBlend");
            uExternalMoodTint = GL20.glGetUniformLocation(cloudProgram, "uExternalMoodTint");
            uExternalDensityBoost = GL20.glGetUniformLocation(cloudProgram, "uExternalDensityBoost");
            uPrimarySteps = GL20.glGetUniformLocation(cloudProgram, "uPrimarySteps");
            uLightSteps = GL20.glGetUniformLocation(cloudProgram, "uLightSteps");

            uCloudTex = GL20.glGetUniformLocation(compositeProgram, "uCloudTex");

            SkyConfig cfg = SkyConfig.get();
            AewcysSkyMod.LOGGER.info(
                    "[天象云海] Nubis v6 初始化完成 | 包络={}..{}m (厚{}m) | 云态={} | 覆盖={} 浓度={} 侵蚀={} 卷云={}/{} | 分辨率={} 步数={}/{}",
                    Math.round(cfg.lowCloudMinY), Math.round(cfg.lowCloudMaxY), Math.round(cfg.lowCloudMaxY - cfg.lowCloudMinY),
                    cfg.cloudMoodOverride.labelZh,
                    cfg.cloudCoverage, cfg.cloudDensity, cfg.indigoShadowStrength,
                    cfg.enableCirrus, cfg.cirrusStrength, cfg.renderScale, cfg.raymarchStepsLow, cfg.raymarchStepsMid);
            return true;
        } catch (Throwable ex) {
            dispose();
            RenderEnvDetector.markVolumetricShaderBroken(ex.getMessage());
            return false;
        }
    }

    private static boolean ensureOffscreenTarget(int w, int h) {
        if (offscreenFbo != 0 && offscreenColorTex != 0 && fboWidth == w && fboHeight == h) {
            return true;
        }
        deleteOffscreenTarget();
        int prevFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        try {
            offscreenFbo = GL30.glGenFramebuffers();
            offscreenColorTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, offscreenColorTex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F, w, h, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, (ByteBuffer) null);

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, offscreenFbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, offscreenColorTex, 0);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA8, w, h, 0,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
                if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    throw new IllegalStateException("离屏云缓冲不完整: status=" + status);
                }
            }
            fboWidth = w;
            fboHeight = h;
            return true;
        } catch (Throwable ex) {
            deleteOffscreenTarget();
            RenderEnvDetector.markVolumetricShaderBroken(ex.getMessage());
            return false;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
        }
    }

    private static int linkProgram(String vertSrc, String fragSrc, String label) {
        int vs = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, label + ".vsh");
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, label + ".fsh");
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(prog);
            GL20.glDeleteProgram(prog);
            throw new IllegalStateException("着色器链接失败 (" + label + "): " + log);
        }
        return prog;
    }

    private static int compileShader(int type, String src, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("着色器编译失败 (" + label + "): " + log);
        }
        return shader;
    }

    private static String readResource(ResourceManager rm, ResourceLocation id) throws IOException {
        try (InputStream in = rm.getResourceOrThrow(id).open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void uploadMat4(int location, Matrix4f m) {
        MAT_BUF.clear();
        m.get(MAT_BUF);
        GL20.glUniformMatrix4fv(location, false, MAT_BUF);
    }

    private static void setCap(int cap, boolean enabled) {
        if (enabled) GL11.glEnable(cap); else GL11.glDisable(cap);
    }

    private static void deleteOffscreenTarget() {
        if (offscreenColorTex != 0) {
            GL11.glDeleteTextures(offscreenColorTex);
            offscreenColorTex = 0;
        }
        if (offscreenFbo != 0) {
            GL30.glDeleteFramebuffers(offscreenFbo);
            offscreenFbo = 0;
        }
        fboWidth = 0;
        fboHeight = 0;
    }

    public static void notifyInactive() {
        settleFramesRemaining = SHADER_SETTLE_FRAMES;
        SkyStormEffectController.reset();
    }

    public static void dispose() {
        SkyStormEffectController.reset();
        deleteOffscreenTarget();
        if (noiseSuite != null) {
            GL11.glDeleteTextures(noiseSuite.baseShape3D());
            GL11.glDeleteTextures(noiseSuite.detailErosion3D());
            GL11.glDeleteTextures(noiseSuite.weatherMap2D());
            noiseSuite = null;
        }
        if (emptyVao != 0) {
            GL30.glDeleteVertexArrays(emptyVao);
            emptyVao = 0;
        }
        if (skyProgram != 0) {
            GL20.glDeleteProgram(skyProgram);
            skyProgram = 0;
        }
        if (cloudProgram != 0) {
            GL20.glDeleteProgram(cloudProgram);
            cloudProgram = 0;
        }
        if (compositeProgram != 0) {
            GL20.glDeleteProgram(compositeProgram);
            compositeProgram = 0;
        }
        initialized = false;
        settleFramesRemaining = SHADER_SETTLE_FRAMES;
    }
}
