package com.aewcys.sky.client.render;

import com.aewcys.sky.AewcysSkyMod;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.stream.IntStream;

/**
 * 按 Horizon Zero Dawn「Nubis」/ SebLague 工业标准生成的三套无缝周期纹理：
 * 1) Base Shape 3D (128×128×128 RGBA8)：R=Perlin-Worley 主形状, G/B/A=三频 Worley FBM
 * 2) Detail Erosion 3D (32×32×32 RGBA8)：R/G/B=高频 Worley 菜花边缘侵蚀
 * 3) Weather Map 2D (256×256 RGBA8)：R=区域云量分布(营造大晴空+成簇巨云), G=云型高度, B=湿度浓度
 *
 * 使用 Java 21 并行流多核生成，并完整清理 GL_PIXEL_UNPACK_* 残留状态防止 NVIDIA 驱动越界崩溃。
 */
public final class CloudNoiseGenerator {
    public static final int BASE_SIZE = 128;
    public static final int DETAIL_SIZE = 64;
    public static final int WEATHER_SIZE = 256;

    public record TextureSuite(int baseShape3D, int detailErosion3D, int weatherMap2D) {
    }

    private CloudNoiseGenerator() {
    }

    public static TextureSuite createSuite() {
        long t0 = System.nanoTime();
        byte[] baseBytes = generateBaseShapeData();
        byte[] detailBytes = generateDetailErosionData();
        byte[] weatherBytes = generateWeatherMapData();
        long cpuMs = (System.nanoTime() - t0) / 1_000_000L;

        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevUnpackBuf = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int prevTex3D = GL11.glGetInteger(GL12.GL_TEXTURE_BINDING_3D);
        int prevTex2D = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int prevRowLen = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int prevImgHeight = GL11.glGetInteger(GL12.GL_UNPACK_IMAGE_HEIGHT);
        int prevSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int prevSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int prevSkipImages = GL11.glGetInteger(GL12.GL_UNPACK_SKIP_IMAGES);
        int prevSwapBytes = GL11.glGetInteger(GL11.GL_UNPACK_SWAP_BYTES);
        int prevLsbFirst = GL11.glGetInteger(GL11.GL_UNPACK_LSB_FIRST);

        int baseTex = 0;
        int detailTex = 0;
        int weatherTex = 0;
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_LSB_FIRST, 0);

            baseTex = uploadTexture3D(baseBytes, BASE_SIZE, "base_shape_128");
            detailTex = uploadTexture3D(detailBytes, DETAIL_SIZE, "detail_erosion_32");
            weatherTex = uploadTexture2D(weatherBytes, WEATHER_SIZE, "weather_map_256");

            AewcysSkyMod.LOGGER.info(
                    "[天象云海] Nubis 三套云纹理已就绪 (128³主体 + 64³细节 + 256²天气图, CPU耗时 {} ms)", cpuMs);
            return new TextureSuite(baseTex, detailTex, weatherTex);
        } catch (Throwable ex) {
            if (baseTex != 0) GL11.glDeleteTextures(baseTex);
            if (detailTex != 0) GL11.glDeleteTextures(detailTex);
            if (weatherTex != 0) GL11.glDeleteTextures(weatherTex);
            throw ex;
        } finally {
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, prevTex3D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex2D);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevUnpackBuf);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlignment);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRowLen);
            GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, prevImgHeight);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, prevSkipImages);
            GL11.glPixelStorei(GL11.GL_UNPACK_SWAP_BYTES, prevSwapBytes);
            GL11.glPixelStorei(GL11.GL_UNPACK_LSB_FIRST, prevLsbFirst);
            GL13.glActiveTexture(prevActiveTex);
        }
    }

    private static int uploadTexture3D(byte[] data, int size, String label) {
        ByteBuffer buf = MemoryUtil.memAlloc(data.length);
        int tex = 0;
        try {
            buf.put(data).flip();
            tex = GL11.glGenTextures();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, tex);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL11.GL_REPEAT);
            GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_RGBA8, size, size, size, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                throw new IllegalStateException(label + " glTexImage3D 错误码: " + err);
            }
            return tex;
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static int uploadTexture2D(byte[] data, int size, String label) {
        ByteBuffer buf = MemoryUtil.memAlloc(data.length);
        int tex = 0;
        try {
            buf.put(data).flip();
            tex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA8, size, size, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                throw new IllegalStateException(label + " glTexImage2D 错误码: " + err);
            }
            return tex;
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static byte[] generateBaseShapeData() {
        final int n = BASE_SIZE;
        byte[] out = new byte[n * n * n * 4];
        IntStream.range(0, n).parallel().forEach(z -> {
            float fz = z / (float) n;
            int zOff = z * n * n * 4;
            for (int y = 0; y < n; y++) {
                float fy = y / (float) n;
                int rowOff = zOff + y * n * 4;
                for (int x = 0; x < n; x++) {
                    float fx = x / (float) n;

                    // Nubis 主 Perlin-Worley：大尺度连贯 Perlin 叠加三频反向 Worley 形成菜花蓬松主体
                    float perlin = perlinFbm3D(fx, fy, fz, 4, 4, 17);
                    float w1 = 1.0f - tileableWorley3D(fx, fy, fz, 4, 29);
                    float w2 = 1.0f - tileableWorley3D(fx, fy, fz, 8, 53);
                    float w3 = 1.0f - tileableWorley3D(fx, fy, fz, 16, 89);

                    float worleyFbm = w1 * 0.625f + w2 * 0.25f + w3 * 0.125f;
                    // remap(perlin, 0, 1, worleyFbm, 1) -> 再拉高立体反差
                    float perlinWorley = clamp01(remap(perlin, 0.0f, 1.0f, worleyFbm, 1.0f));
                    // 与 Nubis 文档一致：R 存 Perlin-Worley，G/B/A 存逐级递增的反向 Worley
                    int idx = rowOff + x * 4;
                    out[idx] = toByte(perlinWorley);
                    out[idx + 1] = toByte(w1);
                    out[idx + 2] = toByte(w2);
                    out[idx + 3] = toByte(w3);
                }
            }
        });
        return out;
    }

    private static byte[] generateDetailErosionData() {
        final int n = DETAIL_SIZE;
        byte[] out = new byte[n * n * n * 4];
        IntStream.range(0, n).parallel().forEach(z -> {
            float fz = z / (float) n;
            int zOff = z * n * n * 4;
            for (int y = 0; y < n; y++) {
                float fy = y / (float) n;
                int rowOff = zOff + y * n * 4;
                for (int x = 0; x < n; x++) {
                    float fx = x / (float) n;
                    float w1 = 1.0f - tileableWorley3D(fx, fy, fz, 4, 131);
                    float w2 = 1.0f - tileableWorley3D(fx, fy, fz, 8, 173);
                    float w3 = 1.0f - tileableWorley3D(fx, fy, fz, 16, 211);
                    int idx = rowOff + x * 4;
                    out[idx] = toByte(w1);
                    out[idx + 1] = toByte(w2);
                    out[idx + 2] = toByte(w3);
                    out[idx + 3] = (byte) 255;
                }
            }
        });
        return out;
    }

    private static byte[] generateWeatherMapData() {
        final int n = WEATHER_SIZE;
        byte[] out = new byte[n * n * 4];
        IntStream.range(0, n).parallel().forEach(y -> {
            float fy = y / (float) n;
            int rowOff = y * n * 4;
            for (int x = 0; x < n; x++) {
                float fx = x / (float) n;
                // R: 云量分布（有疏有密，留出大块蓝天衬托耸立巨云）
                float covMacro = perlinFbm2D(fx, fy, 4, 4, 307);
                float covPatch = 1.0f - tileableWorley2D(fx, fy, 5, 349);
                float coverage = clamp01(remap(covMacro * 0.65f + covPatch * 0.35f, 0.22f, 0.85f, 0.0f, 1.0f));

                // G: 云型（0=扁平层云, 0.5=积云, 1=高耸积雨云塔）
                float cloudType = clamp01(remap(perlinFbm2D(fx, fy, 3, 3, 401), 0.20f, 0.82f, 0.15f, 1.0f));

                // B: 局地厚度/降水密度
                float moisture = clamp01(perlinFbm2D(fx, fy, 5, 3, 463));

                int idx = rowOff + x * 4;
                out[idx] = toByte(coverage);
                out[idx + 1] = toByte(cloudType);
                out[idx + 2] = toByte(moisture);
                out[idx + 3] = (byte) 255;
            }
        });
        return out;
    }

    // ---------- 周期平滑 Perlin 近似（Gradient Noise）与 Worley ----------

    private static float perlinFbm3D(float x, float y, float z, int baseFreq, int octaves, int seed) {
        float sum = 0.0f;
        float amp = 0.5f;
        float norm = 0.0f;
        int freq = baseFreq;
        for (int i = 0; i < octaves; i++) {
            sum += gradNoise3D(x * freq, y * freq, z * freq, freq, seed + i * 59) * amp;
            norm += amp;
            amp *= 0.5f;
            freq *= 2;
        }
        return clamp01((sum / Math.max(1e-5f, norm)) * 0.5f + 0.5f);
    }

    private static float perlinFbm2D(float x, float y, int baseFreq, int octaves, int seed) {
        float sum = 0.0f;
        float amp = 0.5f;
        float norm = 0.0f;
        int freq = baseFreq;
        for (int i = 0; i < octaves; i++) {
            sum += gradNoise2D(x * freq, y * freq, freq, seed + i * 71) * amp;
            norm += amp;
            amp *= 0.5f;
            freq *= 2;
        }
        return clamp01((sum / Math.max(1e-5f, norm)) * 0.5f + 0.5f);
    }

    private static float gradNoise3D(float x, float y, float z, int period, int seed) {
        int xi = floorMod((int) Math.floor(x), period);
        int yi = floorMod((int) Math.floor(y), period);
        int zi = floorMod((int) Math.floor(z), period);
        int x1 = (xi + 1) % period;
        int y1 = (yi + 1) % period;
        int z1 = (zi + 1) % period;

        float xf = x - (float) Math.floor(x);
        float yf = y - (float) Math.floor(y);
        float zf = z - (float) Math.floor(z);

        float u = fade(xf);
        float v = fade(yf);
        float w = fade(zf);

        float n000 = gradDot3(xi, yi, zi, xf, yf, zf, seed);
        float n100 = gradDot3(x1, yi, zi, xf - 1.0f, yf, zf, seed);
        float n010 = gradDot3(xi, y1, zi, xf, yf - 1.0f, zf, seed);
        float n110 = gradDot3(x1, y1, zi, xf - 1.0f, yf - 1.0f, zf, seed);
        float n001 = gradDot3(xi, yi, z1, xf, yf, zf - 1.0f, seed);
        float n101 = gradDot3(x1, yi, z1, xf - 1.0f, yf, zf - 1.0f, seed);
        float n011 = gradDot3(xi, y1, z1, xf, yf - 1.0f, zf - 1.0f, seed);
        float n111 = gradDot3(x1, y1, z1, xf - 1.0f, yf - 1.0f, zf - 1.0f, seed);

        float x00 = lerp(n000, n100, u);
        float x10 = lerp(n010, n110, u);
        float x01 = lerp(n001, n101, u);
        float x11 = lerp(n011, n111, u);
        return lerp(lerp(x00, x10, v), lerp(x01, x11, v), w);
    }

    private static float gradNoise2D(float x, float y, int period, int seed) {
        int xi = floorMod((int) Math.floor(x), period);
        int yi = floorMod((int) Math.floor(y), period);
        int x1 = (xi + 1) % period;
        int y1 = (yi + 1) % period;
        float xf = x - (float) Math.floor(x);
        float yf = y - (float) Math.floor(y);
        float u = fade(xf);
        float v = fade(yf);
        float n00 = gradDot2(xi, yi, xf, yf, seed);
        float n10 = gradDot2(x1, yi, xf - 1.0f, yf, seed);
        float n01 = gradDot2(xi, y1, xf, yf - 1.0f, seed);
        float n11 = gradDot2(x1, y1, xf - 1.0f, yf - 1.0f, seed);
        return lerp(lerp(n00, n10, u), lerp(n01, n11, u), v);
    }

    private static float gradDot3(int ix, int iy, int iz, float dx, float dy, float dz, int seed) {
        int h = hashInt(ix, iy, iz, seed) & 15;
        float u = h < 8 ? dx : dy;
        float v = h < 4 ? dy : (h == 12 || h == 14 ? dx : dz);
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    private static float gradDot2(int ix, int iy, float dx, float dy, int seed) {
        int h = hashInt(ix, iy, 0, seed) & 7;
        float u = h < 4 ? dx : dy;
        float v = h < 4 ? dy : dx;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    private static float tileableWorley3D(float x, float y, float z, int cells, int seed) {
        float px = x * cells;
        float py = y * cells;
        float pz = z * cells;
        int cx = (int) Math.floor(px);
        int cy = (int) Math.floor(py);
        int cz = (int) Math.floor(pz);
        float minDistSq = 10.0f;

        for (int dz = -1; dz <= 1; dz++) {
            int nz = floorMod(cz + dz, cells);
            for (int dy = -1; dy <= 1; dy++) {
                int ny = floorMod(cy + dy, cells);
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = floorMod(cx + dx, cells);
                    float ox = cx + dx + hash01(nx, ny, nz, seed);
                    float oy = cy + dy + hash01(nx, ny, nz, seed + 13);
                    float oz = cz + dz + hash01(nx, ny, nz, seed + 29);
                    float rx = ox - px;
                    float ry = oy - py;
                    float rz = oz - pz;
                    float dSq = rx * rx + ry * ry + rz * rz;
                    if (dSq < minDistSq) {
                        minDistSq = dSq;
                    }
                }
            }
        }
        return clamp01((float) Math.sqrt(minDistSq));
    }

    private static float tileableWorley2D(float x, float y, int cells, int seed) {
        float px = x * cells;
        float py = y * cells;
        int cx = (int) Math.floor(px);
        int cy = (int) Math.floor(py);
        float minDistSq = 10.0f;
        for (int dy = -1; dy <= 1; dy++) {
            int ny = floorMod(cy + dy, cells);
            for (int dx = -1; dx <= 1; dx++) {
                int nx = floorMod(cx + dx, cells);
                float ox = cx + dx + hash01(nx, ny, 0, seed);
                float oy = cy + dy + hash01(nx, ny, 0, seed + 19);
                float rx = ox - px;
                float ry = oy - py;
                float dSq = rx * rx + ry * ry;
                if (dSq < minDistSq) {
                    minDistSq = dSq;
                }
            }
        }
        return clamp01((float) Math.sqrt(minDistSq));
    }

    private static int hashInt(int x, int y, int z, int seed) {
        int h = x * 374761393 + y * 668265263 + z * 2147483647 + seed * 1597334677;
        h = (h ^ (h >>> 13)) * 1274126177;
        return h ^ (h >>> 16);
    }

    private static float hash01(int x, int y, int z, int seed) {
        return (hashInt(x, y, z, seed) & 0xFFFFFF) / (float) 0x1000000;
    }

    private static byte toByte(float v) {
        return (byte) Math.round(clamp01(v) * 255.0f);
    }

    private static float remap(float v, float lo, float hi, float nlo, float nhi) {
        return nlo + (v - lo) / Math.max(1e-5f, hi - lo) * (nhi - nlo);
    }

    private static int floorMod(int a, int m) {
        int r = a % m;
        return r < 0 ? r + m : r;
    }

    private static float fade(float t) {
        return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }
}
