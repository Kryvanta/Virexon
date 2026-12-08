package com.winlator.cmod.renderer.effects;

import com.winlator.cmod.renderer.material.ShaderMaterial;

public abstract class Effect {
    private ShaderMaterial material;

    public Effect() {
    }

    protected ShaderMaterial createMaterial() {
        return null;
    }

    public ShaderMaterial getMaterial() {
        if (material == null) {
            material = createMaterial();
        }
        return material;
    }
}
