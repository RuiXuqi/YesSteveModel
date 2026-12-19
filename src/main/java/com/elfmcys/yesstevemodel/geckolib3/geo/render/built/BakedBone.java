package com.elfmcys.yesstevemodel.geckolib3.geo.render.built;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.util.List;

public class BakedBone {
    public int parent = -1;
    public int part;
    public boolean glow;
    public float pivotX;
    public float pivotY;
    public float pivotZ;
    public final List<BakedCube> cubes = new ObjectArrayList<>();
}
