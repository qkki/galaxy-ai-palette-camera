package com.example.camera

/** Compact high-speed OpenGL ES 2.0 shader supporting 6 presets + 2D color/tone + intensity. */
object ToneShader {

  const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec4 aTexCoord;
        uniform mat4 uTexMatrix;
        varying vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = (uTexMatrix * aTexCoord).xy;
        }
    """

  private const val GRADING_FN = """
        vec3 gradePixel(vec3 base, int preset, float cShift, float tShift, float intensity) {
            if (intensity <= 0.001) return base;
            vec3 rgb = base;

            // Preset base look (0=Natural, 1=FujiPortrait, 2=LeicaClassic, 3=WarmBright, 4=CoolCinema, 5=BW)
            if (preset == 1) {
                // Fuji Portrait: luminous skin warmth, soft cyan highlight tint, gentle contrast
                rgb = pow(max(rgb, vec3(0.0001)), vec3(0.94));
                rgb = vec3(rgb.r * 1.03 + 0.015, rgb.g * 1.01 + 0.01, rgb.b * 0.96 + 0.018);
                float l = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                rgb = mix(vec3(l), rgb, 1.08);
            } else if (preset == 2) {
                // Leica Classic: deep micro-contrast, rich reds/ambers, cool shadow anchor
                vec3 s = rgb * rgb * (3.0 - 2.0 * rgb);
                rgb = mix(rgb, s, 0.42);
                rgb = clamp((rgb - 0.025) / 0.975, 0.0, 1.0);
                rgb.r *= 1.04;
                rgb.b = rgb.b * 0.96 + 0.012 * (1.0 - rgb.r);
            } else if (preset == 3) {
                // Warm Luminous: airy lifted shadows + golden glow
                rgb = pow(max(rgb, vec3(0.0001)), vec3(0.88)) * 0.96 + vec3(0.02);
                rgb = vec3(rgb.r * 1.05, rgb.g * 1.02, rgb.b * 0.91);
            } else if (preset == 4) {
                // Cool Cinema: teal shadows, crisp cool highlights, filmic curve
                vec3 s = rgb * rgb * (3.0 - 2.0 * rgb);
                rgb = mix(rgb, s, 0.35);
                rgb = vec3(rgb.r * 0.92, rgb.g * 1.01 + 0.01 * (1.0 - rgb.r), rgb.b * 1.08 + 0.02 * (1.0 - rgb.b));
            } else if (preset == 5) {
                // Classic Monochrome: tri-X luminance with red-filter skin/sky separation
                float mono = dot(rgb, vec3(0.36, 0.54, 0.10));
                float sMono = mono * mono * (3.0 - 2.0 * mono);
                mono = mix(mono, sMono, 0.38);
                rgb = vec3(mono);
            }

            // 2D Tone axis (+bright lift / -rich contrast)
            if (tShift > 0.002) {
                rgb = pow(max(rgb, vec3(0.0001)), vec3(1.0 - 0.32 * tShift));
                rgb = mix(rgb, rgb * 0.95 + vec3(0.04), tShift * 0.45);
            } else if (tShift < -0.002) {
                float d = -tShift;
                vec3 sc = rgb * rgb * (3.0 - 2.0 * rgb);
                rgb = mix(clamp((rgb - 0.04 * d) / (1.0 - 0.04 * d), 0.0, 1.0), sc, d * 0.65);
            }

            // 2D Color axis (+warm / -cool, acts as selenium/warm split-tone in BW)
            if (abs(cShift) > 0.002) {
                float luma0 = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                if (cShift > 0.0) {
                    rgb = vec3(rgb.r * (1.0 + 0.14 * cShift), rgb.g * (1.0 + 0.03 * cShift), rgb.b * (1.0 - 0.16 * cShift));
                } else {
                    float c = -cShift;
                    rgb = vec3(rgb.r * (1.0 - 0.15 * c), rgb.g * (1.0 + 0.02 * c), rgb.b * (1.0 + 0.17 * c));
                }
                float luma1 = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                rgb *= (luma0 + 0.001) / (luma1 + 0.001);
            }

            return mix(base, clamp(rgb, 0.0, 1.0), clamp(intensity, 0.0, 1.0));
        }
    """

  const val PREVIEW_FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        uniform samplerExternalOES uTexture;
        uniform int uPreset;
        uniform float uColorShift;
        uniform float uToneShift;
        uniform float uIntensity;
        varying vec2 vTexCoord;
        $GRADING_FN
        void main() {
            vec4 tex = texture2D(uTexture, vTexCoord);
            gl_FragColor = vec4(gradePixel(tex.rgb, uPreset, uColorShift, uToneShift, uIntensity), tex.a);
        }
    """

  const val BITMAP_FRAGMENT_SHADER = """
        precision highp float;
        uniform sampler2D uTexture;
        uniform int uPreset;
        uniform float uColorShift;
        uniform float uToneShift;
        uniform float uIntensity;
        varying vec2 vTexCoord;
        $GRADING_FN
        void main() {
            vec4 tex = texture2D(uTexture, vTexCoord);
            gl_FragColor = vec4(gradePixel(tex.rgb, uPreset, uColorShift, uToneShift, uIntensity), tex.a);
        }
    """
}
