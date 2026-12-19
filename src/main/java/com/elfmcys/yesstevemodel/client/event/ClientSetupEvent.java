package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.client.animation.AnimationRegister;
import com.elfmcys.yesstevemodel.client.compat.*;
import com.elfmcys.yesstevemodel.client.compat.backpack.sophisticated.SophisticatedCompat;
import com.elfmcys.yesstevemodel.client.compat.bettercombat.BetterCombatCompat;
import com.elfmcys.yesstevemodel.client.compat.carryon.CarryOnCompat;
import com.elfmcys.yesstevemodel.client.compat.create.CreateCompat;
import com.elfmcys.yesstevemodel.client.compat.curios.CuriosCompat;
import com.elfmcys.yesstevemodel.client.compat.immersivemelodies.ImmersiveMelodiesCompat;
import com.elfmcys.yesstevemodel.client.compat.ironsspellbooks.IronsSpellBooksCompat;
import com.elfmcys.yesstevemodel.client.compat.parcool.ParCoolCompat;
import com.elfmcys.yesstevemodel.client.compat.realcamera.RealCameraCompat;
import com.elfmcys.yesstevemodel.client.compat.simplehat.SimpleHatsCompat;
import com.elfmcys.yesstevemodel.client.compat.slashblade.SlashBladeCompat;
import com.elfmcys.yesstevemodel.client.compat.swarfare.SWarfareCompat;
import com.elfmcys.yesstevemodel.client.compat.swem.SwemCompat;
import com.elfmcys.yesstevemodel.client.compat.tacz.TACZCompat;
import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.client.TlmClientCompat;
import com.elfmcys.yesstevemodel.client.gui.overlay.DebugAnimationScreen;
import com.elfmcys.yesstevemodel.client.gui.overlay.ExtraPlayerScreen;
import com.elfmcys.yesstevemodel.client.gui.overlay.LoadingStateScreen;
import com.elfmcys.yesstevemodel.client.input.*;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoader;
import net.minecraftforge.fml.ModLoadingStage;
import net.minecraftforge.fml.ModLoadingWarning;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.loading.LoadingModList;
import org.apache.commons.lang3.tuple.Pair;

import java.util.Optional;

import static net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.DEBUG_TEXT;

@Mod.EventBusSubscriber(value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public class ClientSetupEvent {
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        if (!YesSteveModel.isAvailable()) {
            return;
        }

        AnimationRegister.registerAnimationState();

        event.enqueueWork(() -> {
            CuriosCompat.init();
            FirstPersonCompat.init();
            RealCameraCompat.init();
            PlayerAnimatorCompat.init();
            BetterCombatCompat.init();
            IrisCompat.init();
            ARCompat.init();
            OptifineCompat.init();
            CosmeticArmorCompat.init();
            ElytraSlotCompat.init();
            TACZCompat.init();
            SWarfareCompat.init();
            TlmClientCompat.init();
            CarryOnCompat.init();
            ParCoolCompat.init();
            SlashBladeCompat.init();
            SwemCompat.init();
            CreateCompat.init();
            SophisticatedCompat.init();
            SimpleHatsCompat.init();
            ImmersiveMelodiesCompat.init();
            IronsSpellBooksCompat.init();
            SimplePlaneCompat.init();
            ImmersiveAircraftCompat.init();

            checkCompatibility(ParCoolCompat.getCompatibilityWarning());
            checkCompatibility(SophisticatedCompat.getCompatibilityWarning());
            informIncompatible("epicfight", "Epic Fight");

            // 一定要放在最后
            initCoreClient();
        });
    }

    private static void checkCompatibility(Optional<Pair<String, String>> infoHolder) {
        infoHolder.ifPresent(info -> {
            ModLoader.get().addWarning(new ModLoadingWarning(
                    LoadingModList.get().getModFileById(YesSteveModel.MOD_ID).getMods().get(0), ModLoadingStage.SIDED_SETUP,
                    "error.yes_steve_model.incompatible_mod_version", info.getKey(), info.getValue()));
        });
    }

    private static void informIncompatible(String modId, String modName) {
        if (LoadingModList.get().getModFileById(modId) != null) {
            ModLoader.get().addWarning(new ModLoadingWarning(
                    LoadingModList.get().getModFileById(YesSteveModel.MOD_ID).getMods().get(0), ModLoadingStage.SIDED_SETUP,
                    "error.yes_steve_model.incompatible_mod", modName));
        }
    }

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(PlayerModelScreenKey.PLAYER_MODEL_KEY);

        if (!YesSteveModel.isAvailable()) {
            return;
        }

        event.register(AnimationRouletteKey.ANIMATION_ROULETTE_KEY);
        event.register(AnimationRouletteKey.LOCK_ROULETTE_KEY);
        event.register(DebugAnimationKey.DEBUG_ANIMATION_KEY);
        event.register(ExtraPlayerConfigKey.EXTRA_PLAYER_RENDER_KEY);
        ExtraAnimationKey.registerKeyBinding(event);
    }

    @SubscribeEvent
    public static void onRegisterGuiOverlays(RegisterGuiOverlaysEvent event) {
        if (!YesSteveModel.isAvailable()) {
            return;
        }
        event.registerAbove(DEBUG_TEXT.id(), "ysm_debug_info", DebugAnimationScreen.getGuiOverlay());
        event.registerAbove(DEBUG_TEXT.id(), "ysm_extra_player", new ExtraPlayerScreen());
        event.registerAbove(DEBUG_TEXT.id(), "ysm_loading_state", new LoadingStateScreen());
    }

    private static void initCoreClient() {
        Component error = (Component) nInitCoreClient();
        if (error != null) {
            throw new RuntimeException("YSM Client Initialization Failed: " + error.getString(256));
        }
        ClientModelManager.loadDefaultModel();
    }

    public static Object nInitCoreClient() {
        // 确认 LWJGL 的 OpenGL 绑定可用，此处处于 mod 初始化线程，不触碰 GL 上下文
        try {
            Class.forName("org.lwjgl.opengl.GL11C");
            Class.forName("org.lwjgl.opengl.GL20");
            return null;
        } catch (Throwable e) {
            return Component.literal("YSM Client Init Failed: " + e.getMessage());
        }
    }
}
