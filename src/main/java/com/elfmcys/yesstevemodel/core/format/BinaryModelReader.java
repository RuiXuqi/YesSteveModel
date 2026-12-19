package com.elfmcys.yesstevemodel.core.format;

import com.elfmcys.yesstevemodel.core.CoreBuffer;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.elfmcys.yesstevemodel.YesSteveModel.LOGGER;

/**
 * V3 二进制格式反序列化器：format &lt; 4 走 LegacyV1，4~15 走 LegacyV15，&gt; 15 走现代格式
 */
public class BinaryModelReader implements AutoCloseable {
    private final CoreBuffer buffer;
    private final int format;
    private final RawYsmModel model;

    public BinaryModelReader(byte[] data) {
        this.buffer = new CoreBuffer(data);
        this.format = (int) this.buffer.readDword();
        this.model = new RawYsmModel();
        this.model.formatVersion = this.format;
    }

    public BinaryModelReader(byte[] data, int format) {
        this.buffer = new CoreBuffer(data);
        this.format = format;
        this.model = new RawYsmModel();
        this.model.formatVersion = this.format;
    }

    public RawYsmModel deserialize() {
        return deserializeInternal(true);
    }

    public RawYsmModel deserializeKeepOpen() {
        return deserializeInternal(false);
    }

    private RawYsmModel deserializeInternal(boolean closeOnExit) {
        if (format < 4) {
            deserializeLegacyV1();
        } else if (format <= 15) {
            deserializeLegacyV15();
        } else {
            deserializeModern();
        }
        // 旧版格式可能出现有动画但没模型没贴图的箭矢条目
        model.projectiles.removeIf(sub -> sub.model == null || sub.textures.isEmpty());
        if (closeOnExit) {
            this.buffer.close();
        }
        return model;
    }

    public void parseFooter(RawYsmModel model) {
        try {
            if (format < 9) {
                return;
            }
            // format > 26 时此处另有版本号，否则版本号即 format
            if (format > 26) {
                model.footer.version = buffer.readVarInt();
            } else {
                model.footer.version = format;
            }
            model.footer.unkInt1 = buffer.readVarInt();
            model.footer.rand = buffer.readString();
            model.footer.time = buffer.readVarLong();
            model.footer.extra = buffer.readString();
            if (format >= 24) {
                model.footer.unkInt2 = buffer.readVarInt();
            }
        } catch (Throwable t) {
            LOGGER.error("Failed to parse YSM footer", t);
        }
    }

    public CoreBuffer buffer() {
        return buffer;
    }

    @Override
    public void close() {
        buffer.close();
    }

    private void deserializeLegacyV1() {
        int skipBytes = buffer.readVarInt();
        buffer.skipBytes(skipBytes);

        List<RawYsmModel.RawGeometry> tempModels = new ArrayList<>();
        int modelCount = buffer.readVarInt();
        for (int i = 0; i < modelCount; ++i) {
            int modelId = buffer.readVarInt();
            int mustBeOne = buffer.readVarInt();
            if (mustBeOne != 1) {
                throw new RuntimeException("Expected 1");
            }
            RawYsmModel.RawGeometry rawGeometry = parseModels();
            rawGeometry.modelType = modelId;
            tempModels.add(rawGeometry);
        }
        assignMainModels(tempModels);

        Map<Integer, RawYsmModel.RawAnimationFile> tempAnims = new HashMap<>();
        int animationBlobCount = buffer.readVarInt();
        for (int i = 0; i < animationBlobCount; ++i) {
            int animationId = buffer.readVarInt();
            int padding = buffer.readVarInt();
            if (padding != 1) {
                throw new RuntimeException("Expected 1");
            }
            RawYsmModel.RawAnimationFile rawAnimationFile = parseAnimations();

            String animKey = RawYsmModel.getAnimKeyFromType(animationId);
            if (animationId == 5) {
                RawYsmModel.RawSubEntity arrowEntity = getOrCreateArrowEntity();
                arrowEntity.animationFiles.put(animKey, rawAnimationFile);
            } else {
                model.mainEntity.animationFiles.put(animKey, rawAnimationFile);
            }
            rawAnimationFile.animType = animationId;
            tempAnims.put(animationId, rawAnimationFile);
        }

        List<RawYsmModel.RawTexture> tempTextures = new ArrayList<>();
        int customTextureCount = buffer.readVarInt();
        for (int i = 0; i < customTextureCount; ++i) {
            RawYsmModel.RawTexture tex = new RawYsmModel.RawTexture();
            tex.name = buffer.readString();
            if (format < 4) {
                int formatFlag = buffer.readVarInt();
                if (formatFlag != 0x01) {
                    throw new RuntimeException("Expected 0x01");
                }
            }
            tex.data = buffer.readByteArray();
            tex.width = buffer.readVarInt();
            tex.height = buffer.readVarInt();
            tex.imageFormat = -1; // 原始 RGBA

            // 箭矢贴图归入箭矢子实体
            if ("arrow.png".equals(tex.name)) {
                getOrCreateArrowEntity().textures.put(tex.name, tex);
            } else {
                model.mainEntity.textures.put(tex.name, tex);
            }
            tempTextures.add(tex);
        }

        // 模型/动画/贴图 hash 对照表回填
        int modelTableSize = buffer.readVarInt();
        for (int i = 0; i < modelTableSize; ++i) {
            int modelId = buffer.readVarInt();
            String modelHash = buffer.readString();
            for (RawYsmModel.RawGeometry tempModel : tempModels) {
                if (tempModel.modelType == modelId) {
                    tempModel.sha256 = modelHash;
                }
            }
        }

        int animationTableSize = buffer.readVarInt();
        for (int i = 0; i < animationTableSize; ++i) {
            int animationId = buffer.readVarInt();
            tempAnims.get(animationId).fileHash = buffer.readString();
        }

        int textureTableSize = buffer.readVarInt();
        for (int i = 0; i < textureTableSize; ++i) {
            String textureName = buffer.readString();
            String textureHash = buffer.readString();
            RawYsmModel.RawTexture tex = model.mainEntity.textures.get(textureName);
            if (tex != null) {
                tex.hash = textureHash;
            }
        }

        model.properties.sha256 = buffer.readString();
    }

    private void deserializeLegacyV15() {
        int skipBytes = buffer.readVarInt();
        buffer.skipBytes(skipBytes);

        List<RawYsmModel.RawGeometry> tempModels = new ArrayList<>();
        int modelCount = buffer.readVarInt();
        for (int i = 0; i < modelCount; ++i) {
            int modelId = buffer.readVarInt();
            int padding = buffer.readVarInt();
            if (padding != 1) {
                throw new RuntimeException("Expected 1");
            }
            RawYsmModel.RawGeometry rawGeometry = parseModels();
            rawGeometry.modelType = modelId;
            tempModels.add(rawGeometry);
        }
        assignMainModels(tempModels);

        Map<Integer, RawYsmModel.RawAnimationFile> tempAnims = new HashMap<>();
        int animationBlobCount = buffer.readVarInt();
        for (int i = 0; i < animationBlobCount; ++i) {
            int animationId = buffer.readVarInt();
            int padding = buffer.readVarInt();
            if (padding != 1) {
                throw new RuntimeException("Expected 1");
            }
            RawYsmModel.RawAnimationFile rawAnimationFile = parseAnimations();

            String animKey = RawYsmModel.getAnimKeyFromType(animationId);
            if (animationId == 5) {
                RawYsmModel.RawSubEntity arrowEntity = getOrCreateArrowEntity();
                arrowEntity.animationFiles.put(animKey, rawAnimationFile);
            } else {
                model.mainEntity.animationFiles.put(animKey, rawAnimationFile);
            }
            rawAnimationFile.animType = animationId;
            tempAnims.put(animationId, rawAnimationFile);
        }

        if (format > 9) {
            parseAnimationControllers(model.mainEntity.animationControllerFiles, false);
            int controllerTableSize = buffer.readVarInt();
            for (int i = 0; i < controllerTableSize; ++i) {
                String controllerName = buffer.readString();
                String controllerHash = buffer.readString();
                for (RawYsmModel.RawAnimationControllerFile file : model.mainEntity.animationControllerFiles) {
                    if (controllerName.equals(file.name)) {
                        file.hash = controllerHash;
                        break;
                    }
                }
            }
        }

        int customTextureCount = buffer.readVarInt();
        for (int i = 0; i < customTextureCount; ++i) {
            RawYsmModel.RawTexture tex = new RawYsmModel.RawTexture();
            tex.name = buffer.readString();
            tex.data = buffer.readByteArray();
            tex.width = buffer.readVarInt();
            tex.height = buffer.readVarInt();
            tex.imageFormat = -1; // 原始 RGBA

            int subTextureSize = buffer.readVarInt();
            for (int j = 0; j < subTextureSize; ++j) {
                RawYsmModel.RawTexture.SubTexture sub = new RawYsmModel.RawTexture.SubTexture();
                sub.specularType = buffer.readVarInt();
                sub.data = buffer.readByteArray();
                sub.width = buffer.readVarInt();
                sub.height = buffer.readVarInt();
                sub.imageFormat = -1; // 原始 RGBA
                tex.subTextures.add(sub);
            }

            // 箭矢贴图特判
            if ("/ARROW\\".equals(tex.name)) {
                getOrCreateArrowEntity().textures.put(tex.name, tex);
            } else {
                model.mainEntity.textures.put(tex.name, tex);
            }
        }

        if (format > 9) {
            parseSoundFiles();
            int soundTableCount = buffer.readVarInt();
            for (int i = 0; i < soundTableCount; ++i) {
                String soundName = buffer.readString();
                String soundHash = buffer.readString();
                RawYsmModel.RawDataFile sf = model.soundFiles.get(soundName);
                if (sf != null) {
                    sf.hash = soundHash;
                }
            }
        }

        List<RawYsmModel.RawImage> tempAvatars = new ArrayList<>();
        int extraTextureCount = buffer.readVarInt();
        for (int i = 0; i < extraTextureCount; ++i) {
            RawYsmModel.RawImage avatar = new RawYsmModel.RawImage();
            avatar.name = buffer.readString();
            avatar.data = buffer.readByteArray();
            avatar.width = buffer.readVarInt();
            avatar.height = buffer.readVarInt();
            avatar.format = -1; // 兼容旧版默认 RGBA
            tempAvatars.add(avatar);
        }

        // 模型/动画/贴图 hash 对照表回填
        int modelTableSize = buffer.readVarInt();
        for (int i = 0; i < modelTableSize; ++i) {
            int modelId = buffer.readVarInt();
            String modelHash = buffer.readString();
            for (RawYsmModel.RawGeometry tempModel : tempModels) {
                if (tempModel.modelType == modelId) {
                    tempModel.sha256 = modelHash;
                }
            }
        }

        int animationTableSize = buffer.readVarInt();
        for (int i = 0; i < animationTableSize; ++i) {
            int animationId = buffer.readVarInt();
            tempAnims.get(animationId).fileHash = buffer.readString();
        }

        int textureTableSize = buffer.readVarInt();
        for (int i = 0; i < textureTableSize; ++i) {
            String textureName = buffer.readString();
            String textureHash = buffer.readString();
            RawYsmModel.RawTexture tex = model.mainEntity.textures.get(textureName);
            if (tex != null) {
                tex.hash = textureHash;
            }
            int subTextureSize = buffer.readVarInt();
            for (int j = 0; j < subTextureSize; ++j) {
                int specularType = buffer.readVarInt();
                String subImageHash = buffer.readString();
                // 旧版丢了子贴图 hash，这里按 specularType 补回
                if (tex != null) {
                    for (RawYsmModel.RawTexture.SubTexture sub : tex.subTextures) {
                        if (sub.specularType == specularType) {
                            sub.hash = subImageHash;
                            break;
                        }
                    }
                }
            }
        }
        // 箭矢贴图曾并入主实体表，剔除
        for (RawYsmModel.RawSubEntity value : model.projectiles) {
            for (RawYsmModel.RawTexture rawTexture : value.textures.values()) {
                model.mainEntity.textures.remove(rawTexture.name);
            }
        }

        parseYSMJson();

        for (int i = 0; i < tempAvatars.size(); i++) {
            RawYsmModel.RawImage avatar = tempAvatars.get(i);
            if (i < model.metadata.authors.size()) {
                model.metadata.authors.get(i).avatar = avatar.name;
                model.metadata.authors.get(i).avatarImage = avatar;
            } else {
                model.metadata.extraAvatars.add(avatar);
            }
        }
    }

    private void deserializeModern() {
        parseSoundFiles();
        parseFunctionFiles();
        parseLanguageFiles();

        if (format < 26) {
            int subEntityTotalCount = buffer.readVarInt();
            for (int i = 0; i < subEntityTotalCount; ++i) {
                parseSubEntity(model.vehicles, i);
            }
            buffer.readVarInt(); // 尾部标记，恒为 0
        } else {
            int vehiclesTotalCount = buffer.readVarInt();
            for (int i = 0; i < vehiclesTotalCount; ++i) {
                parseSubEntity(model.vehicles, i);
            }
            int projectilesTotalCount = buffer.readVarInt();
            for (int i = 0; i < projectilesTotalCount; ++i) {
                parseSubEntity(model.projectiles, i);
            }
        }

        int entityFlag = buffer.readVarInt();
        if (entityFlag != 1) {
            throw new RuntimeException("Expected 1 after SubEntities");
        }

        int animationCount = buffer.readVarInt();
        for (int i = 0; i < animationCount; ++i) {
            int type = buffer.readVarInt();
            String hash = buffer.readString();
            RawYsmModel.RawAnimationFile animRef = parseAnimations();
            model.mainEntity.animationFiles.put(RawYsmModel.getAnimKeyFromType(type), animRef);
            animRef.animType = type;
            animRef.fileHash = hash;
        }

        parseAnimationControllers(model.mainEntity.animationControllerFiles, true);
        parseTextureFiles(model.mainEntity.textures);

        int modelTotalCount = buffer.readVarInt();
        List<RawYsmModel.RawGeometry> tempMainModels = new ArrayList<>();
        for (int i = 0; i < modelTotalCount; ++i) {
            int modelType = buffer.readVarInt();
            String hash = buffer.readString();
            RawYsmModel.RawGeometry geoRef = parseModels();
            geoRef.sha256 = hash;
            geoRef.modelType = modelType;
            tempMainModels.add(geoRef);
        }
        assignMainModels(tempMainModels);

        parseYSMJson();
    }

    private void parseSubEntity(List<RawYsmModel.RawSubEntity> targetList, int index) {
        RawYsmModel.RawSubEntity subEntity = new RawYsmModel.RawSubEntity();
        String legacySubModuleName = "";

        // format <= 26 时子实体名直接写在流里
        if (format <= 26) {
            legacySubModuleName = buffer.readString();
        }

        int animationCount = buffer.readVarInt();
        for (int i = 0; i < animationCount; ++i) {
            String hash = buffer.readString();
            RawYsmModel.RawAnimationFile rawAnimationFile = parseAnimations();
            subEntity.animationFiles.put("sub_anim", rawAnimationFile);
            rawAnimationFile.fileHash = hash;
        }

        parseAnimationControllers(subEntity.animationControllerFiles, false);

        RawYsmModel.RawTexture baseTex = new RawYsmModel.RawTexture();
        SpecialImageResult imgRes = parseSpecialImage();
        baseTex.hash = imgRes.hash;
        baseTex.data = imgRes.data;
        baseTex.width = buffer.readVarInt();
        baseTex.height = buffer.readVarInt();
        baseTex.imageFormat = buffer.readVarInt();
        baseTex.unknownFlag = buffer.readVarInt();
        baseTex.name = "base_texture_" + index;
        subEntity.textures.put(baseTex.name, baseTex);

        int subTextureSize = buffer.readVarInt();
        for (int i = 0; i < subTextureSize; ++i) {
            RawYsmModel.RawTexture.SubTexture subTex = new RawYsmModel.RawTexture.SubTexture();
            subTex.specularType = buffer.readVarInt();
            SpecialImageResult specRes = parseSpecialImage();
            subTex.hash = specRes.hash;
            subTex.data = specRes.data;
            subTex.width = buffer.readVarInt();
            subTex.height = buffer.readVarInt();
            subTex.imageFormat = buffer.readVarInt();
            subTex.unknownFlag = buffer.readVarInt();
            baseTex.subTextures.add(subTex);
        }

        String modelHash = buffer.readString();
        subEntity.model = parseModels();
        subEntity.model.sha256 = modelHash;

        if (format > 26) {
            int matchIdSize = buffer.readVarInt();
            subEntity.matchIds = new String[matchIdSize];
            for (int j = 0; j < matchIdSize; j++) {
                subEntity.matchIds[j] = buffer.readString();
            }
        } else {
            subEntity.matchIds = new String[]{legacySubModuleName.isEmpty() ? "unknown" : legacySubModuleName};
        }

        targetList.add(subEntity);
    }

    private RawYsmModel.RawGeometry parseModels() {
        RawYsmModel.RawGeometry geo = new RawYsmModel.RawGeometry();

        int boneCount = buffer.readVarInt();
        for (int i = 0; i < boneCount; i++) {
            RawYsmModel.RawBone bone = new RawYsmModel.RawBone();
            // parentName 在前，name 在立方体之后
            bone.parentName = buffer.readString();
            int cubeCount = buffer.readVarInt();

            for (int j = 0; j < cubeCount; j++) {
                RawYsmModel.RawCube cube = new RawYsmModel.RawCube();
                int faceCount = buffer.readVarInt();
                for (int k = 0; k < faceCount; k++) {
                    RawYsmModel.RawFace face = new RawYsmModel.RawFace();
                    face.normal = readVector3D();
                    for (int v = 0; v < 4; v++) {
                        face.positions[v] = readVector3D();
                        face.u[v] = buffer.readFloat();
                        face.v[v] = buffer.readFloat();
                    }
                    cube.faces.add(face);
                }
                cube.unkInt1 = buffer.readVarInt();
                cube.unkInt2 = buffer.readVarInt();
                cube.unkInt3 = buffer.readVarInt();
                bone.cubes.add(cube);
            }

            bone.name = buffer.readString();
            bone.unkPad1 = buffer.readVarInt();
            bone.unkPad2 = buffer.readVarInt();
            bone.unkPad3 = buffer.readVarInt();
            bone.unkPad4 = buffer.readVarInt();
            bone.unkPad5 = buffer.readVarInt();

            bone.pivot = readVector3D();
            bone.rotation = readVector3D();
            geo.bones.add(bone);
        }

        geo.identifier = buffer.readString();
        // 注意顺序：先高后宽
        geo.textureHeight = buffer.readFloat();
        geo.textureWidth = buffer.readFloat();
        geo.visibleBoundsHeight = buffer.readFloat();
        geo.visibleBoundsWidth = buffer.readFloat();

        int visibleBoundsOffsetSize = buffer.readVarInt();
        geo.visibleBoundsOffset = new float[visibleBoundsOffsetSize];
        for (int i = 0; i < visibleBoundsOffsetSize; i++) {
            geo.visibleBoundsOffset[i] = buffer.readFloat();
        }

        geo.unkFloat1 = buffer.readFloat();
        geo.unkFloat2 = buffer.readFloat();

        int hasInfoJsonFlag = buffer.readVarInt();
        if (hasInfoJsonFlag > 0) {
            parseLegacyYSMInfo();
        }

        geo.footerPad1 = buffer.readVarInt();
        geo.footerPad2 = buffer.readVarInt();
        geo.footerPad3 = buffer.readVarInt();

        return geo;
    }

    private void parseYSMJson() {
        model.properties.sha256 = buffer.readString();
        int isNewVersionYsm = buffer.readVarInt();

        if (isNewVersionYsm != 0) {
            if (format <= 15) {
                buffer.readVarInt(); // 未知字段
            }

            model.metadata.name = buffer.readString();
            model.metadata.tips = buffer.readString();
            model.metadata.licenseType = buffer.readString();
            model.metadata.licenseDescription = buffer.readString();

            int authorsCount = buffer.readVarInt();
            for (int i = 0; i < authorsCount; i++) {
                RawYsmModel.RawMetadata.Author author = new RawYsmModel.RawMetadata.Author();
                author.name = buffer.readString();
                author.role = buffer.readString();
                int contactsCount = buffer.readVarInt();
                for (int j = 0; j < contactsCount; j++) {
                    author.contacts.put(buffer.readString(), buffer.readString());
                }
                author.comment = buffer.readString();
                model.metadata.authors.add(author);
            }

            int linksCount = buffer.readVarInt();
            for (int i = 0; i < linksCount; i++) {
                model.metadata.links.put(buffer.readString(), buffer.readString());
            }
        }

        if (isNewVersionYsm == 0 && format <= 15) {
            return;
        }

        model.properties.widthScale = buffer.readFloat();
        model.properties.heightScale = buffer.readFloat();

        int extraAnimationsCount = buffer.readVarInt();
        for (int i = 0; i < extraAnimationsCount; i++) {
            try {
                model.properties.extraAnimations.put(buffer.readString(), buffer.readString());
            } catch (Throwable ex) {
                throw new RuntimeException("Error reading extra animations at index " + i, ex);
            }
        }

        if (format > 9) {
            int extraAnimationButtonsCount = buffer.readVarInt();
            for (int i = 0; i < extraAnimationButtonsCount; i++) {
                RawYsmModel.ExtraAnimationButton btn = new RawYsmModel.ExtraAnimationButton();
                btn.id = buffer.readString();
                btn.name = buffer.readString();
                buffer.readVarInt(); // 按钮填充位

                int formsCount = buffer.readVarInt();
                for (int j = 0; j < formsCount; j++) {
                    RawYsmModel.ConfigForm form = new RawYsmModel.ConfigForm();
                    form.type = buffer.readString();
                    form.title = buffer.readString();
                    form.description = buffer.readString();
                    form.defaultValue = buffer.readString();
                    form.step = buffer.readFloat();
                    form.min = buffer.readFloat();
                    form.max = buffer.readFloat();
                    int labelsSize = buffer.readVarInt();
                    for (int l = 0; l < labelsSize; l++) {
                        form.labels.put(buffer.readString(), buffer.readString());
                    }
                    btn.forms.add(form);
                }
                model.properties.extraAnimationButtons.add(btn);
            }

            int classifyCount = buffer.readVarInt();
            for (int i = 0; i < classifyCount; i++) {
                RawYsmModel.ExtraAnimationClassify classify = new RawYsmModel.ExtraAnimationClassify();
                classify.id = buffer.readString();
                int extrasCount = buffer.readVarInt();
                for (int j = 0; j < extrasCount; j++) {
                    classify.extras.put(buffer.readString(), buffer.readString());
                }
                model.properties.extraAnimationClassifies.add(classify);
            }
        }

        model.properties.defaultTexture = buffer.readString();
        model.properties.previewAnimation = buffer.readString();
        model.properties.isFree = buffer.readVarInt() != 0;

        if (format > 4) {
            model.properties.renderLayersFirst = buffer.readVarInt() != 0;
        }

        if (format >= 15) {
            model.properties.allCutout = buffer.readVarInt() != 0;
            model.properties.disablePreviewRotation = buffer.readVarInt() != 0;
        }

        if (format > 15) {
            model.properties.guiNoLighting = buffer.readVarInt() != 0;
            if (format >= 32) {
                model.properties.mergeMultilineExpr = buffer.readVarInt() != 0;
            }

            model.properties.guiForeground = buffer.readString();
            model.properties.guiBackground = buffer.readString();

            int avatarsCount = buffer.readVarInt();
            for (int i = 0; i < avatarsCount; i++) {
                RawYsmModel.RawImage avatar = new RawYsmModel.RawImage();
                avatar.name = buffer.readString();
                avatar.data = buffer.readByteArray();
                avatar.width = buffer.readVarInt();
                avatar.height = buffer.readVarInt();
                avatar.format = buffer.readVarInt();
                avatar.unknownFlag = buffer.readVarInt();
                if (i < model.metadata.authors.size()) {
                    model.metadata.authors.get(i).avatar = avatar.name;
                    model.metadata.authors.get(i).avatarImage = avatar;
                } else {
                    model.metadata.extraAvatars.add(avatar);
                }
            }
        }

        if (format <= 15) {
            return;
        }

        int backgroundImagesCount = buffer.readVarInt();
        for (int i = 0; i < backgroundImagesCount; i++) {
            RawYsmModel.RawImage bg = new RawYsmModel.RawImage();
            bg.name = buffer.readString();
            bg.data = buffer.readByteArray();
            bg.width = buffer.readVarInt();
            bg.height = buffer.readVarInt();
            bg.format = buffer.readVarInt();
            bg.unknownFlag = buffer.readVarInt();
            model.properties.backgroundImages.add(bg);
        }
    }

    private void parseLegacyYSMInfo() {
        model.metadata.name = buffer.readString();
        model.metadata.tips = buffer.readString();
        int extraAnimationsCount = buffer.readVarInt();
        for (int i = 0; i < extraAnimationsCount; i++) {
            buffer.readString(); // 额外动画名，读出后丢弃
        }
        int authorsCount = buffer.readVarInt();
        for (int i = 0; i < authorsCount; i++) {
            RawYsmModel.RawMetadata.Author author = new RawYsmModel.RawMetadata.Author();
            author.name = buffer.readString();
            model.metadata.authors.add(author);
        }
        model.metadata.licenseType = buffer.readString();
        model.properties.isFree = buffer.readVarInt() != 0;
    }

    private RawYsmModel.RawAnimationFile parseAnimations() {
        RawYsmModel.RawAnimationFile animFile = new RawYsmModel.RawAnimationFile();

        int animationCount = buffer.readVarInt();
        for (int animIndex = 0; animIndex < animationCount; ++animIndex) {
            RawYsmModel.RawAnimation anim = new RawYsmModel.RawAnimation();
            anim.name = buffer.readString();
            // 时间戳单位为 tick，存为秒
            anim.length = buffer.readFloat() / 20.0f;
            anim.loopMode = buffer.readVarInt();

            if (format > 9) {
                anim.unkInt1 = buffer.readVarInt();
                anim.unkInt2 = buffer.readVarInt();
                int blendWeightCount = buffer.readVarInt();
                for (int i = 0; i < blendWeightCount; i++) {
                    // 0x01 = float，0x02 = string
                    byte datatype = buffer.readByte();
                    if (datatype == 0x01) {
                        anim.blendWeight = buffer.readFloat();
                    } else if (datatype == 0x02) {
                        anim.blendWeight = buffer.readString();
                    }
                }
                anim.unkInt4 = buffer.readVarInt();
            }

            int boneCount = buffer.readVarInt();
            for (int i = 0; i < boneCount; ++i) {
                RawYsmModel.RawBoneAnimation ba = new RawYsmModel.RawBoneAnimation();
                ba.boneName = buffer.readString();
                parseChannel(ba.rotation);
                parseChannel(ba.position);
                parseChannel(ba.scale);
                anim.boneAnimations.add(ba);
            }

            int timelineGroupCount = buffer.readVarInt();
            for (int i = 0; i < timelineGroupCount; ++i) {
                RawYsmModel.RawTimelineEvent event = new RawYsmModel.RawTimelineEvent();
                int eventsCount = buffer.readVarInt();
                for (int j = 0; j < eventsCount; ++j) {
                    event.events.add(buffer.readString());
                }
                event.timestamp = buffer.readFloat() / 20.0f;
                anim.timelineEvents.add(event);
            }

            if (format > 9) {
                int soundEffectsCount = buffer.readVarInt();
                for (int i = 0; i < soundEffectsCount; i++) {
                    RawYsmModel.RawSoundEffect sfx = new RawYsmModel.RawSoundEffect();
                    sfx.effectName = buffer.readString();
                    sfx.timestamp = buffer.readFloat() / 20.0f;
                    anim.soundEffects.add(sfx);
                }
            }
            animFile.animations.put(anim.name, anim);
        }

        return animFile;
    }

    private void parseChannel(List<RawYsmModel.RawKeyframe> channel) {
        int keyframeCount = buffer.readVarInt();
        if (keyframeCount == 0) {
            return;
        }

        for (int i = 0; i < keyframeCount; i++) {
            RawYsmModel.RawKeyframe kf = new RawYsmModel.RawKeyframe();
            kf.timestamp = buffer.readFloat() / 20.0f;
            kf.interpolationMode = buffer.readVarInt();

            Object[] firstData = new Object[3];
            for (int j = 0; j < 3; j++) {
                byte datatype = buffer.readByte();
                if (datatype == 0x01) {
                    firstData[j] = buffer.readFloat();
                } else if (datatype == 0x02) {
                    firstData[j] = buffer.readString();
                }
            }

            kf.hasPreData = buffer.readVarInt() > 0;
            if (kf.hasPreData) {
                // 有 preData 时第一组是 preData，标志位之后才是 postData
                for (int j = 0; j < 3; j++) {
                    byte datatype = buffer.readByte();
                    if (datatype == 0x01) {
                        kf.postData[j] = buffer.readFloat();
                    } else if (datatype == 0x02) {
                        kf.postData[j] = buffer.readString();
                    }
                }
                kf.preData = firstData;
            } else {
                kf.postData = firstData;
            }
            channel.add(kf);
        }
    }

    private void parseAnimationControllers(List<RawYsmModel.RawAnimationControllerFile> targetList, boolean readName) {
        int controllerCount = buffer.readVarInt();
        for (int i = 0; i < controllerCount; i++) {
            RawYsmModel.RawAnimationControllerFile file = new RawYsmModel.RawAnimationControllerFile();

            if (format <= 15) {
                buffer.readVarInt(); // 旧版控制器带一个未知整数，IR 未保留
                file.name = "legacy_controller_" + i;
            } else {
                if (readName) {
                    file.name = buffer.readString();
                }
                file.hash = buffer.readString();
            }

            parseAnimationControllerBody(file.controllers);
            targetList.add(file);
        }
    }

    private void parseAnimationControllerBody(Map<String, RawYsmModel.RawAnimationController> targetMap) {
        int animationCount = buffer.readVarInt();
        for (int animIndex = 0; animIndex < animationCount; ++animIndex) {
            RawYsmModel.RawAnimationController entry = new RawYsmModel.RawAnimationController();
            entry.animationName = buffer.readString();
            entry.initialState = buffer.readString();

            int statesCount = buffer.readVarInt();
            for (int s = 0; s < statesCount; s++) {
                RawYsmModel.RawControllerState state = new RawYsmModel.RawControllerState();
                state.name = buffer.readString();

                int animationsSize = buffer.readVarInt();
                for (int j = 0; j < animationsSize; j++) {
                    state.animations.add(new AbstractMap.SimpleEntry<>(buffer.readString(), buffer.readString()));
                }
                int transitionsSize = buffer.readVarInt();
                for (int j = 0; j < transitionsSize; j++) {
                    state.transitions.add(new AbstractMap.SimpleEntry<>(buffer.readString(), buffer.readString()));
                }
                int onEntryCount = buffer.readVarInt();
                for (int j = 0; j < onEntryCount; j++) {
                    state.onEntry.add(buffer.readString());
                }
                int onExitCount = buffer.readVarInt();
                for (int j = 0; j < onExitCount; j++) {
                    state.onExit.add(buffer.readString());
                }
                // blend_transition：非 0 读单值，0 读映射表
                if (buffer.readVarInt() != 0) {
                    state.blendTransitionValue = buffer.readFloat();
                } else {
                    int blendTransitionsCount = buffer.readVarInt();
                    for (int j = 0; j < blendTransitionsCount; j++) {
                        state.blendTransitions.put(buffer.readFloat(), buffer.readFloat());
                    }
                }
                state.blendViaShortestPath = buffer.readVarInt() != 0;
                // 控制器状态音效为 format > 26 新增
                if (format > 26) {
                    int soundEffectsCount = buffer.readVarInt();
                    for (int j = 0; j < soundEffectsCount; j++) {
                        state.soundEffects.add(buffer.readString());
                    }
                }
                entry.states.add(state);
            }
            targetMap.put(entry.animationName, entry);
        }
    }

    private void parseSoundFiles() {
        int soundCount = buffer.readVarInt();
        for (int i = 0; i < soundCount; i++) {
            String soundName = buffer.readString();
            String hash = "";
            if (format > 15) {
                hash = buffer.readString();
            }
            byte[] data = buffer.readByteArray();
            model.soundFiles.put(soundName, new RawYsmModel.RawDataFile(hash, data));
        }
    }

    private void parseFunctionFiles() {
        int functionCount = buffer.readVarInt();
        for (int i = 0; i < functionCount; i++) {
            String functionName = buffer.readString();
            String hash = buffer.readString();
            byte[] data = buffer.readByteArray();
            model.functionFiles.put(functionName, new RawYsmModel.RawDataFile(hash, data));
        }
    }

    private void parseLanguageFiles() {
        int languageCount = buffer.readVarInt();
        for (int i = 0; i < languageCount; i++) {
            String languageName = buffer.readString();
            String hash = buffer.readString();
            int nodesCount = buffer.readVarInt();
            Map<String, String> langMap = new java.util.LinkedHashMap<>();
            for (int j = 0; j < nodesCount; j++) {
                langMap.put(buffer.readString(), buffer.readString());
            }
            model.languageFiles.put(languageName, new RawYsmModel.RawLanguageFile(hash, langMap));
        }
    }

    private void parseTextureFiles(Map<String, RawYsmModel.RawTexture> targetMap) {
        int textureCount = buffer.readVarInt();
        for (int i = 0; i < textureCount; i++) {
            RawYsmModel.RawTexture tex = new RawYsmModel.RawTexture();
            tex.name = buffer.readString();
            tex.hash = buffer.readString();
            tex.data = buffer.readByteArray();
            tex.width = buffer.readVarInt();
            tex.height = buffer.readVarInt();
            tex.imageFormat = buffer.readVarInt();
            tex.unknownFlag = buffer.readVarInt();

            int subTextureSize = buffer.readVarInt();
            for (int j = 0; j < subTextureSize; j++) {
                RawYsmModel.RawTexture.SubTexture subTex = new RawYsmModel.RawTexture.SubTexture();
                subTex.specularType = buffer.readVarInt();
                SpecialImageResult specRes = parseSpecialImage();
                subTex.hash = specRes.hash;
                subTex.data = specRes.data;
                subTex.width = buffer.readVarInt();
                subTex.height = buffer.readVarInt();
                subTex.imageFormat = buffer.readVarInt();
                subTex.unknownFlag = buffer.readVarInt();
                tex.subTextures.add(subTex);
            }
            targetMap.put(tex.name, tex);
        }
    }

    private SpecialImageResult parseSpecialImage() {
        String imageHash = buffer.readString();
        byte[] imageData = buffer.readByteArray();
        return new SpecialImageResult(imageHash, imageData);
    }

    private float[] readVector3D() {
        return new float[]{buffer.readFloat(), buffer.readFloat(), buffer.readFloat()};
    }

    private void assignMainModels(List<RawYsmModel.RawGeometry> tempMainModels) {
        for (RawYsmModel.RawGeometry tempMainModel : tempMainModels) {
            switch (tempMainModel.modelType) {
                case 1 -> model.mainEntity.mainModel = tempMainModel;
                case 2 -> model.mainEntity.armModel = tempMainModel;
                case 3 -> {
                    // 箭矢模型归入 projectiles，matchIds 固定为 minecraft:arrow
                    RawYsmModel.RawSubEntity subEntity = getOrCreateArrowEntity();
                    subEntity.model = tempMainModel;
                }
                default -> throw new RuntimeException("Unknown model type: " + tempMainModel.modelType);
            }
        }
    }

    private RawYsmModel.RawSubEntity getOrCreateArrowEntity() {
        for (RawYsmModel.RawSubEntity sub : model.projectiles) {
            if (sub.matchIds != null && sub.matchIds.length > 0 && "minecraft:arrow".equals(sub.matchIds[0])) {
                return sub;
            }
        }
        RawYsmModel.RawSubEntity newSub = new RawYsmModel.RawSubEntity();
        newSub.matchIds = new String[]{"minecraft:arrow"};
        model.projectiles.add(newSub);
        return newSub;
    }

    private static class SpecialImageResult {
        public String hash;
        public byte[] data;

        public SpecialImageResult(String hash, byte[] data) {
            this.hash = hash;
            this.data = data;
        }
    }
}
