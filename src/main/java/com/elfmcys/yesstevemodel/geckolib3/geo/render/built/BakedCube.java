package com.elfmcys.yesstevemodel.geckolib3.geo.render.built;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.util.List;

public class BakedCube {
    public boolean cullable;
    public final List<BakedQuad> quads = new ObjectArrayList<>();
}
