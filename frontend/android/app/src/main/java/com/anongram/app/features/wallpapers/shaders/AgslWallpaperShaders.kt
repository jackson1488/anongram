package com.anongram.app.features.wallpapers.shaders

/**
 * Единый аппаратный AGSL-шейдер (Android 13+, API 33 `RuntimeShader`) для всех 7 GPU-стилей:
 * - mode 0: Kinetic Silk 3D (AMOLED-шёлк + хроматическая волна от поля ввода)
 * - mode 1: Plasma Eclipse (3D гармоническая корона затмения)
 * - mode 2: Crypto Topography (светящиеся 3D-изолинии рельефа ключей)
 * - mode 3: Ferrofluid Silk (ферромагнитная жидкость + Френель + спекуляр)
 * - mode 4: Spatial Glass (стеклянные преломляющие ленты с RGB-дисперсией)
 * - mode 5: Liquid Caustics (световые каустики в тёмном жидком стекле)
 * - mode 6: Aurora Silk (плавные переливы северного сияния / туманности)
 *
 * Чистые обои без текстовых меток и отпечатков, с мягкой адаптацией под светлые и тёмные темы.
 */
internal object AgslWallpaperShaders {

    fun modeIndexFor(style: ShaderWallpaperStyle): Float = when (style) {
        ShaderWallpaperStyle.ECO_KINETIC_SILK -> 0f
        ShaderWallpaperStyle.ECO_PLASMA_ECLIPSE -> 1f
        ShaderWallpaperStyle.CRYPTO_TOPOGRAPHY -> 2f
        ShaderWallpaperStyle.FERROFLUID_SILK -> 3f
        ShaderWallpaperStyle.SPATIAL_GLASS -> 4f
        ShaderWallpaperStyle.LIQUID_CAUSTICS -> 5f
        ShaderWallpaperStyle.AURORA_SILK -> 6f
        else -> 0f
    }

    const val UNIFIED_AGSL_SOURCE: String = """
        uniform float2 u_res;
        uniform float u_time;
        uniform float u_mode;
        uniform float u_energy;
        uniform float u_waveAge;
        uniform float u_intensity;
        uniform float u_isDark;
        uniform float3 u_c1;
        uniform float3 u_c2;
        uniform float3 u_c3;
        uniform float4 u_params; // angle, scale, phase, harm

        float2x2 rot2(float a) {
            float s = sin(a);
            float c = cos(a);
            return float2x2(c, -s, s, c);
        }

        float hash21(float2 p) {
            p = fract(p * float2(127.1, 311.7));
            p += dot(p, p + 41.23);
            return fract(p.x * p.y);
        }

        float vnoise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            float2 u = f * f * (3.0 - 2.0 * f);
            return mix(
                mix(hash21(i), hash21(i + float2(1.0, 0.0)), u.x),
                mix(hash21(i + float2(0.0, 1.0)), hash21(i + float2(1.0, 1.0)), u.x),
                u.y
            );
        }

        float fbm4(float2 p) {
            float v = 0.0;
            float a = 0.52;
            for (int i = 0; i < 4; i++) {
                v += a * vnoise(p);
                p = rot2(0.75) * p * 2.02 + float2(5.71, 3.19);
                a *= 0.5;
            }
            return v;
        }

        float field(float2 p, float t, float rip) {
            float2 q = rot2(u_params.x) * p * u_params.y;
            float2 w = float2(
                fbm4(q * 0.85 + float2(t * 0.20, u_params.z)),
                fbm4(q * 0.85 + float2(u_params.z, -t * 0.16))
            );
            return fbm4(q * 1.05 + (w - 0.5) * 1.35 + float2(t * 0.10, -t * 0.08)) + rip * 0.28;
        }

        float3 irid(float x) {
            float3 a = mix(u_c1, u_c2, 0.5 + 0.5 * sin(x * 3.14159));
            return mix(a, u_c3, 0.5 + 0.5 * cos(x * 2.1 + 1.2));
        }

        half4 main(float2 fragCoord) {
            float2 res = max(u_res, float2(1.0, 1.0));
            float2 uv = fragCoord / res;
            // Переворачиваем Y, чтобы нижняя часть экрана соответствовала y = -1 (как в WebGL)
            float2 p = float2(uv.x * 2.0 - 1.0, (1.0 - uv.y) * 2.0 - 1.0);
            p.x *= res.x / res.y;

            float distFromInput = length(p - float2(0.0, -0.82));
            float ringRadius = u_waveAge * 2.15;
            float dRing = distFromInput - ringRadius;
            float ripple = exp(-14.0 * dRing * dRing) * exp(-u_waveAge * 1.4) * u_energy;
            float t = u_time;

            float3 baseBg = (u_isDark > 0.5)
                ? float3(0.010, 0.013, 0.024)
                : float3(0.945, 0.955, 0.975);
            float3 glow = float3(0.0);

            if (u_mode < 0.5) {
                // 0: Kinetic Silk 3D
                float e = 0.014;
                float hC = field(p, t, ripple);
                float hX = field(p + float2(e, 0.0), t, ripple);
                float hY = field(p + float2(0.0, e), t, ripple);
                float3 n = normalize(float3((hC - hX) / e * 0.42, (hC - hY) / e * 0.42, 1.0));
                float3 vDir = normalize(float3(-p * 0.30, 1.0));
                float ndv = clamp(dot(n, vDir), 0.0, 1.0);
                float fresnel = pow(max(1.0 - ndv, 0.0001), 3.0);
                float ribbonMask = smoothstep(0.42, 0.78, hC);
                float arg = ndv * 2.0 + hC * 2.5 + t * 0.35;
                float3 ic = float3(irid(arg + 0.15).r, irid(arg).g, irid(arg - 0.15).b);
                glow += ic * ribbonMask * (0.20 + u_energy * 0.24);
                glow += ic * fresnel * (0.48 + u_energy * 0.62);
                glow += mix(u_c1, u_c3, 0.5) * ripple * 0.85;
            } else if (u_mode < 1.5) {
                // 1: Plasma Eclipse
                float r = length(p * float2(1.0, 0.92));
                float ang = atan(p.y, p.x);
                float keyMod = 0.06 * sin(ang * u_params.w + t * 1.4 + u_params.z)
                             + 0.04 * cos(ang * (u_params.w + 3.0) - t * 1.9);
                float n = fbm4(float2(cos(ang) * 2.2 + t * 0.24, sin(ang) * 2.2 - t * 0.20)) - 0.5;
                float ringDist = abs(r - (0.48 + keyMod + n * 0.14 + ripple * 0.09));
                float corona = exp(-ringDist * (13.0 - u_energy * 4.5));
                float coreDark = smoothstep(0.34, 0.50, r);
                float3 cRing = mix(u_c1, u_c3, 0.5 + 0.5 * sin(ang * 2.0 + t * 0.8));
                glow += cRing * corona * (0.58 + u_energy * 0.72) * coreDark;
                glow += u_c2 * exp(-r * 2.2) * (0.18 + u_energy * 0.20) * coreDark;
                glow += u_c3 * ripple * 0.65;
            } else if (u_mode < 2.5) {
                // 2: Crypto Topography
                float e = 0.005;
                float h = field(p, t * 0.55, ripple * 0.7);
                float hx = field(p + float2(e, 0.0), t * 0.55, ripple * 0.7);
                float hy = field(p + float2(0.0, e), t * 0.55, ripple * 0.7);
                float grad = length(float2(hx - h, hy - h)) / e;
                float lv = 13.0;
                float f = fract(h * lv);
                float line = 1.0 - smoothstep(0.002, 0.014, min(f, 1.0 - f) / max(grad * lv, 0.001));
                float fMaj = fract(h * 3.4);
                float maj = 1.0 - smoothstep(0.004, 0.024, min(fMaj, 1.0 - fMaj) / max(grad * 3.4, 0.001));
                float3 tc = mix(u_c2, u_c1, smoothstep(0.28, 0.78, h));
                glow += tc * h * 0.20;
                glow += tc * line * (0.42 + u_energy * 0.36);
                glow += mix(u_c3, float3(1.0), 0.30) * maj * (0.46 + ripple * 0.85);
            } else if (u_mode < 3.5) {
                // 3: Ferrofluid Silk 3D
                float e = 0.013;
                float hC = field(p, t * 0.85, ripple * 0.9);
                float hX = field(p + float2(e, 0.0), t * 0.85, ripple * 0.9);
                float hY = field(p + float2(0.0, e), t * 0.85, ripple * 0.9);
                float3 n = normalize(float3((hC - hX) / e * 0.40, (hC - hY) / e * 0.40, 1.0));
                float3 vDir = normalize(float3(-p * 0.35, 1.0));
                float3 lDir = normalize(float3(0.55 * sin(t * 0.28), 0.65, 0.85));
                float ndv = clamp(dot(n, vDir), 0.0, 1.0);
                float fresnel = pow(max(1.0 - ndv, 0.0001), 2.8);
                float3 hVec = normalize(lDir + vDir);
                float spec = pow(max(dot(n, hVec), 0.0001), 32.0);
                float filmArg = ndv * 2.4 + hC * 2.4 + t * 0.16;
                float3 ic = float3(irid(filmArg + 0.12).r, irid(filmArg).g, irid(filmArg - 0.12).b);
                glow += ic * smoothstep(0.32, 0.82, hC) * 0.38;
                glow += ic * fresnel * 0.85;
                glow += mix(float3(1.0), u_c3, 0.35) * spec * 0.52;
                glow += u_c1 * ripple * fresnel * 0.55;
            } else if (u_mode < 4.5) {
                // 4: Spatial Glass
                float h1 = field(p * 0.9, t * 0.75, ripple * 0.6);
                float h2 = field(rot2(1.05) * p * 1.12, -t * 0.65, 0.0);
                float glassMask = smoothstep(0.08, 0.0, abs(h1 - 0.52));
                float prismR = exp(-5.0 * abs(p.y + 0.35 * sin(p.x * 2.2 + t * 0.5 + u_params.z) + (h1 - 0.5) * 0.6));
                float prismG = exp(-5.0 * abs(p.y + 0.35 * sin(p.x * 2.2 + t * 0.5 + u_params.z + 0.07) + (h1 - 0.5) * 0.6));
                float prismB = exp(-5.0 * abs(p.y + 0.35 * sin(p.x * 2.2 + t * 0.5 + u_params.z + 0.14) + (h1 - 0.5) * 0.6));
                float3 prism = float3(prismR, prismG, prismB);
                glow += u_c2 * h2 * 0.28;
                glow += mix(u_c1, u_c3, h1) * prism * (0.72 + u_energy * 0.28);
                glow += float3(0.82, 0.92, 1.0) * glassMask * (0.30 + ripple * 0.45);
            } else if (u_mode < 5.5) {
                // 5: Liquid Caustics
                float2 q = rot2(u_params.x) * p * u_params.y;
                float ct = t * 0.55;
                for (int i = 0; i < 4; i++) {
                    float fi = float(i);
                    q += float2(sin(q.y * 1.7 + ct + fi), cos(q.x * 1.6 - ct * 0.9 + fi)) * 0.52;
                    q = rot2(0.45) * q;
                }
                float c1 = pow(max(1.0 - abs(sin(q.x + q.y)), 0.0001), 5.5);
                float c2 = pow(max(1.0 - abs(cos(q.x * 1.3 - q.y * 1.1)), 0.0001), 6.5);
                glow += u_c1 * c1 * (0.52 + u_energy * 0.25);
                glow += u_c2 * c2 * (0.48 + u_energy * 0.25);
                glow += mix(u_c1, u_c3, 0.5) * (c1 * c2) * 0.65;
                glow += u_c3 * ripple * 0.55;
            } else {
                // 6: Aurora Silk / Crypto Nebula
                float2 q = rot2(u_params.x * 0.5) * p;
                float w1 = sin(q.x * 2.1 + t * 0.45 + u_params.z) * 0.35 + (fbm4(q * 1.1 + float2(t * 0.14, 0.0)) - 0.5) * 0.85;
                float band1 = exp(-3.6 * abs(q.y - w1));
                float w2 = cos(q.x * 1.6 - t * 0.38 + u_params.z * 1.7) * 0.40 + (fbm4(q * 1.4 - float2(0.0, t * 0.12)) - 0.5) * 0.75;
                float band2 = exp(-4.2 * abs(q.y + 0.18 - w2));
                float neb = fbm4(q * u_params.y + float2(t * 0.08, -t * 0.06));
                glow += u_c1 * band1 * (0.58 + u_energy * 0.28);
                glow += u_c2 * band2 * (0.52 + u_energy * 0.24);
                glow += u_c3 * smoothstep(0.45, 0.88, neb) * 0.35;
                glow += mix(u_c1, u_c3, 0.5) * ripple * 0.55;
            }

            float vig = 0.76 + 0.28 * smoothstep(1.65, 0.25, length(p));
            float3 col;
            if (u_isDark > 0.5) {
                col = baseBg + glow * u_intensity * vig;
            } else {
                // В светлой теме мягко тонируем светлую поверхность, сохраняя высокую читаемость пузырей
                float lum = clamp(dot(glow, float3(0.3, 0.59, 0.11)), 0.0, 1.0);
                col = mix(baseBg, clamp(glow * 0.92 + float3(0.18), 0.0, 1.0), clamp(lum * 0.58 * u_intensity, 0.0, 0.62));
            }
            // Лёгкий дизеринг против полос на AMOLED
            col += (hash21(fragCoord + fract(t) * 60.0) - 0.5) * 0.012;
            return half4(half3(clamp(col, 0.0, 1.0)), half(1.0));
        }
    """
}
