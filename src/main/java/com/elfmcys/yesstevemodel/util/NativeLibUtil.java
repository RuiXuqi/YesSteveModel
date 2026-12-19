package com.elfmcys.yesstevemodel.util;

import com.elfmcys.yesstevemodel.YesSteveModel;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.ModLoadingStage;
import net.minecraftforge.fml.ModLoadingWarning;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * core 运行环境检测
 * <p>
 * core 已内置于 mod 中，这里只保留平台与启动器环境的探测
 */
public final class NativeLibUtil {
    /**
     * Android 环境下的 Java 启动器运行时提供的必须的环境变量
     */
    private static final String MOD_ANDROID_RUNTIME_ENV = "MOD_ANDROID_RUNTIME";

    /**
     * 当前环境是否可以加载运行 core
     */
    private static boolean AVAILABLE = false;

    /**
     * 是否运行于手机平台，用于添加特定兼容性内容
     */
    private static boolean MOBILE_PLATFORM = false;

    /**
     * 不支持当前平台的提示信息
     */
    private static Component UNSUPPORTED_MSG;
    private static String UNSUPPORTED_MSG_KEY;
    private static Object[] UNSUPPORTED_MSG_CTX;
    private static String UNSUPPORTED_MSG_STR;

    /**
     * 检测运行环境并初始化 core
     */
    public static void loadCoreLibrary() throws IOException {
        detectPlatform();
        AVAILABLE = true;
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static boolean isMobilePlatform() {
        return MOBILE_PLATFORM;
    }

    public static Component getUnsupportedMsg() {
        return UNSUPPORTED_MSG;
    }

    public static String getUnsupportedMsgStr() {
        return UNSUPPORTED_MSG_STR;
    }

    /**
     * 检测平台环境
     */
    private static void detectPlatform() {
        String modAndroidRuntimeDir = System.getenv(MOD_ANDROID_RUNTIME_ENV);
        if (StringUtils.isNotBlank(modAndroidRuntimeDir)) {
            MOBILE_PLATFORM = true;
        }
    }

    @SuppressWarnings("removal")
    public static ModLoadingWarning getUnavailableWarning() {
        return new ModLoadingWarning(
                ModLoadingContext.get().getActiveContainer().getModInfo(),
                ModLoadingStage.SIDED_SETUP,
                UNSUPPORTED_MSG_KEY, UNSUPPORTED_MSG_CTX);
    }
}
