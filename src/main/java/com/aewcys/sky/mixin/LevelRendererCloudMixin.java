package com.aewcys.sky.mixin;

import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.client.render.SkyAltitudeController;
import com.aewcys.sky.client.render.SkyMoodController;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 极简渲染钩子（仅两处，不影响实体、光影或非白名单维度）：
 * 1) 独显体积云启用时抑制原版薄片云，防止两套云重叠；
 * 2) 高空穿过高云层（含滞回缓冲）时跳过地面区块网格绘制，后台区块仍照常加载。
 *    order = 500 确保先于 Sodium 的默认 1000 注入执行。
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererCloudMixin {

    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true, order = 500)
    private void aewcysSky$hideVanillaClouds(
            PoseStack poseStack, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
            float partialTick, double camX, double camY, double camZ, CallbackInfo ci) {
        if (SkyAltitudeController.isOverworldOrEnabledDimension()
                && RenderEnvDetector.getActiveMode() == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            ci.cancel();
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true, order = 500)
    private void aewcysSky$hideGroundAboveHighClouds(
            RenderType renderType, double x, double y, double z,
            Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        if (SkyAltitudeController.shouldHideGround()
                && SkyAltitudeController.isOverworldOrEnabledDimension()
                && RenderEnvDetector.getActiveMode() == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            ci.cancel();
        }
    }

    /**
     * 统一调度「云—光—雨」：当前云态尚未聚起乌云（wStorm < 0.35）时不画原版雨雪，
     * 杜绝蓝天大太阳底下倾盆大雨（包括 F8 预览晴空时的雨丝屏蔽）。
     */
    @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true, order = 500)
    private void aewcysSky$syncRainWithClouds(
            LightTexture lightTexture, float partialTick, double camX, double camY, double camZ, CallbackInfo ci) {
        if (SkyAltitudeController.isOverworldOrEnabledDimension()
                && RenderEnvDetector.getActiveMode() == RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC
                && SkyMoodController.getWStorm() < 0.35f) {
            ci.cancel();
        }
    }
}
