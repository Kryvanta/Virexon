package com.winlator.cmod.renderer.effects;

import com.winlator.cmod.renderer.material.ScreenMaterial;
import com.winlator.cmod.renderer.material.ShaderMaterial;

public class NTSCCombinedEffect extends Effect {
    public NTSCCombinedEffect() {
        super(); // Calls the constructor of the superclass Effect
    }

    @Override
    protected ShaderMaterial createMaterial() {
        return new NTSCCombinedEffectMaterial();
    }

    private class NTSCCombinedEffectMaterial extends ScreenMaterial {
        public NTSCCombinedEffectMaterial() {
            super();
            setUniformNames("screenTexture", "FrameCount", "TextureSize", "resolution");
        }

        @Override
        protected String getFragmentShader() {

            return String.join("\n", new CharSequence[]{
                    "precision highp float;",
                    "#define PI 3.14159265",
                    "#define SCANLINE_INTENSITY 0.35", // Adjust scanline intensity for visibility
                    "#define CHROMA_OFFSET 0.005", // Adjust chromatic aberration offset
                    "#define BLUR_RADIUS 0.002", // Small blur radius for chromatic aberration effect
                    "#define WARP_AMOUNT 0.01", // Subtle warping amount
                    "#define SCANLINE_DARKEN 0.5", // Darken factor for more visible scanlines
                    "uniform sampler2D screenTexture;",
                    "uniform int FrameCount;",
                    "uniform vec2 TextureSize;",
                    "uniform vec2 resolution;", // Add resolution uniform
                    "varying vec2 vUV;",

                    // YIQ Conversion Matrices
                    "const mat3 yiq_mat = mat3(",
                    "   0.299, 0.587, 0.114,",
                    "   0.596, -0.275, -0.321,",
                    "   0.212, -0.523, 0.311",
                    ");",
                    "const mat3 yiq2rgb_mat = mat3(",
                    "   1.0, 0.956, 0.621,",
                    "   1.0, -0.272, -0.647,",
                    "   1.0, -1.106, 1.705",
                    ");",

                    "vec3 applyNTSC(vec2 uv) {",
                    "   vec3 col = texture2D(screenTexture, uv).rgb;",
                    "   vec3 yiq = col * yiq_mat;", // Convert to YIQ

                    // Chroma modulation for NTSC color artifacts
                    "   float chromaPhase = PI * (mod(uv.y * TextureSize.y, 2.0) + float(FrameCount));",
                    "   yiq.y *= cos(chromaPhase * 0.5);", // Modulate in phase
                    "   yiq.z *= sin(chromaPhase * 0.5);", // Modulate out of phase

                    "   vec3 rgb = yiq * yiq2rgb_mat;",

                    "   vec3 finalColor;",
                    "   finalColor.r = texture2D(screenTexture, uv + vec2(CHROMA_OFFSET, 0.0)).r;", // Red shift
                    "   finalColor.g = texture2D(screenTexture, uv + vec2(0.0, BLUR_RADIUS)).g;", // Slight green blur
                    "   finalColor.b = texture2D(screenTexture, uv - vec2(CHROMA_OFFSET, 0.0)).b;", // Blue shift

                    "   return finalColor;",
                    "}",

                    "vec3 applyScanlines(vec2 uv) {",
                    "   vec3 col = texture2D(screenTexture, uv).rgb;",
                    "   float scanline = abs(sin(uv.y * resolution.y * 2.0)) * SCANLINE_INTENSITY;", // Use resolution.y for scanline density
                    "   col *= 1.0 - (scanline * SCANLINE_DARKEN);", // Apply stronger scanline effect
                    "   return col;",
                    "}",

                    "vec2 applyWarp(vec2 uv) {",
                    "   uv = uv * 2.0 - 1.0;", // Transform UV to range [-1, 1]
                    "   float r = sqrt(uv.x * uv.x + uv.y * uv.y);", // Distance from center
                    "   uv += uv * (r * r) * WARP_AMOUNT;", // Apply subtle warping effect
                    "   return uv * 0.5 + 0.5;", // Transform UV back to range [0, 1]",
                    "}",

                    "void main() {",
                    "   vec2 warpedUV = applyWarp(vUV);",

                    "   vec3 ntscColor = applyNTSC(warpedUV);", // Apply NTSC effect
                    "   vec3 scanlineColor = applyScanlines(warpedUV);", // Apply scanline effect

                    "   vec3 finalColor = mix(ntscColor, scanlineColor, 0.7);", // Blend with emphasis on scanlines

                    "   gl_FragColor = vec4(finalColor, 1.0);", // Final output
                    "}"
            });
        }
    }
}
