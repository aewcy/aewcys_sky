package com.aewcys.sky.client.gui;

import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.client.render.SkyAltitudeController;
import com.aewcys.sky.client.render.SkyMoodController;
import com.aewcys.sky.client.render.VolumetricCloudRenderer;
import com.aewcys.sky.config.SkyConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * F8 实时半透明调参面板（Nubis 写实体积云内核版）。
 */
public class SkyTuningScreen extends Screen {
    private static final int PANEL_X = 12;
    private static final int PANEL_Y = 12;
    private static final int PANEL_W = 248;

    private int activeTab = 0; // 0: 高度与预设, 1: 云体与光照, 2: 档位与性能
    private int panelH = 264;

    public SkyTuningScreen() {
        super(Component.literal("天象云海 · Nubis 实时调参"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        SkyConfig cfg = SkyConfig.get();

        int x = PANEL_X + 10;
        int w = PANEL_W - 20;
        int tabW = (w - 8) / 3;

        addTabButton(x, PANEL_Y + 26, tabW, "高度", 0);
        addTabButton(x + tabW + 4, PANEL_Y + 26, tabW, "云体", 1);
        addTabButton(x + (tabW + 4) * 2, PANEL_Y + 26, tabW, "性能", 2);

        int y = PANEL_Y + 52;
        if (activeTab == 0) {
            int half = (w - 4) / 2;
            addRenderableWidget(Button.builder(
                            Component.literal(cfg.activePreset == SkyConfig.AltitudePreset.VANILLA ? "● 原版高度" : "原版高度"),
                            b -> {
                                cfg.applyPreset(SkyConfig.AltitudePreset.VANILLA);
                                rebuild();
                            })
                    .bounds(x, y, half, 18).build());
            addRenderableWidget(Button.builder(
                            Component.literal(cfg.activePreset == SkyConfig.AltitudePreset.MOUNTAIN_700 ? "● 700m+大山" : "700m+大山"),
                            b -> {
                                cfg.applyPreset(SkyConfig.AltitudePreset.MOUNTAIN_700);
                                rebuild();
                            })
                    .bounds(x + half + 4, y, half, 18).build());
            y += 22;

            addRenderableWidget(Button.builder(
                            Component.literal("云态: " + cfg.cloudMoodOverride.labelZh + "（点击切换预览）"),
                            b -> {
                                SkyMoodController.CloudMood[] vals = SkyMoodController.CloudMood.values();
                                cfg.cloudMoodOverride = vals[(cfg.cloudMoodOverride.ordinal() + 1) % vals.length];
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;

            addSlider(x, y, w, 300, 2000, cfg.lowCloudMinY,
                    v -> "云底高度: " + Math.round(v) + "m",
                    v -> {
                        float thick = Math.max(300, cfg.lowCloudMaxY - cfg.lowCloudMinY);
                        cfg.lowCloudMinY = v;
                        cfg.lowCloudMaxY = v + thick;
                        cfg.sanitize();
                    });
            y += 20;
            float curThick = Math.max(300, cfg.lowCloudMaxY - cfg.lowCloudMinY);
            addSlider(x, y, w, 400, 2400, curThick,
                    v -> "总包络厚度: " + Math.round(v) + "m",
                    v -> {
                        cfg.lowCloudMaxY = cfg.lowCloudMinY + v;
                        cfg.sanitize();
                    });
            y += 20;
            addSlider(x, y, w, 1200, 4000, cfg.groundHideY,
                    v -> "停画原版近景: " + Math.round(v) + "m",
                    v -> {
                        cfg.groundHideY = v;
                        cfg.groundFadeStartY = Math.max(cfg.lowCloudMaxY - 80, v - 100);
                        cfg.groundRestoreY = Math.max(cfg.lowCloudMaxY, v - 60);
                        cfg.sanitize();
                    });
            y += 22;
            addRenderableWidget(Button.builder(
                            Component.literal("高空隐藏地面: " + (cfg.hideGroundAtHighAltitude ? "开" : "关")),
                            b -> {
                                cfg.hideGroundAtHighAltitude = !cfg.hideGroundAtHighAltitude;
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;
            addSlider(x, y, w, 0.0f, 1.0f, cfg.valleyMistStrength,
                    v -> String.format(Locale.ROOT, "环境薄雾(0=还远山): %.2f", v),
                    v -> cfg.valleyMistStrength = v);
            y += 22;
        } else if (activeTab == 1) {
            addSlider(x, y, w, 0.15f, 0.88f, cfg.cloudCoverage,
                    v -> String.format(Locale.ROOT, "云量覆盖: %.0f%%", v * 100),
                    v -> cfg.cloudCoverage = v);
            y += 20;
            addSlider(x, y, w, 0.25f, 1.80f, cfg.cloudDensity,
                    v -> String.format(Locale.ROOT, "云体浓度: %.2f", v),
                    v -> cfg.cloudDensity = v);
            y += 20;
            addSlider(x, y, w, 0.10f, 0.60f, cfg.indigoShadowStrength,
                    v -> String.format(Locale.ROOT, "菜花边缘侵蚀: %.2f", v),
                    v -> cfg.indigoShadowStrength = v);
            y += 20;
            addSlider(x, y, w, 0.30f, 2.20f, cfg.sunScatterWarmth,
                    v -> String.format(Locale.ROOT, "向阳银边透光: %.2f", v),
                    v -> cfg.sunScatterWarmth = v);
            y += 20;
            addSlider(x, y, w, 0.0f, 3.0f, cfg.cloudSpeed,
                    v -> String.format(Locale.ROOT, "行云速度: %.2fx", v),
                    v -> cfg.cloudSpeed = v);
            y += 22;
            int half = (w - 4) / 2;
            addRenderableWidget(Button.builder(
                            Component.literal("高空卷云: " + (cfg.enableCirrus ? "开" : "关")),
                            b -> {
                                cfg.enableCirrus = !cfg.enableCirrus;
                                rebuild();
                            })
                    .bounds(x, y, half, 18).build());
            addSlider(x + half + 4, y + 1, half, 0.0f, 0.80f, cfg.cirrusStrength,
                    v -> String.format(Locale.ROOT, "浓度 %.2f", v),
                    v -> cfg.cirrusStrength = v);
            y += 22;
            addRenderableWidget(Button.builder(
                            Component.literal("国风韵味染色: " + (cfg.easternPalette ? "开" : "关(纯写实)")),
                            b -> {
                                cfg.easternPalette = !cfg.easternPalette;
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;
            addSlider(x, y, w, 0.0f, 1.0f, cfg.duskPurpleStrength,
                    v -> String.format(Locale.ROOT, "紫气/晚照混入: %.2f", v),
                    v -> cfg.duskPurpleStrength = v);
            y += 22;
        } else {
            addRenderableWidget(Button.builder(
                            Component.literal("模组总开关: " + (cfg.enabled ? "开启" : "关闭")),
                            b -> {
                                cfg.enabled = !cfg.enabled;
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;
            addRenderableWidget(Button.builder(
                            Component.literal("档位覆盖: " + overrideLabel(cfg.qualityOverride)),
                            b -> {
                                SkyConfig.QualityOverride[] vals = SkyConfig.QualityOverride.values();
                                cfg.qualityOverride = vals[(cfg.qualityOverride.ordinal() + 1) % vals.length];
                                if (cfg.qualityOverride == SkyConfig.QualityOverride.HIGH_VOLUMETRIC) {
                                    RenderEnvDetector.resetShaderBrokenFlag();
                                    VolumetricCloudRenderer.dispose();
                                }
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;
            addSlider(x, y, w, 0.35f, 1.00f, cfg.renderScale,
                    v -> String.format(Locale.ROOT, "画云分辨率: %.0f%%", v * 100),
                    v -> cfg.renderScale = Math.round(v * 20.0f) / 20.0f);
            y += 20;
            addSlider(x, y, w, 24, 112, cfg.raymarchStepsLow,
                    v -> "主光线步数: " + Math.round(v),
                    v -> cfg.raymarchStepsLow = Math.round(v));
            y += 20;
            addSlider(x, y, w, 3, 8, cfg.raymarchStepsMid,
                    v -> "光照散射步数: " + Math.round(v),
                    v -> cfg.raymarchStepsMid = Math.round(v));
            y += 22;
            addRenderableWidget(Button.builder(
                            Component.literal("简化档微调雾色: " + (cfg.tintFogInFallback ? "开" : "关")),
                            b -> {
                                cfg.tintFogInFallback = !cfg.tintFogInFallback;
                                rebuild();
                            })
                    .bounds(x, y, w, 18).build());
            y += 22;
        }

        int btnY = y + 36;
        panelH = (btnY + 28) - PANEL_Y;
        int third = (w - 8) / 3;
        addRenderableWidget(Button.builder(Component.literal("保存配置"), b -> {
            SkyConfig.save();
            if (Minecraft.getInstance().player != null) {
                Minecraft.getInstance().player.displayClientMessage(Component.literal("§a[天象云海] 配置已保存"), true);
            }
        }).bounds(x, btnY, third, 18).build());
        addRenderableWidget(Button.builder(Component.literal("恢复默认"), b -> {
            cfg.resetDefaults();
            SkyConfig.save();
            rebuild();
        }).bounds(x + third + 4, btnY, third, 18).build());
        addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(x + (third + 4) * 2, btnY, third, 18).build());
    }

    private void addTabButton(int x, int y, int w, String label, int tabIndex) {
        String text = (activeTab == tabIndex) ? ("【" + label + "】") : label;
        addRenderableWidget(Button.builder(Component.literal(text), b -> {
            activeTab = tabIndex;
            rebuild();
        }).bounds(x, y, w, 18).build());
    }

    private void addSlider(int x, int y, int w, float min, float max, float current,
                           Function<Float, String> labelFn, Consumer<Float> setter) {
        double norm = Math.max(0.0, Math.min(1.0, (current - min) / Math.max(1e-4, max - min)));
        addRenderableWidget(new AbstractSliderButton(x, y, w, 16, Component.literal(labelFn.apply(current)), norm) {
            @Override
            protected void updateMessage() {
                float val = min + (float) (this.value * (max - min));
                setMessage(Component.literal(labelFn.apply(val)));
            }

            @Override
            protected void applyValue() {
                float val = min + (float) (this.value * (max - min));
                setter.accept(val);
            }
        });
    }

    private void rebuild() {
        this.init(this.minecraft, this.width, this.height);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(PANEL_X, PANEL_Y, PANEL_X + PANEL_W, PANEL_Y + panelH, 0xCC141B22);
        g.renderOutline(PANEL_X, PANEL_Y, PANEL_W, panelH, 0xFF7FA6A2);
        g.drawString(this.font, "§f天象云海 §7· Nubis 写实内核 (F8)", PANEL_X + 10, PANEL_Y + 9, 0xFFFFFF);

        int infoY = PANEL_Y + panelH - 56;
        String modeName = RenderEnvDetector.getActiveMode().labelZh;
        double camY = (minecraft != null && minecraft.gameRenderer != null)
                ? minecraft.gameRenderer.getMainCamera().getPosition().y : 0.0;
        String groundStr = SkyAltitudeController.shouldHideGround() ? "§e已停画省算力" : "§a正常渲染";
        g.drawString(this.font, String.format(Locale.ROOT, "§f%s §8| §f%.0fm §8| §e%s",
                modeName, camY, SkyMoodController.getCurrentEffectiveMood().labelZh),
                PANEL_X + 10, infoY, 0xDDDDDD);
        String gpuShort = RenderEnvDetector.getGpuRenderer();
        if (gpuShort.length() > 26) {
            gpuShort = gpuShort.substring(0, 26) + "…";
        }
        g.drawString(this.font, "§7地面: " + groundStr + " §8| §7" + gpuShort,
                PANEL_X + 10, infoY + 12, 0xCCCCCC);
        if (RenderEnvDetector.isVolumetricShaderBroken()) {
            g.drawString(this.font, "§c着色器异常已降级，详看日志", PANEL_X + 10, infoY + 23, 0xFF8888);
        }

        super.render(g, mouseX, mouseY, partialTick);
    }

    private static String overrideLabel(SkyConfig.QualityOverride ov) {
        return switch (ov) {
            case AUTO -> "自动";
            case HIGH_VOLUMETRIC -> "强开体积云";
            case LIGHT_FALLBACK -> "简化档";
            case SHADER_YIELD -> "光影退让";
        };
    }
}
