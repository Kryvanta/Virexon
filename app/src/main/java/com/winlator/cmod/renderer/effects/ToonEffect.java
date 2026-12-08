package com.winlator.cmod.renderer.effects;

import com.winlator.cmod.renderer.material.ScreenMaterial;
import com.winlator.cmod.renderer.material.ShaderMaterial;

public class ToonEffect extends Effect {
    public ToonEffect() {
        super(); // Calls the constructor of the superclass Effect
    }

    @Override
    protected ShaderMaterial createMaterial() {
        return new ToonMaterial();
    }

    private class ToonMaterial extends ScreenMaterial {
        public ToonMaterial() {
            super();
            setUniformNames("screenTexture", "resolution"); // Include required uniforms
        }

        @Override
        protected String getFragmentShader() {
            // Using gl_FragCoord to get correct screen space coordinates for the entire viewport.
            return String.join("\n", new CharSequence[]{
                    "precision highp float;",
                    "uniform sampler2D screenTexture;",  // The screen texture
                    "uniform vec2 resolution;",          // Screen resolution uniform

                    "void main() {",
                    "    vec2 uv = gl_FragCoord.xy / resolution;",

                    "    float edgeThreshold = 0.2;", // Threshold to detect edges
                    "    vec2 offset = vec2(1.0) / resolution;", // Offset for neighboring pixels

                    "    vec3 colorCenter = texture2D(screenTexture, uv).rgb;",
                    "    vec3 colorLeft = texture2D(screenTexture, uv - vec2(offset.x, 0.0)).rgb;",
                    "    vec3 colorRight = texture2D(screenTexture, uv + vec2(offset.x, 0.0)).rgb;",
                    "    vec3 colorUp = texture2D(screenTexture, uv - vec2(0.0, offset.y)).rgb;",
                    "    vec3 colorDown = texture2D(screenTexture, uv + vec2(0.0, offset.y)).rgb;",

                    "    float diffHorizontal = length(colorRight - colorLeft);",
                    "    float diffVertical = length(colorUp - colorDown);",

                    "    float edgeFactor = step(edgeThreshold, diffHorizontal + diffVertical);",

                    "    vec3 outlineColor = mix(colorCenter, vec3(0.0), edgeFactor);",

                    "    gl_FragColor = vec4(outlineColor, 1.0);",
                    "}"
            });
        }
    }
}
