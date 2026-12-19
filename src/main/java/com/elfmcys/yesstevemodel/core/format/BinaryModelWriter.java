package com.elfmcys.yesstevemodel.core.format;

import com.elfmcys.yesstevemodel.core.CoreBuffer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.elfmcys.yesstevemodel.YesSteveModel.LOGGER;

/**
 * V3 二进制格式序列化器，用于服务器缓存与同步下发，仅支持 format &gt;= 26 的现代格式
 */
public final class BinaryModelWriter {

    private BinaryModelWriter() {
    }

    public static CoreBuffer serialize(RawYsmModel model, int format, boolean writeFooter) {
        if (format < 26) {
            throw new UnsupportedOperationException();
        }
        CoreBuffer buf = CoreBuffer.create();
        writeModern(buf, model, format);
        if (writeFooter) {
            writeFooter(buf, model);
        }
        return buf;
    }

    private static void writeFooter(CoreBuffer buf, RawYsmModel model) {
        // 读取端按固定布局读取全部字段，无数据时写默认值
        buf.writeVarInt(model.footer.version != 0 ? model.footer.version : 65535);
        buf.writeVarInt(model.footer.unkInt1);
        buf.writeString(model.footer.rand != null ? model.footer.rand : "");
        buf.writeVarLong(model.footer.time);
        buf.writeString(model.footer.extra != null ? model.footer.extra : "");
        buf.writeVarInt(model.footer.unkInt2);
    }

    private static void writeModern(CoreBuffer buf, RawYsmModel model, int format) {
        writeSoundFiles(buf, model.soundFiles, format);
        writeFunctionFiles(buf, model.functionFiles);
        writeLanguageFiles(buf, model.languageFiles);
        writeSubEntities(buf, model.vehicles, format);
        writeSubEntities(buf, model.projectiles, format);
        buf.writeVarInt(1); // 未知标记，恒为 1

        Map<String, RawYsmModel.RawAnimationFile> mainAnimFiles = model.mainEntity.animationFiles;
        buf.writeVarInt(mainAnimFiles.size());
        for (RawYsmModel.RawAnimationFile animFile : mainAnimFiles.values()) {
            buf.writeVarInt(animFile.animType);
            buf.writeString(animFile.fileHash != null ? animFile.fileHash : "");
            writeAnimationFileContent(buf, animFile, format);
        }

        writeAnimationControllers(buf, model.mainEntity.animationControllerFiles, format, true);
        writeTextureFiles(buf, model.mainEntity.textures);

        List<RawYsmModel.RawGeometry> geoList = new ArrayList<>();
        if (model.mainEntity.mainModel != null) {
            geoList.add(model.mainEntity.mainModel);
        }
        if (model.mainEntity.armModel != null) {
            geoList.add(model.mainEntity.armModel);
        }

        buf.writeVarInt(geoList.size());
        for (RawYsmModel.RawGeometry geo : geoList) {
            buf.writeVarInt(geo.modelType);
            buf.writeString(geo.sha256 != null ? geo.sha256 : "");
            writeGeometry(buf, geo);
        }

        writeYsmJson(buf, model, format);
    }

    private static void writeSubEntities(CoreBuffer buf, List<RawYsmModel.RawSubEntity> entities, int format) {
        buf.writeVarInt(entities.size());
        for (RawYsmModel.RawSubEntity sub : entities) {
            if (format <= 26) {
                buf.writeString(sub.matchIds != null && sub.matchIds.length > 0 ? sub.matchIds[0] : "unknown");
            }

            buf.writeVarInt(sub.animationFiles.size());
            for (RawYsmModel.RawAnimationFile animFile : sub.animationFiles.values()) {
                buf.writeString(animFile.fileHash != null ? animFile.fileHash : "");
                writeAnimationFileContent(buf, animFile, format);
            }

            writeAnimationControllers(buf, sub.animationControllerFiles, format, false);

            RawYsmModel.RawTexture baseTex = sub.textures.values().iterator().next();
            byte[] baseData = baseTex.data;
            int baseFormat = baseTex.imageFormat;
            if (baseFormat == -1) {
                baseData = convertRgbaToPng(baseData, baseTex.width, baseTex.height);
                baseFormat = 2;
            }
            writeSpecialImage(buf, baseTex.hash, baseData);
            buf.writeVarInt(baseTex.width);
            buf.writeVarInt(baseTex.height);
            buf.writeVarInt(baseFormat);
            buf.writeVarInt(baseTex.unknownFlag);

            buf.writeVarInt(baseTex.subTextures.size());
            for (RawYsmModel.RawTexture.SubTexture subTex : baseTex.subTextures) {
                buf.writeVarInt(subTex.specularType);
                byte[] subData = subTex.data;
                int subFormat = subTex.imageFormat;
                if (subFormat == -1) {
                    subData = convertRgbaToPng(subData, subTex.width, subTex.height);
                    subFormat = 2;
                }
                writeSpecialImage(buf, subTex.hash, subData);
                buf.writeVarInt(subTex.width);
                buf.writeVarInt(subTex.height);
                buf.writeVarInt(subFormat);
                buf.writeVarInt(subTex.unknownFlag);
            }

            buf.writeString(sub.model != null && sub.model.sha256 != null ? sub.model.sha256 : "");
            writeGeometry(buf, sub.model);

            if (format > 26) {
                if (sub.matchIds != null && sub.matchIds.length > 0) {
                    buf.writeVarInt(sub.matchIds.length);
                    for (String matchId : sub.matchIds) {
                        buf.writeString(matchId != null ? matchId : "");
                    }
                } else {
                    buf.writeVarInt(0);
                }
            }
        }
    }

    private static void writeGeometry(CoreBuffer buf, RawYsmModel.RawGeometry geo) {
        buf.writeVarInt(geo.bones.size());
        for (RawYsmModel.RawBone bone : geo.bones) {
            buf.writeString(bone.parentName != null ? bone.parentName : "");
            buf.writeVarInt(bone.cubes.size());
            for (RawYsmModel.RawCube cube : bone.cubes) {
                buf.writeVarInt(cube.faces.size());
                for (RawYsmModel.RawFace face : cube.faces) {
                    writeVector3D(buf, face.normal);
                    for (int v = 0; v < 4; v++) {
                        writeVector3D(buf, face.positions[v]);
                        buf.writeFloat(face.u[v]);
                        buf.writeFloat(face.v[v]);
                    }
                }
                buf.writeVarInt(cube.unkInt1);
                buf.writeVarInt(cube.unkInt2);
                buf.writeVarInt(cube.unkInt3);
            }
            buf.writeString(bone.name != null ? bone.name : "");
            buf.writeVarInt(bone.unkPad1);
            buf.writeVarInt(bone.unkPad2);
            buf.writeVarInt(bone.unkPad3);
            buf.writeVarInt(bone.unkPad4);
            buf.writeVarInt(bone.unkPad5);
            writeVector3D(buf, bone.pivot);
            writeVector3D(buf, bone.rotation);
        }
        buf.writeString(geo.identifier != null ? geo.identifier : "");
        // 与读取端一致：先高后宽
        buf.writeFloat(geo.textureHeight);
        buf.writeFloat(geo.textureWidth);
        buf.writeFloat(geo.visibleBoundsHeight);
        buf.writeFloat(geo.visibleBoundsWidth);
        buf.writeVarInt(geo.visibleBoundsOffset != null ? geo.visibleBoundsOffset.length : 0);
        if (geo.visibleBoundsOffset != null) {
            for (float v : geo.visibleBoundsOffset) {
                buf.writeFloat(v);
            }
        }
        buf.writeFloat(geo.unkFloat1);
        buf.writeFloat(geo.unkFloat2);
        buf.writeVarInt(0); // hasInfoJsonFlag，序列化不再输出旧版 info
        buf.writeVarInt(geo.footerPad1);
        buf.writeVarInt(geo.footerPad2);
        buf.writeVarInt(geo.footerPad3);
    }

    private static void writeAnimationFileContent(CoreBuffer buf, RawYsmModel.RawAnimationFile animFile, int format) {
        buf.writeVarInt(animFile.animations.size());
        for (RawYsmModel.RawAnimation anim : animFile.animations.values()) {
            buf.writeString(anim.name);
            buf.writeFloat(anim.length * 20f); // 秒换算回 tick
            buf.writeVarInt(anim.loopMode);

            if (format > 9) {
                buf.writeVarInt(anim.unkInt1);
                buf.writeVarInt(anim.unkInt2);

                int hasBlend = anim.blendWeight != null ? 1 : 0;
                buf.writeVarInt(hasBlend);
                if (hasBlend > 0) {
                    writeMolangValue(buf, anim.blendWeight);
                }
                buf.writeVarInt(anim.unkInt4);
            }

            buf.writeVarInt(anim.boneAnimations.size());
            for (RawYsmModel.RawBoneAnimation ba : anim.boneAnimations) {
                buf.writeString(ba.boneName);
                writeChannel(buf, ba.rotation);
                writeChannel(buf, ba.position);
                writeChannel(buf, ba.scale);
            }

            buf.writeVarInt(anim.timelineEvents.size());
            for (RawYsmModel.RawTimelineEvent event : anim.timelineEvents) {
                buf.writeVarInt(event.events.size());
                for (String e : event.events) {
                    buf.writeString(e);
                }
                buf.writeFloat(event.timestamp * 20f);
            }

            if (format > 9) {
                buf.writeVarInt(anim.soundEffects.size());
                for (RawYsmModel.RawSoundEffect sfx : anim.soundEffects) {
                    buf.writeString(sfx.effectName);
                    buf.writeFloat(sfx.timestamp * 20f);
                }
            }
        }
    }

    private static void writeChannel(CoreBuffer buf, List<RawYsmModel.RawKeyframe> keyframes) {
        buf.writeVarInt(keyframes.size());
        for (RawYsmModel.RawKeyframe kf : keyframes) {
            buf.writeFloat(kf.timestamp * 20f);
            buf.writeVarInt(kf.interpolationMode);

            if (kf.hasPreData) {
                // 与读取端对应：第一组是 preData，标志位 1 之后是 postData
                for (int i = 0; i < 3; i++) {
                    writeMolangValue(buf, kf.preData[i]);
                }
                buf.writeVarInt(1);
                for (int i = 0; i < 3; i++) {
                    writeMolangValue(buf, kf.postData[i]);
                }
            } else {
                for (int i = 0; i < 3; i++) {
                    writeMolangValue(buf, kf.postData[i]);
                }
                buf.writeVarInt(0);
            }
        }
    }

    private static void writeMolangValue(CoreBuffer buf, Object val) {
        if (val instanceof Float) {
            buf.writeByte((byte) (0x01));
            buf.writeFloat((Float) val);
        } else if (val instanceof String) {
            buf.writeByte((byte) (0x02));
            buf.writeString((String) val);
        } else {
            throw new IllegalArgumentException("Unknown molang value type: " + val.getClass());
        }
    }

    private static void writeAnimationControllers(CoreBuffer buf, List<RawYsmModel.RawAnimationControllerFile> files, int format, boolean writeName) {
        buf.writeVarInt(files.size());
        for (RawYsmModel.RawAnimationControllerFile file : files) {
            if (writeName) {
                buf.writeString(file.name != null ? file.name : "");
            }
            buf.writeString(file.hash != null ? file.hash : "");
            writeAnimationControllerBody(buf, file.controllers, format);
        }
    }

    private static void writeAnimationControllerBody(CoreBuffer buf, Map<String, RawYsmModel.RawAnimationController> controllers, int format) {
        buf.writeVarInt(controllers.size());
        for (RawYsmModel.RawAnimationController ac : controllers.values()) {
            buf.writeString(ac.animationName);
            buf.writeString(ac.initialState != null ? ac.initialState : "");

            buf.writeVarInt(ac.states.size());
            for (RawYsmModel.RawControllerState state : ac.states) {
                buf.writeString(state.name);

                buf.writeVarInt(state.animations.size());
                for (Map.Entry<String, String> e : state.animations) {
                    buf.writeString(e.getKey());
                    buf.writeString(e.getValue());
                }

                buf.writeVarInt(state.transitions.size());
                for (Map.Entry<String, String> e : state.transitions) {
                    buf.writeString(e.getKey());
                    buf.writeString(e.getValue());
                }

                buf.writeVarInt(state.onEntry.size());
                for (String s : state.onEntry) {
                    buf.writeString(s);
                }

                buf.writeVarInt(state.onExit.size());
                for (String s : state.onExit) {
                    buf.writeString(s);
                }

                // blend_transition：有映射表写 0+表，否则写 1+单值，与读取端对应
                if (!state.blendTransitions.isEmpty()) {
                    buf.writeVarInt(0);
                    buf.writeVarInt(state.blendTransitions.size());
                    for (Map.Entry<Float, Float> e : state.blendTransitions.entrySet()) {
                        buf.writeFloat(e.getKey());
                        buf.writeFloat(e.getValue());
                    }
                } else {
                    buf.writeVarInt(1);
                    buf.writeFloat(state.blendTransitionValue);
                }

                buf.writeVarInt(state.blendViaShortestPath ? 1 : 0);

                if (format > 26) {
                    buf.writeVarInt(state.soundEffects.size());
                    for (String eff : state.soundEffects) {
                        buf.writeString(eff);
                    }
                }
            }
        }
    }

    private static void writeTextureFiles(CoreBuffer buf, Map<String, RawYsmModel.RawTexture> textures) {
        buf.writeVarInt(textures.size());
        for (RawYsmModel.RawTexture tex : textures.values()) {
            buf.writeString(tex.name);
            buf.writeString(tex.hash != null ? tex.hash : "");
            byte[] texData = tex.data;
            int texFormat = tex.imageFormat;
            if (texFormat == -1) {
                texData = convertRgbaToPng(texData, tex.width, tex.height);
                texFormat = 2;
            }
            buf.writeByteArray(texData);
            buf.writeVarInt(tex.width);
            buf.writeVarInt(tex.height);
            buf.writeVarInt(texFormat);
            buf.writeVarInt(tex.unknownFlag);

            buf.writeVarInt(tex.subTextures.size());
            for (RawYsmModel.RawTexture.SubTexture sub : tex.subTextures) {
                buf.writeVarInt(sub.specularType);
                byte[] subData = sub.data;
                int subFormat = sub.imageFormat;
                if (subFormat == -1) {
                    subData = convertRgbaToPng(subData, sub.width, sub.height);
                    subFormat = 2;
                }
                writeSpecialImage(buf, sub.hash, subData);
                buf.writeVarInt(sub.width);
                buf.writeVarInt(sub.height);
                buf.writeVarInt(subFormat);
                buf.writeVarInt(sub.unknownFlag);
            }
        }
    }

    private static void writeSoundFiles(CoreBuffer buf, Map<String, RawYsmModel.RawDataFile> sounds, int format) {
        buf.writeVarInt(sounds.size());
        for (Map.Entry<String, RawYsmModel.RawDataFile> entry : sounds.entrySet()) {
            buf.writeString(entry.getKey());
            if (format > 15) {
                buf.writeString(entry.getValue().hash != null ? entry.getValue().hash : "");
            }
            buf.writeByteArray(entry.getValue().data);
        }
    }

    private static void writeFunctionFiles(CoreBuffer buf, Map<String, RawYsmModel.RawDataFile> functions) {
        buf.writeVarInt(functions.size());
        for (Map.Entry<String, RawYsmModel.RawDataFile> entry : functions.entrySet()) {
            buf.writeString(entry.getKey());
            buf.writeString(entry.getValue().hash != null ? entry.getValue().hash : "");
            buf.writeByteArray(entry.getValue().data);
        }
    }

    private static void writeLanguageFiles(CoreBuffer buf, Map<String, RawYsmModel.RawLanguageFile> languages) {
        buf.writeVarInt(languages.size());
        for (Map.Entry<String, RawYsmModel.RawLanguageFile> entry : languages.entrySet()) {
            buf.writeString(entry.getKey());
            buf.writeString(entry.getValue().hash != null ? entry.getValue().hash : "");
            Map<String, String> nodes = entry.getValue().data;
            buf.writeVarInt(nodes.size());
            for (Map.Entry<String, String> kv : nodes.entrySet()) {
                buf.writeString(kv.getKey());
                buf.writeString(kv.getValue());
            }
        }
    }

    private static void writeSpecialImage(CoreBuffer buf, String hash, byte[] data) {
        buf.writeString(hash != null ? hash : "");
        buf.writeByteArray(data);
    }

    private static void writeVector3D(CoreBuffer buf, float[] vec) {
        buf.writeFloat(vec[0]);
        buf.writeFloat(vec[1]);
        buf.writeFloat(vec[2]);
    }

    private static void writeYsmJson(CoreBuffer buf, RawYsmModel model, int format) {
        RawYsmModel.RawProperties props = model.properties;
        RawYsmModel.RawMetadata meta = model.metadata;

        buf.writeString(props.sha256 != null ? props.sha256 : "");
        buf.writeVarInt(1); // isNewVersionYsm

        buf.writeString(meta.name != null ? meta.name : "");
        buf.writeString(meta.tips != null ? meta.tips : "");
        buf.writeString(meta.licenseType != null ? meta.licenseType : "");
        buf.writeString(meta.licenseDescription != null ? meta.licenseDescription : "");

        buf.writeVarInt(meta.authors.size());
        for (RawYsmModel.RawMetadata.Author author : meta.authors) {
            buf.writeString(author.name != null ? author.name : "");
            buf.writeString(author.role != null ? author.role : "");
            buf.writeVarInt(author.contacts.size());
            for (Map.Entry<String, String> c : author.contacts.entrySet()) {
                buf.writeString(c.getKey());
                buf.writeString(c.getValue());
            }
            buf.writeString(author.comment != null ? author.comment : "");
        }

        buf.writeVarInt(meta.links.size());
        for (Map.Entry<String, String> l : meta.links.entrySet()) {
            buf.writeString(l.getKey());
            buf.writeString(l.getValue());
        }

        buf.writeFloat(props.widthScale);
        buf.writeFloat(props.heightScale);

        buf.writeVarInt(props.extraAnimations.size());
        for (Map.Entry<String, String> e : props.extraAnimations.entrySet()) {
            buf.writeString(e.getKey());
            buf.writeString(e.getValue());
        }

        if (format > 9) {
            buf.writeVarInt(props.extraAnimationButtons.size());
            for (RawYsmModel.ExtraAnimationButton btn : props.extraAnimationButtons) {
                buf.writeString(btn.id != null ? btn.id : "");
                buf.writeString(btn.name != null ? btn.name : "");
                buf.writeVarInt(0); // 按钮填充位

                buf.writeVarInt(btn.forms.size());
                for (RawYsmModel.ConfigForm form : btn.forms) {
                    buf.writeString(form.type != null ? form.type : "");
                    buf.writeString(form.title != null ? form.title : "");
                    buf.writeString(form.description != null ? form.description : "");
                    buf.writeString(form.defaultValue != null ? form.defaultValue : "");
                    buf.writeFloat(form.step);
                    buf.writeFloat(form.min);
                    buf.writeFloat(form.max);
                    buf.writeVarInt(form.labels.size());
                    for (Map.Entry<String, String> lb : form.labels.entrySet()) {
                        buf.writeString(lb.getKey());
                        buf.writeString(lb.getValue());
                    }
                }
            }

            buf.writeVarInt(props.extraAnimationClassifies.size());
            for (RawYsmModel.ExtraAnimationClassify cls : props.extraAnimationClassifies) {
                buf.writeString(cls.id != null ? cls.id : "");
                buf.writeVarInt(cls.extras.size());
                for (Map.Entry<String, String> e : cls.extras.entrySet()) {
                    buf.writeString(e.getKey());
                    buf.writeString(e.getValue());
                }
            }
        }

        buf.writeString(props.defaultTexture != null ? props.defaultTexture : "");
        buf.writeString(props.previewAnimation != null ? props.previewAnimation : "");
        buf.writeVarInt(props.isFree ? 1 : 0);

        if (format > 4) {
            buf.writeVarInt(props.renderLayersFirst ? 1 : 0);
        }
        if (format >= 15) {
            buf.writeVarInt(props.allCutout ? 1 : 0);
            buf.writeVarInt(props.disablePreviewRotation ? 1 : 0);
        }

        if (format > 15) {
            buf.writeVarInt(props.guiNoLighting ? 1 : 0);
            if (format >= 32) {
                buf.writeVarInt(props.mergeMultilineExpr ? 1 : 0);
            }
            buf.writeString(props.guiForeground != null ? props.guiForeground : "");
            buf.writeString(props.guiBackground != null ? props.guiBackground : "");

            // 头像：作者头像在前，额外头像在后
            List<RawYsmModel.RawImage> avatars = new ArrayList<>();
            for (RawYsmModel.RawMetadata.Author author : meta.authors) {
                if (author.avatarImage != null) {
                    avatars.add(author.avatarImage);
                }
            }
            avatars.addAll(meta.extraAvatars);
            buf.writeVarInt(avatars.size());
            for (RawYsmModel.RawImage img : avatars) {
                buf.writeString(img.name != null ? img.name : "");
                byte[] imgData = img.data;
                int imgFormat = img.format;
                if (imgFormat == -1) {
                    imgData = convertRgbaToPng(imgData, img.width, img.height);
                    imgFormat = 2;
                }
                buf.writeByteArray(imgData);
                buf.writeVarInt(img.width);
                buf.writeVarInt(img.height);
                buf.writeVarInt(imgFormat);
                buf.writeVarInt(img.unknownFlag);
            }

            // 背景图
            buf.writeVarInt(props.backgroundImages.size());
            for (RawYsmModel.RawImage bg : props.backgroundImages) {
                buf.writeString(bg.name != null ? bg.name : "");
                byte[] bgData = bg.data;
                int bgFormat = bg.format;
                if (bgFormat == -1) {
                    bgData = convertRgbaToPng(bgData, bg.width, bg.height);
                    bgFormat = 2;
                }
                buf.writeByteArray(bgData);
                buf.writeVarInt(bg.width);
                buf.writeVarInt(bg.height);
                buf.writeVarInt(bgFormat);
                buf.writeVarInt(bg.unknownFlag);
            }
        }
    }

    /**
     * 原始 RGBA 像素流重编码为 PNG；数据不合法时原样返回
     */
    private static byte[] convertRgbaToPng(byte[] rgbaData, int width, int height) {
        if (rgbaData == null || width <= 0 || height <= 0 || rgbaData.length < width * height * 4) {
            return rgbaData;
        }

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = new int[width * height];
        for (int i = 0; i < pixels.length; i++) {
            int r = rgbaData[i * 4] & 0xFF;
            int g = rgbaData[i * 4 + 1] & 0xFF;
            int b = rgbaData[i * 4 + 2] & 0xFF;
            int a = rgbaData[i * 4 + 3] & 0xFF;
            pixels[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        img.setRGB(0, 0, width, height, pixels, 0, width);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, "PNG", baos);
            return baos.toByteArray();
        } catch (IOException e) {
            LOGGER.warn("Failed to convert RGBA to PNG", e);
            return rgbaData;
        }
    }

    // CoreBuffer 暂无 writeByte/writeFloat，经 raw() 的小端视图写入
}
