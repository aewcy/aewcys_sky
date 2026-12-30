package com.aewcys.sky.mixin;

import com.aewcys.sky.client.compat.RenderEnvDetector;
import com.aewcys.sky.client.render.SkyMoodController;
import com.aewcys.sky.client.render.SkyStormEffectController;
import com.aewcys.sky.config.SkyConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 阴天/雷暴压暗客户端天空光照（不影响火把/灯笼等方块光，也不改动服务端天气）：
 * - 仅在独显体积云开启且目标维度生效时运行，开光影自动避让；
 * - 纯阴天把正午阳光柔和压到约 72% 阴凉亮度；黑云雷暴压到约 36%，夜间不反向提亮；
 * - 云内雷电闷闪瞬间短暂提亮一点天空光，天地联动更身临其境。
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelSkyDarkenMixin {

    @Inject(method = "getSkyDarken", at = @At("RETURN"), cancellable = true)
    private void aewcysSky$darkenGroundInStorm(float partialTick, CallbackInfoReturnable<Float> cir) {
        if (RenderEnvDetector.getActiveMode() != RenderEnvDetector.ActiveMode.HIGH_VOLUMETRIC) {
            return;
        }
        ClientLevel self = (ClientLevel) (Object) this;
        if (!SkyConfig.get().isDimensionEnabled(self.dimension().location().toString())) {
            return;
        }
        float wStorm = SkyMoodController.getWStorm();
        float wOvercast = SkyMoodController.getWOvercast();
        if (wStorm <= 0.01f && wOvercast <= 0.01f) {
            return;
        }
        float base = cir.getReturnValueF();
        float stormTarget = Mth.lerp(wStorm, base, 0.36f);
        float overcastTarget = Mth.lerp(wOvercast, base, 0.72f);
        float target = Math.min(base, Math.min(stormTarget, overcastTarget));
        if (wStorm > 0.01f && wOvercast > 0.01f) {
            float t = wStorm / Math.max(1e-4f, wStorm + wOvercast);
            target = Math.min(base, Mth.lerp(t, overcastTarget, stormTarget));
        }
        float flash = SkyStormEffectController.getGroundFlashPulse();
        if (flash > 0.002f) {
            target = Math.min(1.0f, target + flash * 1.45f);
        }
        cir.setReturnValue(Mth.clamp(target, 0.14f, 1.0f));
    }
}
