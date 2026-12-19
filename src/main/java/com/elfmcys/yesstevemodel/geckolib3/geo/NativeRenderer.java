package com.elfmcys.yesstevemodel.geckolib3.geo;

import com.elfmcys.yesstevemodel.client.compat.IrisCompat;
import com.elfmcys.yesstevemodel.client.compat.OptifineCompat;
import com.elfmcys.yesstevemodel.config.ClientConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedCube;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.BakedQuad;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.util.RenderUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.List;

public class NativeRenderer {
    // 一定要传魔法值，不能直接传 BoneName
    public static final int RENDER_MODE_ALL = 0;
    public static final int RENDER_MODE_LEFT_ARM = 1;
    public static final int RENDER_MODE_RIGHT_ARM = 2;
    public static final int RENDER_MODE_BACKGROUND = 3;

    // 骨骼输入状态布局，索引定义见 GeoBoneState
    private static final int INPUT_STATE_STRIDE = 12;
    private static final int OUTPUT_STATE_STRIDE = 4;
    private static final int IN_IDX_HIDDEN = 9;
    private static final int IN_IDX_CHILDREN_HIDDEN = 10;
    private static final int IN_IDX_TRACKING = 11;

    private static final Matrix4f POST_MAT = new Matrix4f();

    public static void renderModel(VertexConsumer vertexConsumer, PoseStack.Pose poseState,
                                   GeoModel model, float[] inputState, float @Nullable [] outputState, int textureIndex, int renderMode,
                                   int packedLight, int packedOverlay, float red, float green, float blue, float alpha) {
        IrisCompat.setupState();

        var forceLegacyRenderer = OptifineCompat.isInstalled() || ClientConfig.USE_COMPATIBILITY_RENDERER.get();
        RenderSystem.getProjectionMatrix().mul(RenderSystem.getModelViewMatrix(), POST_MAT);

        var renderOnGui = RenderUtil.isRenderingInInventory() || RenderUtil.isRenderingInPaperDoll();

        nRenderModel(vertexConsumer, poseState, POST_MAT, forceLegacyRenderer,
                model, inputState, outputState, textureIndex, renderMode,
                packedLight, packedOverlay, red, green, blue, alpha, renderOnGui);
    }

    // useCompatibilityRenderer 原本用于切换 native 侧的两条渲染路径，纯 Java 实现只有一条路径，保留参数但不使用
    private static void nRenderModel(VertexConsumer vertexConsumer, PoseStack.Pose poseState, Matrix4f postMat, boolean useCompatibilityRenderer,
                                     GeoModel model, float[] inputState, float @Nullable [] outputState, int textureIndex, int renderMode,
                                     int packedLight, int packedOverlay, float red, float green, float blue, float alpha, boolean renderOnGui) {
        List<BakedBone> bones = model.bakedBones;
        int boneCount = bones.size();
        if (boneCount == 0) {
            return;
        }

        Matrix4f rootPoseMat = poseState.pose();
        Matrix3f rootNormalMat = poseState.normal();
        Matrix4f projMat = RenderSystem.getProjectionMatrix();

        // TODO: 每帧分配的临时对象较多，存在 GC 压力
        Matrix4f identityMat = new Matrix4f();
        Matrix4f globalBoneMat = new Matrix4f();
        Matrix4f projBoneMat = new Matrix4f();
        Matrix3f localNormalMat = new Matrix3f();
        Matrix3f globalNormalMat = new Matrix3f();

        Vector4f p1 = new Vector4f();
        Vector4f p2 = new Vector4f();
        Vector4f p3 = new Vector4f();
        Vector4f tempPos = new Vector4f();
        Vector3f tempNorm = new Vector3f();

        Matrix4f[] boneLocalTransforms = new Matrix4f[boneCount];
        boolean[] boneVisible = new boolean[boneCount];
        for (int i = 0; i < boneCount; i++) {
            calculateBoneMatrix(i, bones, inputState, outputState, boneLocalTransforms, boneVisible, identityMat);
        }

        for (int i = 0; i < boneCount; i++) {
            if (!boneVisible[i]) {
                continue;
            }
            // hidden 只跳过骨骼自身的立方体，不影响子骨骼
            if (inputState[i * INPUT_STATE_STRIDE + IN_IDX_HIDDEN] == 1.0f) {
                continue;
            }
            BakedBone bone = bones.get(i);
            if (renderMode != RENDER_MODE_ALL && bone.part != renderMode && bone.part != RENDER_MODE_BACKGROUND) {
                continue;
            }

            Matrix4f localBoneMat = boneLocalTransforms[i];
            globalBoneMat.set(rootPoseMat).mul(localBoneMat);
            projBoneMat.set(projMat).mul(globalBoneMat);

            // 法线用正归矩阵变换
            localBoneMat.normal(localNormalMat);
            globalNormalMat.set(rootNormalMat).mul(localNormalMat);

            int bonePackedLight = bone.glow ? LightTexture.pack(15, 15) : packedLight;

            for (BakedCube cube : bone.cubes) {
                for (BakedQuad quad : cube.quads) {
                    // GUI 内投影方式不同，跳过剔除测试，防止误剔除
                    if (cube.cullable && !renderOnGui) {
                        p1.set(quad.positions[0], quad.positions[1], quad.positions[2], 1.0f).mul(projBoneMat);
                        p2.set(quad.positions[3], quad.positions[4], quad.positions[5], 1.0f).mul(projBoneMat);
                        p3.set(quad.positions[6], quad.positions[7], quad.positions[8], 1.0f).mul(projBoneMat);
                        float det = p1.x() * (p2.y() * p3.w() - p3.y() * p2.w()) - p2.x() * (p1.y() * p3.w() - p3.y() * p1.w()) + p3.x() * (p1.y() * p2.w() - p2.y() * p1.w());
                        if (det <= 0.0f) {
                            continue;
                        }
                    }
                    tempNorm.set(quad.normal[0], quad.normal[1], quad.normal[2]).mul(globalNormalMat).normalize();
                    for (int v = 0; v < 4; v++) {
                        int positionOffset = v * 3;
                        int uvOffset = v * 2;
                        tempPos.set(quad.positions[positionOffset], quad.positions[positionOffset + 1], quad.positions[positionOffset + 2], 1.0f).mul(globalBoneMat);
                        vertexConsumer.vertex(tempPos.x(), tempPos.y(), tempPos.z(), red, green, blue, alpha, quad.uvs[uvOffset], quad.uvs[uvOffset + 1], packedOverlay, bonePackedLight, tempNorm.x(), tempNorm.y(), tempNorm.z());
                    }
                }
            }
        }
    }

    private static Matrix4f calculateBoneMatrix(int index, List<BakedBone> bones, float[] inputState, float @Nullable [] outputState,
                                                Matrix4f[] cache, boolean[] visibleCache, Matrix4f rootMat) {
        if (cache[index] != null) {
            return cache[index];
        }

        BakedBone bone = bones.get(index);
        Matrix4f parentMat = rootMat;
        boolean visible = true;

        if (bone.parent != -1) {
            parentMat = calculateBoneMatrix(bone.parent, bones, inputState, outputState, cache, visibleCache, rootMat);
            // 父骨骼不可见，或父骨骼要求隐藏子骨骼，则该骨骼不可见
            if (!visibleCache[bone.parent] || inputState[bone.parent * INPUT_STATE_STRIDE + IN_IDX_CHILDREN_HIDDEN] == 1.0f) {
                visible = false;
            }
        }

        Matrix4f localMat = new Matrix4f(parentMat);

        int stateOffset = index * INPUT_STATE_STRIDE;
        float animRx = inputState[stateOffset];
        float animRy = inputState[stateOffset + 1];
        float animRz = inputState[stateOffset + 2];
        float animTx = inputState[stateOffset + 3];
        float animTy = inputState[stateOffset + 4];
        float animTz = inputState[stateOffset + 5];
        float animSx = inputState[stateOffset + 6];
        float animSy = inputState[stateOffset + 7];
        float animSz = inputState[stateOffset + 8];
        float tracking = inputState[stateOffset + IN_IDX_TRACKING];

        // 任一轴缩放为 0，该骨骼及整个子树不渲染
        if (animSx == 0.0f || animSy == 0.0f || animSz == 0.0f) {
            visible = false;
        }

        localMat.translate((bone.pivotX - animTx) * 0.0625f, (bone.pivotY + animTy) * 0.0625f, (bone.pivotZ + animTz) * 0.0625f);
        localMat.rotateZ(animRz);
        localMat.rotateY(animRy);
        localMat.rotateX(animRx);
        if (animSx != 1.0f || animSy != 1.0f || animSz != 1.0f) {
            localMat.scale(animSx, animSy, animSz);
        }

        // 在 translate(-pivot / 16) 之前写出绝对 pivot
        if (tracking == 1.0f && visible && outputState != null) {
            int outOffset = index * OUTPUT_STATE_STRIDE;
            if (outOffset + 2 < outputState.length) {
                outputState[outOffset] = -localMat.m30() * 16;
                outputState[outOffset + 1] = localMat.m31() * 16;
                outputState[outOffset + 2] = localMat.m32() * 16;
            }
        }

        localMat.translate(-bone.pivotX / 16f, -bone.pivotY / 16f, -bone.pivotZ / 16f);

        cache[index] = localMat;
        visibleCache[index] = visible;
        return localMat;
    }
}
