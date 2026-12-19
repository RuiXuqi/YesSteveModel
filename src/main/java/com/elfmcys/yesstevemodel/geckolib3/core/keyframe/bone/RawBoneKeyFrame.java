package com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone;

import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.FloatValue;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.RotationValue;

// Native Access：字段在模型装配时直接写入，不要尝试添加 final
@SuppressWarnings("FieldMayBeFinal,unused")
public class RawBoneKeyFrame {
    public double startTick;
    public EasingType easingType;

    public double preX;
    public IValue preXValue;
    public double preY;
    public IValue preYValue;
    public double preZ;
    public IValue preZValue;

    public double postX;
    public IValue postXValue;
    public double postY;
    public IValue postYValue;
    public double postZ;
    public IValue postZValue;

    public boolean contiguous;

    private Vector3v preValue;
    private Vector3v postValue;

    public RawBoneKeyFrame() {
    }

    private IValue getValue(IValue value, double primitive, boolean isRotation, boolean flip) {
        if (value == null) {
            if (isRotation) {
                return new FloatValue(RotationValue.processValue((float) primitive, flip));
            } else {
                return new FloatValue((float) primitive);
            }
        }
        if (isRotation) {
            return new RotationValue(value, flip);
        } else {
            return value;
        }
    }

    public void init(boolean isRotation) {
        if (preValue != null) {
            return;
        }

        preValue = new Vector3v(
                getValue(this.preXValue, this.preX, isRotation, true),
                getValue(this.preYValue, this.preY, isRotation, true),
                getValue(this.preZValue, this.preZ, isRotation, false));
        if (contiguous) {
            postValue = preValue;
        } else {
            postValue = new Vector3v(
                    getValue(this.postXValue, this.postX, isRotation, true),
                    getValue(this.postYValue, this.postY, isRotation, true),
                    getValue(this.postZValue, this.postZ, isRotation, false));
        }
    }

    public float startTick() {
        return (float) startTick;
    }

    public EasingType easingType() {
        return easingType;
    }

    public Vector3v preValue() {
        return preValue;
    }

    public Vector3v postValue() {
        return postValue;
    }
}
