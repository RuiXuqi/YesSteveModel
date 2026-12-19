package com.elfmcys.yesstevemodel.client.model;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.animation.molang.CustomMolangParser;
import com.elfmcys.yesstevemodel.client.sound.data.SoundData;
import com.elfmcys.yesstevemodel.client.texture.NativeTexture;
import com.elfmcys.yesstevemodel.core.format.ModelInfoFactory;
import com.elfmcys.yesstevemodel.core.format.RawYsmModel;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.Animation;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.LoopType;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.controller.AnimationControllerData;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.controller.AnimationControllerState;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.transition.IBlendTransition;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.transition.LinearBlendTransition;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.transition.SegmentedBlendTransition;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.BoneAnimation;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone.BoneKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone.BoneKeyFrameProcessor;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone.EasingType;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone.RawBoneKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.event.EventKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.event.ParticleEventKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.MolangParser;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.FloatValue;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.geckolib3.file.AnimationControllerFile;
import com.elfmcys.yesstevemodel.geckolib3.file.AnimationFile;
import com.elfmcys.yesstevemodel.geckolib3.geo.raw.pojo.GeoModelProperties;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedCube;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedQuad;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.client.model.data.ClientModelData;
import com.elfmcys.yesstevemodel.client.model.data.CommonAssetData;
import com.elfmcys.yesstevemodel.client.model.data.PlayerModelData;
import com.elfmcys.yesstevemodel.client.model.data.ProjectileModelData;
import com.elfmcys.yesstevemodel.client.model.data.VehicleModelData;
import com.elfmcys.yesstevemodel.geckolib3.geo.NativeRenderer;
import com.elfmcys.yesstevemodel.info.ModelInfo;
import com.elfmcys.yesstevemodel.info.type.PBRTextureType;
import com.elfmcys.yesstevemodel.util.FifoHashMap;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggFile;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggPacket;
import com.elfmcys.yesstevemodel.lib.gagravarr.ogg.OggPacketReader;
import com.elfmcys.yesstevemodel.lib.gagravarr.opus.OpusFile;
import com.elfmcys.yesstevemodel.lib.gagravarr.vorbis.VorbisFile;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将解析后的原始模型数据组装为客户端模型数据
 */
public final class ClientModelAssembler {
    private static final String[] TARGET_LOCATORS = {
            "LeftHandLocator",
            "RightHandLocator",
            "ElytraLocator",
            "PistolLocator",
            "RifleLocator",
            "LeftWaistLocator",
            "RightWaistLocator",
            "LeftShoulderLocator",
            "RightShoulderLocator",
            "BladeLocator",
            "SheathLocator",
            "Head",
            "BackpackLocator",
            "LeftHandLocator2", "LeftHandLocator3", "LeftHandLocator4", "LeftHandLocator5",
            "LeftHandLocator6", "LeftHandLocator7", "LeftHandLocator8",
            "RightHandLocator2", "RightHandLocator3", "RightHandLocator4", "RightHandLocator5",
            "RightHandLocator6", "RightHandLocator7", "RightHandLocator8",
            "PassengerLocator", "PassengerLocator2", "PassengerLocator3", "PassengerLocator4",
            "PassengerLocator5", "PassengerLocator6", "PassengerLocator7", "PassengerLocator8"
    };

    public static ClientModelData build(RawYsmModel raw) {
        MolangParser parser = CustomMolangParser.rentInstance();
        try {
            PlayerModelData playerModel = buildPlayerModelData(raw, parser);
            ProjectileModelData[] projectileModels = buildSubEntities(raw.projectiles, parser, true, raw.properties.mergeMultilineExpr);
            VehicleModelData[] vehicleModels = buildSubEntities(raw.vehicles, parser, false, raw.properties.mergeMultilineExpr);
            CommonAssetData assets = buildCommonAssetData(raw, parser);
            Map<String, NativeTexture> authorAvatars = buildAuthorAvatars(raw);
            Map<String, NativeTexture> guiImages = buildGuiImages(raw);
            return new ClientModelData(playerModel, projectileModels, vehicleModels, assets,
                    ModelInfoFactory.buildModelInfo(raw), authorAvatars, guiImages);
        } finally {
            CustomMolangParser.returnInstance(parser);
        }
    }

    private static PlayerModelData buildPlayerModelData(RawYsmModel raw, MolangParser parser) {
        List<BufferedImage> images = new ArrayList<>();
        for (RawYsmModel.RawTexture texture : raw.mainEntity.textures.values()) {
            images.add(decodeToImage(texture.data, texture.imageFormat, texture.width, texture.height));
        }
        BufferedImage[] imagesArray = images.toArray(new BufferedImage[0]);
        int textureCount = Math.max(1, raw.mainEntity.textures.size());

        TranslucencyScanner mainScanner = raw.mainEntity.mainModel != null ? new TranslucencyScanner(imagesArray, textureCount) : null;
        TranslucencyScanner armScanner = null;
        if (raw.mainEntity.armModel != null) {
            armScanner = mainScanner != null ? mainScanner.fork(textureCount) : new TranslucencyScanner(imagesArray, textureCount);
        }

        GeoModel mainModel = buildGeoModel(raw.mainEntity.mainModel, textureCount, mainScanner, raw.properties.allCutout);
        GeoModel armModel = raw.mainEntity.armModel != null
                ? buildGeoModel(raw.mainEntity.armModel, textureCount, armScanner, raw.properties.allCutout)
                : mainModel;

        Map<String, AnimationFile> animationFiles = new LinkedHashMap<>();
        for (Map.Entry<String, RawYsmModel.RawAnimationFile> entry : raw.mainEntity.animationFiles.entrySet()) {
            animationFiles.put(entry.getKey(), new AnimationFile(buildAnimations(entry.getValue(), raw.properties.mergeMultilineExpr, parser)));
        }

        List<AnimationControllerFile> controllerFiles = new ArrayList<>();
        for (RawYsmModel.RawAnimationControllerFile file : raw.mainEntity.animationControllerFiles) {
            Map<String, AnimationControllerData> controllerMap = buildControllers(file.controllers, raw.properties.mergeMultilineExpr, parser);
            if (!controllerMap.isEmpty()) {
                controllerFiles.add(new AnimationControllerFile(controllerMap));
            }
        }

        FifoHashMap<String, NativeTexture> textures = buildTextures(raw.mainEntity.textures);
        return new PlayerModelData(new GeoModel[]{mainModel, armModel}, animationFiles,
                controllerFiles.toArray(new AnimationControllerFile[0]), textures);
    }

    private static GeoModel buildGeoModel(@Nullable RawYsmModel.RawGeometry rawGeo, int textureCount, @Nullable TranslucencyScanner scanner, boolean allCutout) {
        if (rawGeo == null || rawGeo.bones.isEmpty()) {
            boolean[] fallbackTranslucent = scanner != null ? scanner.getResults() : new boolean[Math.max(1, textureCount)];
            String[][] emptyHierarchy = new String[35][];
            Arrays.setAll(emptyHierarchy, i -> new String[0]);
            return new GeoModel(new GeoBone[0], emptyHierarchy, new boolean[3], buildProperties(rawGeo), fallbackTranslucent, new BakedBone[0]);
        }

        List<GeoBone> geoBones = new ArrayList<>();
        List<BakedBone> bakedBones = new ArrayList<>();
        Map<String, String> parentMap = new LinkedHashMap<>();

        for (RawYsmModel.RawBone rawBone : rawGeo.bones) {
            parentMap.put(rawBone.name, rawBone.parentName);
            geoBones.add(new GeoBone(rawBone.name, false, false, false,
                    rawBone.pivot[0], rawBone.pivot[1], rawBone.pivot[2],
                    rawBone.rotation[0], rawBone.rotation[1], rawBone.rotation[2]));

            BakedBone bakedBone = new BakedBone();
            if (rawBone.name.startsWith("ysmGlow")) {
                bakedBone.glow = true;
            }
            bakedBone.pivotX = rawBone.pivot[0];
            bakedBone.pivotY = rawBone.pivot[1];
            bakedBone.pivotZ = rawBone.pivot[2];

            boolean forceCull = allCutout;
            for (RawYsmModel.RawCube rawCube : rawBone.cubes) {
                BakedCube bakedCube = new BakedCube();
                int validFaceCount = 0;
                boolean cubeHasHole = false;

                for (RawYsmModel.RawFace rawFace : rawCube.faces) {
                    int faceState = scanner != null ? scanner.scan(rawFace) : TranslucencyScanner.FLAG_VISIBLE;
                    if ((faceState & TranslucencyScanner.FLAG_VISIBLE) == 0) {
                        continue;
                    }
                    if ((faceState & TranslucencyScanner.FLAG_HAS_HOLE) != 0) {
                        cubeHasHole = true;
                    }
                    if (!forceCull && isNegativeSizedFace(rawFace)) {
                        forceCull = true;
                    }

                    BakedQuad quad = new BakedQuad();
                    quad.translucent = (faceState & TranslucencyScanner.FLAG_TRANSLUCENT) != 0;
                    System.arraycopy(rawFace.normal, 0, quad.normal, 0, 3);
                    for (int i = 0; i < 4; i++) {
                        int positionOffset = i * 3;
                        int uvOffset = i * 2;
                        System.arraycopy(rawFace.positions[i], 0, quad.positions, positionOffset, 3);
                        quad.uvs[uvOffset] = rawFace.u[i];
                        quad.uvs[uvOffset + 1] = rawFace.v[i];
                    }
                    bakedCube.quads.add(quad);
                    validFaceCount++;
                }

                // 零厚度立方体：所有顶点都落在同一个平面上
                boolean zeroThickness = true;
                if (!bakedCube.quads.isEmpty()) {
                    float[] baseNormal = bakedCube.quads.get(0).normal;
                    float[] basePositions = bakedCube.quads.get(0).positions;
                    for (BakedQuad quad : bakedCube.quads) {
                        for (int i = 0; i < 4; i++) {
                            int offset = i * 3;
                            float dx = quad.positions[offset] - basePositions[0];
                            float dy = quad.positions[offset + 1] - basePositions[1];
                            float dz = quad.positions[offset + 2] - basePositions[2];
                            if (Math.abs(dx * baseNormal[0] + dy * baseNormal[1] + dz * baseNormal[2]) > 1e-3f) {
                                zeroThickness = false;
                                break;
                            }
                        }
                        if (!zeroThickness) {
                            break;
                        }
                    }
                } else {
                    zeroThickness = false;
                }

                if (forceCull) {
                    bakedCube.cullable = true;
                } else if (cubeHasHole) {
                    bakedCube.cullable = false;
                } else if (zeroThickness && validFaceCount > 1) {
                    bakedCube.cullable = true;
                } else {
                    bakedCube.cullable = validFaceCount >= 5;
                }

                if (!bakedCube.quads.isEmpty()) {
                    bakedBone.cubes.add(bakedCube);
                }
            }
            bakedBones.add(bakedBone);
        }

        // bakedBones 与 rawGeo.bones 顺序一致
        for (int i = 0; i < bakedBones.size(); i++) {
            BakedBone bone = bakedBones.get(i);
            String parentName = parentMap.get(rawGeo.bones.get(i).name);
            if (parentName != null && !parentName.isEmpty()) {
                for (int j = 0; j < bakedBones.size(); j++) {
                    if (rawGeo.bones.get(j).name.equals(parentName)) {
                        bone.parent = j;
                        break;
                    }
                }
            }
        }
        for (int i = 0; i < bakedBones.size(); i++) {
            BakedBone bone = bakedBones.get(i);
            String name = rawGeo.bones.get(i).name;
            if (name.equals("LeftArm")) {
                bone.part = NativeRenderer.RENDER_MODE_LEFT_ARM;
            } else if (name.equals("RightArm")) {
                bone.part = NativeRenderer.RENDER_MODE_RIGHT_ARM;
            } else if (name.equals("Background")) {
                bone.part = NativeRenderer.RENDER_MODE_BACKGROUND;
            } else if (bone.parent != -1) {
                bone.part = bakedBones.get(bone.parent).part;
            }
        }

        String[][] locatorHierarchy = buildLocatorHierarchy(parentMap);
        boolean[] hasRendererFeature = new boolean[]{parentMap.containsKey("LeftArm"), parentMap.containsKey("RightArm"), parentMap.containsKey("Background")};
        boolean[] translucent = scanner != null ? scanner.getResults() : new boolean[Math.max(1, textureCount)];

        return new GeoModel(geoBones.toArray(new GeoBone[0]), locatorHierarchy, hasRendererFeature,
                buildProperties(rawGeo), translucent, bakedBones.toArray(new BakedBone[0]));
    }

    private static GeoModelProperties buildProperties(@Nullable RawYsmModel.RawGeometry rawGeo) {
        if (rawGeo == null) {
            return new GeoModelProperties("", 64, 64, 0, 0, new double[0]);
        }
        double[] visibleBoundsOffset = new double[rawGeo.visibleBoundsOffset.length];
        for (int i = 0; i < visibleBoundsOffset.length; i++) {
            visibleBoundsOffset[i] = rawGeo.visibleBoundsOffset[i];
        }
        return new GeoModelProperties(rawGeo.identifier, rawGeo.textureHeight, rawGeo.textureWidth,
                rawGeo.visibleBoundsHeight, rawGeo.visibleBoundsWidth, visibleBoundsOffset);
    }

    private static String[] buildPath(String targetBone, Map<String, String> parentMap) {
        if (!parentMap.containsKey(targetBone)) {
            return new String[0];
        }
        List<String> path = new ArrayList<>();
        String current = targetBone;
        while (current != null && !current.isEmpty()) {
            path.add(current);
            current = parentMap.get(current);
        }
        java.util.Collections.reverse(path);
        return path.toArray(new String[0]);
    }

    private static String[][] buildLocatorHierarchy(Map<String, String> parentMap) {
        String[][] arrays = new String[35][];
        for (int i = 0; i < arrays.length; i++) {
            arrays[i] = buildPath(TARGET_LOCATORS[i], parentMap);
        }
        return arrays;
    }

    private static Map<String, Animation> buildAnimations(RawYsmModel.RawAnimationFile animFile, boolean mergeMultilineExpr, MolangParser parser) {
        Map<String, Animation> result = new LinkedHashMap<>();
        for (RawYsmModel.RawAnimation rawAnim : animFile.animations.values()) {
            LoopType loop = switch (rawAnim.loopMode) {
                case 1 -> LoopType.LOOP;
                case 3 -> LoopType.HOLD_ON_LAST_FRAME;
                default -> LoopType.PLAY_ONCE;
            };

            List<BoneAnimation> boneAnimations = new ArrayList<>();
            for (RawYsmModel.RawBoneAnimation rawBoneAnim : rawAnim.boneAnimations) {
                List<BoneKeyFrame> rotation = buildKeyFrames(rawBoneAnim.rotation, true, parser);
                List<BoneKeyFrame> position = buildKeyFrames(rawBoneAnim.position, false, parser);
                List<BoneKeyFrame> scale = buildKeyFrames(rawBoneAnim.scale, false, parser);
                boneAnimations.add(new BoneAnimation(rawBoneAnim.boneName, rotation, position, scale));
            }

            List<EventKeyFrame<String>> soundKeyFrames = new ArrayList<>();
            for (RawYsmModel.RawSoundEffect soundEffect : rawAnim.soundEffects) {
                soundKeyFrames.add(new EventKeyFrame<>(soundEffect.timestamp * 20.0f, soundEffect.effectName));
            }

            List<EventKeyFrame<IValue[]>> customInstructionKeyframes = new ArrayList<>();
            for (RawYsmModel.RawTimelineEvent timelineEvent : rawAnim.timelineEvents) {
                List<IValue> values = parseMolang(timelineEvent.events, mergeMultilineExpr, parser);
                customInstructionKeyframes.add(new EventKeyFrame<>(timelineEvent.timestamp * 20.0f, values.toArray(new IValue[0])));
            }

            IValue blendWeight = null;
            if (rawAnim.blendWeight instanceof Float floatValue) {
                blendWeight = new FloatValue(floatValue);
            } else if (rawAnim.blendWeight instanceof String strValue) {
                blendWeight = parser.parseExpression(strValue, false);
            }

            result.put(rawAnim.name, new Animation(rawAnim.name, rawAnim.length * 20.0f, loop, null, null, blendWeight, null,
                    boneAnimations.toArray(new BoneAnimation[0]), soundKeyFrames.toArray(new EventKeyFrame[0]),
                    new ParticleEventKeyFrame[0], customInstructionKeyframes.toArray(new EventKeyFrame[0])));
        }
        return result;
    }

    private static List<BoneKeyFrame> buildKeyFrames(List<RawYsmModel.RawKeyframe> frames, boolean isRotation, MolangParser parser) {
        List<RawBoneKeyFrame> builders = new ArrayList<>();
        for (RawYsmModel.RawKeyframe rawFrame : frames) {
            RawBoneKeyFrame builder = new RawBoneKeyFrame();
            builder.startTick = rawFrame.timestamp * 20.0f;
            builder.easingType = rawFrame.interpolationMode == 2 ? EasingType.CATMULLROM : EasingType.LINEAR;
            builder.contiguous = !rawFrame.hasPreData;

            if (rawFrame.hasPreData) {
                assignKeyFrameData(builder, rawFrame.preData, true, parser);
                assignKeyFrameData(builder, rawFrame.postData, false, parser);
            } else {
                assignKeyFrameData(builder, rawFrame.postData, true, parser);
            }
            builders.add(builder);
        }
        return BoneKeyFrameProcessor.process(builders, isRotation);
    }

    private static void assignKeyFrameData(RawBoneKeyFrame builder, Object[] data, boolean isPre, MolangParser parser) {
        for (int axis = 0; axis < 3; axis++) {
            double dVal = 0.0;
            IValue iVal = null;
            Object val = data[axis];
            if (val instanceof Float floatVal) {
                dVal = floatVal;
            } else if (val instanceof String strVal) {
                iVal = parser.parseExpression(strVal, false);
            }
            if (isPre) {
                if (axis == 0) {
                    builder.preX = dVal;
                    builder.preXValue = iVal;
                } else if (axis == 1) {
                    builder.preY = dVal;
                    builder.preYValue = iVal;
                } else if (axis == 2) {
                    builder.preZ = dVal;
                    builder.preZValue = iVal;
                }
            } else {
                if (axis == 0) {
                    builder.postX = dVal;
                    builder.postXValue = iVal;
                } else if (axis == 1) {
                    builder.postY = dVal;
                    builder.postYValue = iVal;
                } else if (axis == 2) {
                    builder.postZ = dVal;
                    builder.postZValue = iVal;
                }
            }
        }
    }

    private static Map<String, AnimationControllerData> buildControllers(Map<String, RawYsmModel.RawAnimationController> rawControllers, boolean mergeMultilineExpr, MolangParser parser) {
        Map<String, AnimationControllerData> result = new LinkedHashMap<>();
        for (RawYsmModel.RawAnimationController rawController : rawControllers.values()) {
            List<AnimationControllerState> states = new ArrayList<>();
            for (RawYsmModel.RawControllerState rawState : rawController.states) {
                List<Pair<String, IValue>> animations = new ArrayList<>();
                for (Map.Entry<String, String> entry : rawState.animations) {
                    IValue blend = null;
                    if (!entry.getValue().isEmpty()) {
                        blend = parser.parseExpression(entry.getValue(), false);
                    }
                    animations.add(Pair.of(entry.getKey(), blend));
                }

                List<Pair<String, IValue>> transitions = new ArrayList<>();
                for (Map.Entry<String, String> entry : rawState.transitions) {
                    transitions.add(Pair.of(entry.getKey(), parser.parseExpression(entry.getValue(), false)));
                }

                List<IValue> onEntry = parseMolang(rawState.onEntry, mergeMultilineExpr, parser);
                List<IValue> onExit = parseMolang(rawState.onExit, mergeMultilineExpr, parser);

                IBlendTransition blendTransition;
                if (!rawState.blendTransitions.isEmpty()) {
                    float[] time = new float[rawState.blendTransitions.size()];
                    float[] position = new float[rawState.blendTransitions.size()];
                    int i = 0;
                    for (Map.Entry<Float, Float> entry : rawState.blendTransitions.entrySet()) {
                        time[i] = entry.getKey();
                        position[i] = entry.getValue();
                        i++;
                    }
                    blendTransition = new SegmentedBlendTransition(time, position);
                } else {
                    blendTransition = new LinearBlendTransition(rawState.blendTransitionValue);
                }

                states.add(new AnimationControllerState(rawState.name, animations.toArray(new Pair[0]), transitions.toArray(new Pair[0]),
                        rawState.soundEffects.toArray(new String[0]), onEntry.toArray(new IValue[0]), onExit.toArray(new IValue[0]),
                        blendTransition, rawState.blendViaShortestPath));
            }
            result.put(rawController.animationName, new AnimationControllerData(
                    rawController.initialState.isEmpty() ? "default" : rawController.initialState,
                    states.toArray(new AnimationControllerState[0])));
        }
        return result;
    }

    private static List<IValue> parseMolang(List<String> array, boolean mergeMultilineExpr, MolangParser parser) {
        List<IValue> values = new ArrayList<>();
        if (!mergeMultilineExpr) {
            for (String expr : array) {
                values.add(parser.parseExpression(expr, false));
            }
            return values;
        }

        try {
            StringBuilder parserText = new StringBuilder();
            for (int i = 0; i < array.size(); i++) {
                parserText.append(array.get(i));
                if (i < array.size() - 1) {
                    parserText.append("\n");
                }
            }
            values.add(parser.parseExpression(parserText.toString(), false));
        } catch (Throwable t) {
            values.add(FloatValue.ZERO);
        }
        return values;
    }

    private static CommonAssetData buildCommonAssetData(RawYsmModel raw, MolangParser parser) {
        Map<String, SoundData> sounds = new LinkedHashMap<>();
        for (Map.Entry<String, RawYsmModel.RawDataFile> entry : raw.soundFiles.entrySet()) {
            SoundData soundData = buildSoundData(entry.getValue().data);
            if (soundData != null) {
                sounds.put(entry.getKey(), soundData);
            }
        }

        Map<String, IValue> userFunctions = new LinkedHashMap<>();
        for (Map.Entry<String, RawYsmModel.RawDataFile> entry : raw.functionFiles.entrySet()) {
            String molangScript = new String(entry.getValue().data, StandardCharsets.UTF_8);
            userFunctions.put(entry.getKey(), parser.parseExpression(molangScript, true));
        }

        Map<String, Map<String, String>> languageFiles = new LinkedHashMap<>();
        for (Map.Entry<String, RawYsmModel.RawLanguageFile> entry : raw.languageFiles.entrySet()) {
            languageFiles.put(entry.getKey(), entry.getValue().data);
        }

        return new CommonAssetData(sounds, userFunctions, languageFiles);
    }

    @Nullable
    private static SoundData buildSoundData(byte[] oggData) {
        if (oggData == null || oggData.length < 8) {
            return null;
        }
        try {
            OggFile oggFile = new OggFile(new ByteArrayInputStream(oggData));
            String header = new String(oggData, 0, Math.min(oggData.length, 100), StandardCharsets.US_ASCII);
            boolean isOpus = header.contains("OpusHead");

            // Opus 的解码输出固定为 48kHz，与文件头里的输入采样率无关
            int sampleRate;
            if (isOpus) {
                sampleRate = 48000;
                new OpusFile(oggFile);
            } else {
                VorbisFile vorbisFile = new VorbisFile(oggFile);
                sampleRate = (int) vorbisFile.getInfo().getRate();
            }

            OggPacketReader reader = oggFile.getPacketReader();
            long durationSamples = 0;
            OggPacket packet = reader.getNextPacket();
            while (packet != null) {
                long granule = packet.getGranulePosition();
                if (granule > 0) {
                    durationSamples = granule;
                }
                packet = reader.getNextPacket();
            }

            return new SoundData(ByteBuffer.wrap(oggData), isOpus ? 2 : 1, sampleRate, durationSamples);
        } catch (Exception e) {
            YesSteveModel.LOGGER.warn("Failed to parse sound data", e);
            return null;
        }
    }

    private static FifoHashMap<String, NativeTexture> buildTextures(Map<String, RawYsmModel.RawTexture> rawTextures) {
        Map<String, NativeTexture> map = new LinkedHashMap<>();
        for (RawYsmModel.RawTexture rawTexture : rawTextures.values()) {
            NativeTexture texture = toTexture(rawTexture.data, rawTexture.imageFormat, rawTexture.width, rawTexture.height);
            Map<PBRTextureType, NativeTexture> pbrTextures = new LinkedHashMap<>();
            for (RawYsmModel.RawTexture.SubTexture subTexture : rawTexture.subTextures) {
                if (subTexture.data == null) {
                    continue;
                }
                NativeTexture sub = toTexture(subTexture.data, subTexture.imageFormat, subTexture.width, subTexture.height);
                if (subTexture.specularType == 1) {
                    pbrTextures.put(PBRTextureType.NORMAL, sub);
                } else if (subTexture.specularType == 2) {
                    pbrTextures.put(PBRTextureType.SPECULAR, sub);
                }
            }
            texture.setPBRTextures(pbrTextures);
            map.put(rawTexture.name, texture);
        }
        return new FifoHashMap<>(map.keySet().toArray(new String[0]), map.values().toArray(new NativeTexture[0]));
    }

    private static Map<String, NativeTexture> buildAuthorAvatars(RawYsmModel raw) {
        Map<String, NativeTexture> map = new LinkedHashMap<>();
        for (RawYsmModel.RawMetadata.Author author : raw.metadata.authors) {
            if (author.avatarImage == null) {
                continue;
            }
            RawYsmModel.RawImage avatar = author.avatarImage;
            map.put(avatar.name, toTexture(avatar.data, avatar.format, avatar.width, avatar.height));
        }
        return map;
    }

    private static Map<String, NativeTexture> buildGuiImages(RawYsmModel raw) {
        Map<String, NativeTexture> map = new LinkedHashMap<>();
        for (RawYsmModel.RawImage image : raw.properties.backgroundImages) {
            if (image.name != null && !image.name.isEmpty()) {
                map.put(image.name, toTexture(image.data, image.format, image.width, image.height));
            }
        }
        return map;
    }

    private static NativeTexture toTexture(byte[] data, int imageFormat, int width, int height) {
        // 原始 RGBA 像素流重新编码为 PNG 存储
        if (imageFormat == -1) {
            BufferedImage image = decodeToImage(data, imageFormat, width, height);
            byte[] pngData = encodeToPng(image);
            if (pngData != null) {
                return new NativeTexture(pngData, width, height);
            }
        }
        return new NativeTexture(data, width, height);
    }

    @Nullable
    private static BufferedImage decodeToImage(byte[] data, int imageFormat, int width, int height) {
        if (data == null || data.length == 0) {
            return null;
        }
        try {
            if (imageFormat == -1) {
                if (width > 0 && height > 0 && data.length >= width * height * 4) {
                    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                    int[] pixels = new int[width * height];
                    for (int i = 0; i < pixels.length; i++) {
                        int r = data[i * 4] & 0xFF;
                        int g = data[i * 4 + 1] & 0xFF;
                        int b = data[i * 4 + 2] & 0xFF;
                        int a = data[i * 4 + 3] & 0xFF;
                        pixels[i] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                    image.setRGB(0, 0, width, height, pixels, 0, width);
                    return image;
                }
                throw new RuntimeException("Invalid RGBA texture");
            }
            return ImageIO.read(new ByteArrayInputStream(data));
        } catch (Exception e) {
            YesSteveModel.LOGGER.warn("Failed to decode image", e);
            return null;
        }
    }

    @Nullable
    private static byte[] encodeToPng(@Nullable BufferedImage image) {
        if (image == null) {
            return null;
        }
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        } catch (Exception e) {
            YesSteveModel.LOGGER.warn("Failed to encode image", e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T[] buildSubEntities(List<RawYsmModel.RawSubEntity> subEntities, MolangParser parser, boolean projectile, boolean mergeMultilineExpr) {
        List<Object> list = new ArrayList<>();
        for (RawYsmModel.RawSubEntity sub : subEntities) {
            if (sub.model == null || sub.textures.isEmpty()) {
                continue;
            }

            List<BufferedImage> images = new ArrayList<>();
            RawYsmModel.RawTexture baseTexture = null;
            for (RawYsmModel.RawTexture texture : sub.textures.values()) {
                images.add(decodeToImage(texture.data, texture.imageFormat, texture.width, texture.height));
                if (baseTexture == null) {
                    baseTexture = texture;
                }
            }
            TranslucencyScanner scanner = new TranslucencyScanner(images.toArray(new BufferedImage[0]), 1);
            GeoModel geoModel = buildGeoModel(sub.model, 1, scanner, false);
            NativeTexture texture = toTexture(baseTexture.data, baseTexture.imageFormat, baseTexture.width, baseTexture.height);

            Map<String, Animation> allAnimations = new LinkedHashMap<>();
            for (RawYsmModel.RawAnimationFile file : sub.animationFiles.values()) {
                allAnimations.putAll(buildAnimations(file, mergeMultilineExpr, parser));
            }
            Map<String, AnimationControllerData> allControllers = new LinkedHashMap<>();
            for (RawYsmModel.RawAnimationControllerFile file : sub.animationControllerFiles) {
                allControllers.putAll(buildControllers(file.controllers, mergeMultilineExpr, parser));
            }
            AnimationFile animationFile = allAnimations.isEmpty() ? null : new AnimationFile(allAnimations);
            AnimationControllerFile controllerFile = allControllers.isEmpty() ? null : new AnimationControllerFile(allControllers);

            String[] match = sub.matchIds != null && sub.matchIds.length > 0 ? sub.matchIds : new String[]{"unknown"};
            if (projectile) {
                list.add(new ProjectileModelData(match, geoModel, animationFile, controllerFile, texture));
            } else {
                list.add(new VehicleModelData(match, geoModel, animationFile, controllerFile, texture));
            }
        }
        if (projectile) {
            return (T[]) list.toArray(new ProjectileModelData[0]);
        }
        return (T[]) list.toArray(new VehicleModelData[0]);
    }

    private static boolean isNegativeSizedFace(RawYsmModel.RawFace face) {
        float[] p0 = face.positions[0];
        float[] p1 = face.positions[1];
        float[] p2 = face.positions[2];

        float ax = p1[0] - p0[0];
        float ay = p1[1] - p0[1];
        float az = p1[2] - p0[2];

        float bx = p2[0] - p0[0];
        float by = p2[1] - p0[1];
        float bz = p2[2] - p0[2];

        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;

        float len2 = nx * nx + ny * ny + nz * nz;
        if (len2 <= 1e-10f) {
            float[] p3 = face.positions[3];
            bx = p3[0] - p0[0];
            by = p3[1] - p0[1];
            bz = p3[2] - p0[2];
            nx = ay * bz - az * by;
            ny = az * bx - ax * bz;
            nz = ax * by - ay * bx;
            len2 = nx * nx + ny * ny + nz * nz;
            if (len2 <= 1e-10f) {
                return false;
            }
        }

        float dot = nx * face.normal[0] + ny * face.normal[1] + nz * face.normal[2];
        return dot < -1e-5f;
    }
}
