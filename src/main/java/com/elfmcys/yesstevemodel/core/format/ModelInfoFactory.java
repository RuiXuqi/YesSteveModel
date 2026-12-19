package com.elfmcys.yesstevemodel.core.format;

import com.elfmcys.yesstevemodel.info.ModelAuthor;
import com.elfmcys.yesstevemodel.info.ModelInfo;
import com.elfmcys.yesstevemodel.info.ModelLicense;
import com.elfmcys.yesstevemodel.info.ModelMetadata;
import com.elfmcys.yesstevemodel.info.ModelProperties;
import com.elfmcys.yesstevemodel.info.roulette.ExtraAnimationButton;
import com.elfmcys.yesstevemodel.info.roulette.ExtraAnimationClassify;
import com.elfmcys.yesstevemodel.info.roulette.forms.CheckboxForms;
import com.elfmcys.yesstevemodel.info.roulette.forms.ConfigForms;
import com.elfmcys.yesstevemodel.info.roulette.forms.RadioForms;
import com.elfmcys.yesstevemodel.info.roulette.forms.RangeForms;
import com.elfmcys.yesstevemodel.info.stats.PlayerMainModelStats;
import com.elfmcys.yesstevemodel.util.FifoHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 由原始模型数据构建模型信息
 */
public final class ModelInfoFactory {
    private static final FifoHashMap<String, String> DEFAULT_EXTRA_ANIMATION;

    static {
        Object2ObjectArrayMap<String, String> map = new Object2ObjectArrayMap<>();
        for (int i = 0; i < 10; i++) {
            map.put("extra" + i, String.valueOf(i));
        }
        DEFAULT_EXTRA_ANIMATION = new FifoHashMap<>(map);
    }

    public static ModelInfo buildModelInfo(RawYsmModel raw) {
        return new ModelInfo(buildMetadata(raw), buildProperties(raw), buildStats(raw),
                raw.footer.version, raw.properties.sha256, raw.footer.extra, raw.footer.time, raw.footer.rand);
    }

    private static ModelMetadata buildMetadata(RawYsmModel raw) {
        RawYsmModel.RawMetadata rawMetadata = raw.metadata;
        List<ModelAuthor> authors = new ArrayList<>();
        for (RawYsmModel.RawMetadata.Author author : rawMetadata.authors) {
            authors.add(new ModelAuthor(author.name, author.role, new FifoHashMap<>(new Object2ObjectArrayMap<>(author.contacts)), author.comment));
        }
        return new ModelMetadata(rawMetadata.name, rawMetadata.tips,
                new ModelLicense(rawMetadata.licenseType, rawMetadata.licenseDescription),
                authors.toArray(new ModelAuthor[0]),
                new FifoHashMap<>(new Object2ObjectArrayMap<>(rawMetadata.links)));
    }

    private static ModelProperties buildProperties(RawYsmModel raw) {
        RawYsmModel.RawProperties rawProperties = raw.properties;

        List<ExtraAnimationButton> buttons = new ArrayList<>();
        for (RawYsmModel.ExtraAnimationButton rawButton : rawProperties.extraAnimationButtons) {
            List<ConfigForms> forms = new ArrayList<>();
            for (RawYsmModel.ConfigForm form : rawButton.forms) {
                if (CheckboxForms.TYPE.equals(form.type)) {
                    forms.add(new CheckboxForms(form.title, form.description, form.defaultValue));
                } else if (RadioForms.TYPE.equals(form.type)) {
                    forms.add(new RadioForms(form.title, form.description, form.defaultValue, new FifoHashMap<>(new Object2ObjectArrayMap<>(form.labels))));
                } else if (RangeForms.TYPE.equals(form.type)) {
                    forms.add(new RangeForms(form.title, form.description, form.defaultValue, form.step, form.min, form.max));
                }
            }
            buttons.add(new ExtraAnimationButton(rawButton.id, rawButton.name, rawButton.sound, forms.toArray(new ConfigForms[0])));
        }

        List<ExtraAnimationClassify> classifies = new ArrayList<>();
        for (RawYsmModel.ExtraAnimationClassify rawClassify : rawProperties.extraAnimationClassifies) {
            classifies.add(new ExtraAnimationClassify(rawClassify.id, new FifoHashMap<>(new Object2ObjectArrayMap<>(rawClassify.extras))));
        }

        return new ModelProperties(rawProperties.widthScale, rawProperties.heightScale,
                rawProperties.defaultTexture, rawProperties.previewAnimation,
                rawProperties.extraAnimations.isEmpty() ? DEFAULT_EXTRA_ANIMATION : new FifoHashMap<>(new Object2ObjectArrayMap<>(rawProperties.extraAnimations)),
                buttons.toArray(new ExtraAnimationButton[0]), classifies.toArray(new ExtraAnimationClassify[0]),
                rawProperties.isFree, rawProperties.renderLayersFirst, rawProperties.disablePreviewRotation);
    }

    private static PlayerMainModelStats buildStats(RawYsmModel raw) {
        int bones = 0;
        int cubes = 0;
        int faces = 0;
        if (raw.mainEntity.mainModel != null) {
            bones = raw.mainEntity.mainModel.bones.size();
            for (RawYsmModel.RawBone bone : raw.mainEntity.mainModel.bones) {
                cubes += bone.cubes.size();
                for (RawYsmModel.RawCube cube : bone.cubes) {
                    faces += cube.faces.size();
                }
            }
        }
        return new PlayerMainModelStats(bones, cubes, faces);
    }
}
