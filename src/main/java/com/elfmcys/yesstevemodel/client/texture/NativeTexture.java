package com.elfmcys.yesstevemodel.client.texture;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.info.type.PBRTextureType;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

// setPBRTextures 由模型组装器调用
public class NativeTexture extends AbstractTexture implements PBRTextureSet {
    // 编码后的图像数据（PNG/JPEG/BMP），在 Java 堆上由 GC 管理
    private final byte[] data;
    private final int width;
    private final int height;
    private Map<PBRTextureType, NativeTexture> pbrTextures = Reference2ReferenceMaps.emptyMap();

    public NativeTexture(byte[] data, int width, int height) {
        this.data = data;
        this.width = width;
        this.height = height;
    }

    @Override
    public void load(@NotNull ResourceManager resourceManager) {
        if (!RenderSystem.isOnRenderThreadOrInit()) {
            RenderSystem.recordRenderCall(this::doLoad);
        } else {
            this.doLoad();
        }
    }

    private void doLoad() {
        GlStateManager._bindTexture(getId());
        upload();
    }

    private void upload() {
        try (NativeImage image = NativeImage.read(new ByteArrayInputStream(this.data))) {
            TextureUtil.prepareImage(getId(), 0, this.width, this.height);
            image.upload(0, 0, 0, 0, 0, this.width, this.height, false, true, false, false);
        } catch (IOException e) {
            YesSteveModel.LOGGER.error("Failed to upload texture", e);
        }
    }

    // 由模型组装器调用
    public void setPBRTextures(Map<PBRTextureType, NativeTexture> pbrTextures) {
        this.pbrTextures = Reference2ReferenceMaps.unmodifiable(new Reference2ReferenceOpenHashMap<>(pbrTextures));
    }

    public Map<PBRTextureType, ? extends AbstractTexture> getPBRTextures() {
        return pbrTextures;
    }
}
