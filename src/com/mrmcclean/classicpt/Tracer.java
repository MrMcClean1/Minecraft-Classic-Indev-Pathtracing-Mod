package com.mrmcclean.classicpt;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * The OpenGL side: the level as one 3D texture (Classic and Indev keep the whole level in one array, so there are
 * no chunks to manage), terrain.png and clouds.png, a table of each block's shape and face textures, the light
 * list, and four compute passes drawn over the world before the HUD:
 *   trace.comp (path tracing) -> temporal.comp (adds frames up) -> atrous.comp (spatial filter) -> compose.comp.
 * The denoiser follows the Alpha/Beta tracers' (OFF: frames added up only; Standard: + 3 filter passes;
 * Advanced: + firefly cut, 5 passes, brightness-aware). Needs OpenGL 4.3 (compute shaders).
 *
 * NVIDIA RTX (opt-in, classicpt.properties, see Settings): with DLSS the trace is nudged by a different fraction of
 * a pixel each frame, dlss_inputs.comp makes depth and motion, and the composed picture goes to DLSS on the Vulkan
 * side (VkBridge) at a render size DLSS picks, coming back window sized. With Ray Reconstruction the own denoiser is
 * skipped: rr_prep.comp hands NVIDIA's denoiser the noisy HDR picture and its guides, tonemap.comp finishes its
 * window-sized result. Either one failing falls back to the plain path on the same frame.
 */
final class Tracer {
    // shapes (trace.comp)
    static final int AIR = 0, CUBE = 1, CUTOUT = 2, CROSS = 3, WATER = 4, LAVA = 5, SLAB = 6, TORCH = 7, LOW = 8;
    static final int MAX_LIGHTS = 64;

    private final Game g;
    final Settings settings = new Settings();
    boolean ok, failed;
    String status = "not started";
    private int prog, progTemporal, progAtrous, progCompose, progBloom, progInputs, progRrPrep, progTonemap, progRcas, worldTex, atlasTex, cloudsTex, infoBuf, lightBuf, mobBuf;
    private int lightTex, albedoTex, outTex, sharpTex, bloomA, bloomB, bloomW, bloomH, hazeTex;
    // NVIDIA: DLSS's depth and motion, Ray Reconstruction's inputs (render size) and its tone-mapped result (window size)
    private int depthTex, motionTex, rrHdr, rrDiffuse, rrNormal, rrSpecular, rrOut, rrOutW, rrOutH;
    private static final float NEAR = 0.05f;
    private int progDraw;
    /** Set by Hooks for this frame: the picture goes under the game's mobs and hand, with the traced depth. */
    boolean underGame;
    private int jitterFrame;
    private float jitX, jitY, prevJitX, prevJitY;
    private final FloatBuffer camMv = BufferUtils.createFloatBuffer(16), camPr = BufferUtils.createFloatBuffer(16);
    private final GLSync[] frameFences = new GLSync[2];
    private int frameFenceIdx;
    boolean dlssActive, rrActive, rrFailed; // what made the last frame's picture; RR off after it refused (until F7)
    /** AMD FSR 3.1 (upscaler=fsr, any GPU): the other tracers' port, fed the same depth and motion DLSS gets. */
    private final Fsr3 fsr = new Fsr3();
    boolean fsrActive;
    int fsrFrames;
    int dlssFrames, rrFrames;              // frames DLSS / Ray Reconstruction made
    private final int[] geomTex = new int[2], accumTex = new int[2], tmpTex = new int[2];
    private int outW, outH, frame, history, cur;
    private boolean historyValid;
    private float[] prevCam;            // last frame's camera: position, forward, right, up
    private final long start = System.nanoTime();
    byte[] copy;                        // what the GPU has (block ids)
    byte[] copyMeta;                    // Indev block metadata (upper nibble of level.e), null on Classic
    private int sx, sy, sz, scanY;
    private Object levelSeen;
    private float waterY, groundY;
    private boolean borderLava;
    private float lastTan = (float) Math.tan(Math.toRadians(70) / 2), lastAspect = 16f / 9f, prevTan = -1f;
    private boolean prevThirdPerson;
    int lightCount, layersUploaded;
    // Auto render scale (Settings.autoScale): the scale now, and the frame times it goes by
    private float autoNow = -1, autoBase = -1;
    private long lastRenderNs, lastAdjustNs;
    private double ftSum;
    private int ftN;
    /** The render scale in use (Auto's current one, or the set one). */
    float scaleNow() { return settings.autoScale && autoNow > 0 ? autoNow : settings.renderScale; }
    private ShortBuffer layerBuf; // one level layer for the GPU, kept (a new native buffer each frame water flowed was a stutter)
    private FloatBuffer lightsBuf;
    double lastMs;
    boolean photo;                      // photo mode: add up until clean, then save
    String photoSaved;
    /** Where the next photo goes (a time-lapse frame) and what runs once it is saved; null: screenshots/<date>. */
    private File photoTarget;
    private Runnable photoThen;
    /** Photo mode's focus distance (blocks): what the crosshair points at when it starts. */
    float focus = 16f;
    int[][] faces;

    Tracer(Game g) {
        this.g = g;
        settings.load();
    }

    private void init() {
        if (!GLContext.getCapabilities().OpenGL43) {
            failed = true;
            status = "needs OpenGL 4.3 (compute shaders); this context: " + GL11.glGetString(GL11.GL_VERSION);
            Hooks.log(status);
            return;
        }
        try {
            prog = program("trace");
            progTemporal = program("temporal");
            progAtrous = program("atrous");
            progCompose = program("compose");
            progBloom = program("bloom");
            progInputs = program("dlss_inputs");
            progRrPrep = program("rr_prep");
            progTonemap = program("tonemap");
            progRcas = program("rcas");
            progDraw = drawProgram();
            atlasTex = loadTexture("/terrain.png", false);
            cloudsTex = loadTexture("/clouds.png", true);
            infoBuf = blockTable();
            mobBuf = GL15.glGenBuffers(); // the mobs' boxes, for their shadows
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, mobBuf);
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, MAX_MOBS * 32L, GL15.GL_DYNAMIC_DRAW);
            lightBuf = GL15.glGenBuffers();
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, lightBuf);
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, MAX_LIGHTS * 16L, GL15.GL_DYNAMIC_DRAW);
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
            ok = true;
            status = "running (" + GL11.glGetString(GL11.GL_RENDERER) + ")";
            Hooks.log("path tracer ready: " + status);
        } catch (Throwable t) {
            failed = true;
            status = "failed to start: " + t.getMessage();
            Hooks.log(status);
        }
    }

    private static String read(String path) throws Exception {
        InputStream in = Tracer.class.getResourceAsStream(path);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        in.close();
        return new String(o.toByteArray(), "UTF-8");
    }

    /**
     * The picture onto the screen. Drawn right after the game's terrain (Hooks.afterTerrain), it also writes the traced
     * depth, so the game's own bots, mobs, particles, block cracks and outline, and the hand, still draw over it.
     */
    private static int drawProgram() throws Exception {
        String vs = "#version 430 compatibility\n"
                + "out vec2 vUv;\n"
                + "void main() { vUv = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }\n";
        String fs = "#version 430 compatibility\n"
                + "in vec2 vUv;\n"
                + "uniform sampler2D uColor, uGeom;\n"
                + "uniform int uDepth;\n"
                + "uniform float uTan, uAspect, uA, uB;\n"
                + "out vec4 frag;\n"
                + "void main() {\n"
                + "  frag = vec4(texture(uColor, vUv).rgb, 1.0);\n"
                + "  float d = 1.0;\n"
                + "  float t = uDepth == 1 ? texture(uGeom, vUv).w : -1.0;\n"
                + "  if (t >= 0.0) {\n" // distance along the ray to distance along the view axis, then the game's depth
                + "    vec2 n = vUv * 2.0 - 1.0;\n"
                + "    float z = max(t / length(vec3(1.0, n.x * uTan * uAspect, n.y * uTan)), 0.01);\n"
                + "    z = z * 1.004 + 0.003;\n" // a hair behind: the game's cracks and outline lie right on the face, with no offset
                + "    d = clamp((-uA + uB / z) * 0.5 + 0.5, 0.0, 1.0);\n"
                + "  }\n"
                + "  gl_FragDepth = d;\n"
                + "}\n";
        int p = GL20.glCreateProgram();
        for (int i = 0; i < 2; i++) {
            int sh = GL20.glCreateShader(i == 0 ? GL20.GL_VERTEX_SHADER : GL20.GL_FRAGMENT_SHADER);
            GL20.glShaderSource(sh, i == 0 ? vs : fs);
            GL20.glCompileShader(sh);
            if (GL20.glGetShaderi(sh, GL20.GL_COMPILE_STATUS) == 0) throw new IllegalStateException("draw: " + GL20.glGetShaderInfoLog(sh, 16384));
            GL20.glAttachShader(p, sh);
        }
        GL20.glLinkProgram(p);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == 0) throw new IllegalStateException("draw link: " + GL20.glGetProgramInfoLog(p, 16384));
        return p;
    }

    private static int program(String name) throws Exception {
        int s = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        GL20.glShaderSource(s, read("/assets/classicpt/" + name + ".comp"));
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) throw new IllegalStateException(name + ": " + GL20.glGetShaderInfoLog(s, 16384));
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, s);
        GL20.glLinkProgram(p);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == 0) throw new IllegalStateException(name + " link: " + GL20.glGetProgramInfoLog(p, 16384));
        return p;
    }

    /** A texture from the game's jar (terrain.png, clouds.png); 0 if the jar hasn't it. */
    private int loadTexture(String path, boolean smoothRepeat) throws Exception {
        InputStream in = g.mc.getClass().getResourceAsStream(path);
        if (in == null) return 0;
        BufferedImage img = ImageIO.read(in);
        in.close();
        int w = img.getWidth(), h = img.getHeight();
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int p = img.getRGB(x, y);
                buf.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
            }
        buf.flip();
        int t = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        int filter = GL11.GL_NEAREST, wrap = smoothRepeat ? GL11.GL_REPEAT : GL12.GL_CLAMP_TO_EDGE;
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return t;
    }

    /** Shape of each block id (the textures come from the game's own tiles). */
    static int shapeOf(int id, boolean indev, boolean exists) {
        if (!exists) return AIR;
        switch (id) {
            case 8: case 9: return WATER;
            case 10: case 11: return LAVA;
            case 18: case 20: return CUTOUT;
            case 6: case 37: case 38: case 39: case 40: case 51: return CROSS;
            case 44: return SLAB;
            case 50: return TORCH;
        }
        if (indev) {
            if (id == 52) return WATER;   // Indev 0.31's infinite water source
            if (id == 53) return LAVA;    // and infinite lava source
            if (id == 55 || id == 59) return CROSS; // gear, crops
            if (id == 60) return LOW;     // farmland
        }
        return CUBE;
    }

    private int blockTable() {
        faces = g.faces();
        IntBuffer b = BufferUtils.createIntBuffer(256 * 8);
        for (int id = 0; id < 256; id++) {
            int[] f = faces[id];
            b.put(id == 0 ? AIR : shapeOf(id, g.indev, f != null));
            for (int k = 0; k < 6; k++) b.put(f == null ? 0 : Math.max(0, f[k]));
            b.put(0);
        }
        b.flip();
        int buf = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buf);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, b, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        return buf;
    }

    // ---------------------------------------------------------------- the level on the GPU

    private void worldTexture(Object level) {
        byte[] blocks = g.blocks();
        sx = g.sizeX(); sy = g.sizeY(); sz = g.sizeZ();
        if (blocks == null || sx * sy * sz != blocks.length) return;
        copy = blocks.clone();
        byte[] data = g.data();
        copyMeta = data != null && data.length == copy.length ? new byte[copy.length] : null;
        if (worldTex != 0) GL11.glDeleteTextures(worldTex);
        worldTex = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, worldTex);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 2);
        ShortBuffer buf = BufferUtils.createShortBuffer(copy.length);
        for (int i = 0; i < copy.length; i++) {
            int m = copyMeta != null ? (data[i] >>> 4) & 15 : 0;
            if (copyMeta != null) copyMeta[i] = (byte) m;
            buf.put((short) ((copy[i] & 255) | (m << 8)));
        }
        buf.flip();
        // the level's index is (y * zSize + z) * xSize + x, so the texture is x by z by y (low byte = id, high byte = meta)
        GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_R16UI, sx, sz, sy, 0, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_SHORT, buf);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        levelSeen = level;
        resetHistory();
        edges();
        Hooks.log("level on the GPU: " + sx + " x " + sy + " x " + sz + ", water around it at " + waterY + ", ground " + groundY);
    }

    /** What lies around the map: Classic says (its water level, ground two below); Indev from the map's own border (water, lava on Hell, or grass). */
    private void edges() {
        borderLava = false;
        int wl = g.waterLevel();
        if (wl >= 0) { waterY = wl; groundY = wl - 2; return; }
        List<Integer> ws = new ArrayList<Integer>(), ls = new ArrayList<Integer>(), gs = new ArrayList<Integer>();
        for (int i = 0; i < Math.max(sx, sz); i += 4)
            for (int side = 0; side < 4; side++) {
                int x = side == 0 ? 0 : side == 1 ? sx - 1 : Math.min(i, sx - 1), z = side == 2 ? 0 : side == 3 ? sz - 1 : Math.min(i, sz - 1);
                int top = -1, wtop = -1, ltop = -1;
                for (int y = sy - 1; y >= 0 && top < 0; y--) {
                    int id = copy[(y * sz + z) * sx + x] & 255;
                    if (id == 8 || id == 9 || id == 52) { if (wtop < 0) wtop = y; }
                    else if (id == 10 || id == 11 || id == 53) { if (ltop < 0) ltop = y; }
                    else if (id != 0) top = y;
                }
                if (wtop >= 0) ws.add(wtop + 1);
                if (ltop >= 0) ls.add(ltop + 1);
                gs.add(top + 1);
            }
        Collections.sort(ws);
        Collections.sort(ls);
        Collections.sort(gs);
        groundY = gs.isEmpty() ? 0 : gs.get(gs.size() / 2);
        if (ls.size() > gs.size() / 3 && ls.size() >= ws.size()) {
            borderLava = true;
            waterY = ls.get(ls.size() / 2);
        } else {
            waterY = ws.size() > gs.size() / 3 ? ws.get(ws.size() / 2) : -1000;
        }
    }

    /** A few layers a frame: any that changed go to the GPU (blocks placed, mined, flowing). */
    private void scan() {
        byte[] blocks = g.blocks();
        if (blocks == null || blocks.length != copy.length) return;
        byte[] data = g.data();
        boolean hasMeta = copyMeta != null && data != null && data.length == copy.length;
        int layer = sx * sz, per = Math.max(1, Math.min(sy, (1 << 20) / layer));
        ShortBuffer buf = null;
        for (int k = 0; k < per; k++) {
            int y = scanY;
            scanY = (scanY + 1) % sy;
            int o = y * layer;
            boolean diff = false;
            for (int i = o; i < o + layer; i++) {
                if (blocks[i] != copy[i] || (hasMeta && (((data[i] >>> 4) & 15) != (copyMeta[i] & 15)))) { diff = true; break; }
            }
            if (!diff) continue;
            System.arraycopy(blocks, o, copy, o, layer);
            if (layerBuf == null || layerBuf.capacity() < layer) layerBuf = BufferUtils.createShortBuffer(layer);
            buf = layerBuf;
            buf.clear();
            for (int i = o; i < o + layer; i++) {
                int m = hasMeta ? (data[i] >>> 4) & 15 : 0;
                if (hasMeta) copyMeta[i] = (byte) m;
                buf.put((short) ((copy[i] & 255) | (m << 8)));
            }
            buf.flip();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, worldTex);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 2);
            GL12.glTexSubImage3D(GL12.GL_TEXTURE_3D, 0, 0, 0, y, sx, sz, 1, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_SHORT, buf);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            layersUploaded++;
        }
    }

    static final int MAX_MOBS = 16;
    static boolean mobShadowsOff; // the test's picture without them
    float[] lastSun = {0.35f, 0.86f, 0.37f}; // where the sun (or moon) was last frame (the test aims at your shadow)
    int mobCount;
    private final float[] mobBoxes = new float[MAX_MOBS * 8];
    private FloatBuffer mobFb;

    /** The nearest mobs' boxes (bots and you too) each frame, for the shadows they cast (the game draws the mobs themselves). */
    private void mobs(float[] v) {
        mobCount = g.entityBoxes(mobBoxes, MAX_MOBS, v[0], v[1], v[2]);
        if (mobCount == 0) return;
        if (mobFb == null) mobFb = BufferUtils.createFloatBuffer(MAX_MOBS * 8);
        mobFb.clear();
        mobFb.put(mobBoxes, 0, mobCount * 8).flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, mobBuf);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0, mobFb);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /** The nearest light-giving blocks (torches, fire, lava with air over it), for the shader to pick from. */
    private void lights(float[] v) {
        final int cx = (int) Math.floor(v[0]), cy = (int) Math.floor(v[1]), cz = (int) Math.floor(v[2]);
        List<int[]> found = new ArrayList<int[]>();
        int r = 20;
        for (int y = Math.max(0, cy - 12); y < Math.min(sy, cy + 12); y++)
            for (int z = Math.max(0, cz - r); z < Math.min(sz, cz + r); z++)
                for (int x = Math.max(0, cx - r); x < Math.min(sx, cx + r); x++) {
                    int idx = (y * sz + z) * sx + x;
                    int id = copy[idx] & 255;
                    int shape = id == 0 ? AIR : shapeOf(id, g.indev, faces[id] != null);
                    if (id == 50 || id == 51 || (shape == LAVA && (y + 1 >= sy || copy[((y + 1) * sz + z) * sx + x] == 0)))
                        found.add(new int[]{x, y, z, id, (x - cx) * (x - cx) + (y - cy) * (y - cy) + (z - cz) * (z - cz), copyMeta != null ? copyMeta[idx] & 15 : 0});
                }
        Collections.sort(found, new Comparator<int[]>() { public int compare(int[] a, int[] b) { return a[4] - b[4]; } });
        lightCount = Math.min(MAX_LIGHTS, found.size());
        if (lightsBuf == null) lightsBuf = BufferUtils.createFloatBuffer(MAX_LIGHTS * 4);
        FloatBuffer f = lightsBuf;
        f.clear();
        for (int i = 0; i < lightCount; i++) {
            int[] l = found.get(i);
            float ox = 0.5f, oy = 0.5f, oz = 0.5f;
            if (l[3] == 50) {
                int m = l[5];
                if (m == 1) { ox = 0.25f; oy = 0.82f; }
                else if (m == 2) { ox = 0.75f; oy = 0.82f; }
                else if (m == 3) { oz = 0.25f; oy = 0.82f; }
                else if (m == 4) { oz = 0.75f; oy = 0.82f; }
                else { oy = 0.65f; }
            }
            f.put(l[0] + ox).put(l[1] + oy).put(l[2] + oz).put(l[3]);
        }
        while (f.hasRemaining()) f.put(0);
        f.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, lightBuf);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0, f);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    private static int texture(int w, int h, int format, boolean smooth) {
        int t = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        int f = smooth ? GL11.GL_LINEAR : GL11.GL_NEAREST;
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, f);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, f);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, 1, format, w, h);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return t;
    }

    /** The denoiser's pictures, at the traced size (the window times the render scale). */
    private void targets(int w, int h) {
        if (w == outW && h == outH && outTex != 0) return;
        if (outTex != 0) {
            GL11.glDeleteTextures(lightTex); GL11.glDeleteTextures(albedoTex); GL11.glDeleteTextures(outTex); GL11.glDeleteTextures(sharpTex); GL11.glDeleteTextures(hazeTex);
            for (int t : new int[]{depthTex, motionTex, rrHdr, rrDiffuse, rrNormal, rrSpecular}) GL11.glDeleteTextures(t);
            for (int i = 0; i < 2; i++) { GL11.glDeleteTextures(geomTex[i]); GL11.glDeleteTextures(accumTex[i]); GL11.glDeleteTextures(tmpTex[i]); }
        }
        lightTex = texture(w, h, GL30.GL_RGBA16F, false);
        hazeTex = texture(w, h, GL30.GL_RGBA16F, false);
        albedoTex = texture(w, h, GL11.GL_RGBA8, false);
        outTex = texture(w, h, GL11.GL_RGBA8, true);
        sharpTex = texture(w, h, GL11.GL_RGBA8, true);
        depthTex = texture(w, h, GL30.GL_R32F, false);
        motionTex = texture(w, h, GL30.GL_RG16F, false);
        rrHdr = texture(w, h, GL30.GL_RGBA16F, false);
        rrDiffuse = texture(w, h, GL30.GL_RGBA16F, false);
        rrNormal = texture(w, h, GL30.GL_RGBA16F, false);
        rrSpecular = texture(w, h, GL30.GL_RGBA16F, false);
        for (int i = 0; i < 2; i++) {
            geomTex[i] = texture(w, h, GL30.GL_RGBA16F, false);
            accumTex[i] = texture(w, h, GL30.GL_RGBA16F, false);
            tmpTex[i] = texture(w, h, GL30.GL_RGBA16F, false);
        }
        outW = w;
        outH = h;
        resetHistory();
    }

    // ---------------------------------------------------------------- each frame

    /** Traces the frame and draws it over the world. Returns false when it didn't (no level, not ready). */
    boolean render(float partial) {
        if (failed) return false;
        if (!ok) { init(); if (!ok) return false; }
        Object level = g.level();
        float[] v = g.view(partial);
        if (level == null || v == null) return false;
        long t0 = System.nanoTime();
        if (level != levelSeen || copy == null) worldTexture(level);
        if (copy == null) return false;
        scan();
        if (frame % 20 == 0) lights(v);
        mobs(v);
        int w = g.width(), h = g.height();
        if (w <= 0 || h <= 0) return false;
        Settings st = settings;
        boolean nvUp = VkBridge.wanted(st) && VkBridge.ensure(st);
        boolean dlssFrame = nvUp && st.upscaler == Settings.UPSCALER_DLSS && !photo && st.view == 0 && VkBridge.dlssReady();
        boolean rrFrame = dlssFrame && st.rayReconstruction && !rrFailed && VkBridge.rrReady();
        boolean fsrFrame = !dlssFrame && st.upscaler == Settings.UPSCALER_FSR && !photo && st.view == 0 && !fsr.failed();
        float scale = st.renderScale;
        if (st.autoScale && !dlssFrame && !fsrFrame && !photo) { // Auto: lower the scale to hold 60 fps, back up when there's room
            long now = System.nanoTime();
            if (lastRenderNs != 0) { double ms = (now - lastRenderNs) / 1e6; if (ms < 250) { ftSum += ms; ftN++; } }
            lastRenderNs = now;
            if (autoNow <= 0 || autoNow > st.renderScale || autoBase != st.renderScale) { autoNow = st.renderScale; autoBase = st.renderScale; } // a preset or the slider set a new most
            if (ftN >= 30 && now - lastAdjustNs > 1_500_000_000L) {
                double avg = ftSum / ftN;
                ftSum = 0; ftN = 0; lastAdjustNs = now;
                if (avg > 17.5 && autoNow > 0.35f) autoNow = Math.max(0.35f, autoNow - (avg > 30 ? 0.15f : 0.05f));
                else if (avg < 13.0 && autoNow < st.renderScale) autoNow = Math.min(st.renderScale, autoNow + 0.05f);
            }
            scale = autoNow;
        } else { lastRenderNs = 0; ftSum = 0; ftN = 0; autoNow = -1; }
        int tw = Math.max(16, Math.round(w * scale)), th = Math.max(16, Math.round(h * scale));
        if (dlssFrame) { // DLSS takes render sizes in a range per mode
            int[] ds = nvSizes(rrFrame, w, h);
            if (ds != null && ds[2] > 0 && ds[4] > 0) { tw = Math.max(ds[2], Math.min(ds[4], tw)); th = Math.max(ds[3], Math.min(ds[5], th)); }
        }
        targets(tw, th);
        if ((st.lowLatency == 2 || st.frameGeneration) && VkBridge.reflexOn()) { VkBridge.reflexFrame(0); VkBridge.reflexFrame(1); VkBridge.reflexFrame(2); }
        else if (st.lowLatency >= 1) GL11.glFinish(); // low latency: no frame waits in line
        else {
            // 2-slot fence ring: allows 1 frame of CPU/GPU overlap without building a multi-frame lag queue
            GLSync fence = frameFences[frameFenceIdx];
            if (fence != null) {
                GL32.glClientWaitSync(fence, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, 100_000_000L);
                GL32.glDeleteSync(fence);
                frameFences[frameFenceIdx] = null;
            }
        }
        prevJitX = jitX; prevJitY = jitY;
        if (dlssFrame) { jitterFrame++; jitX = halton(jitterFrame, 2, tw, w) - 0.5f; jitY = halton(jitterFrame, 3, tw, w) - 0.5f; }
        else if (fsrFrame) { float[] j = Fsr3.jitter(jitterFrame++, tw, w); jitX = j[0]; jitY = j[1]; }
        else { jitX = 0f; jitY = 0f; }

        // camera: when tracing under the game's mobs/outline/hand during live play, read the game's actual
        // OpenGL modelview + projection matrices so third-person pullback (F5), view bobbing, hurt tilt and
        // underwater FOV stay pixel-locked with entities, the player model, cracks, and block outlines.
        float[] camNow = null;
        float tan = (float) Math.tan(Math.toRadians(70) / 2);
        boolean thirdPerson = g.thirdPerson();
        if (underGame && !Test.running() && !TimeLapse.running() && !Museum.running()) {
            camMv.clear(); camPr.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, camMv);
            GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, camPr);
            float m0 = camMv.get(0), m1 = camMv.get(1), m2 = camMv.get(2);
            float m4 = camMv.get(4), m5 = camMv.get(5), m6 = camMv.get(6);
            float m8 = camMv.get(8), m9 = camMv.get(9), m10 = camMv.get(10);
            float tx = camMv.get(12), ty = camMv.get(13), tz = camMv.get(14);
            float ex = -(m0 * tx + m1 * ty + m2 * tz);
            float ey = -(m4 * tx + m5 * ty + m6 * tz);
            float ez = -(m8 * tx + m9 * ty + m10 * tz);
            float p5 = camPr.get(5);
            // Allow up to 12 blocks Manhattan distance from player eye so Indev's 4-block F5 third-person camera is accepted
            if (p5 > 0.1f && Math.abs(ex - v[0]) + Math.abs(ey - v[1]) + Math.abs(ez - v[2]) < 12.0f) {
                float l0 = (float) Math.sqrt(m0 * m0 + m4 * m4 + m8 * m8);
                float l1 = (float) Math.sqrt(m1 * m1 + m5 * m5 + m9 * m9);
                float l2 = (float) Math.sqrt(m2 * m2 + m6 * m6 + m10 * m10);
                if (l0 > 0.9f && l0 < 1.1f && l1 > 0.9f && l1 < 1.1f && l2 > 0.9f && l2 < 1.1f) {
                    camNow = new float[]{ex, ey, ez, -m2 / l2, -m6 / l2, -m10 / l2, m0 / l0, m4 / l0, m8 / l0, m1 / l1, m5 / l1, m9 / l1};
                    tan = 1f / p5;
                }
            }
        }
        if (camNow == null) {
            // fallback (tests, time-lapse, museum, or beforeHud): pitch down is positive, yaw turns from -z toward +x
            double yaw = Math.toRadians(v[3]), pitch = Math.toRadians(v[4]);
            float fx = (float) (Math.sin(yaw) * Math.cos(pitch)), fy = (float) -Math.sin(pitch), fz = (float) (-Math.cos(yaw) * Math.cos(pitch));
            float rx = (float) Math.cos(yaw), rz = (float) Math.sin(yaw);
            float ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;  // right x forward
            camNow = new float[]{v[0] - fx * 0.1f, v[1] - fy * 0.1f, v[2] - fz * 0.1f, fx, fy, fz, rx, 0, rz, ux, uy, uz};
        }
        float rx = camNow[6], rz = camNow[8];
        boolean camJump = prevCam != null
                && (Math.abs(camNow[0] - prevCam[0]) + Math.abs(camNow[1] - prevCam[1]) + Math.abs(camNow[2] - prevCam[2]) > 2.5f
                || thirdPerson != prevThirdPerson || (prevTan > 0f && Math.abs(tan - prevTan) > 0.005f));
        if (camJump && !photo) historyValid = false;
        prevThirdPerson = thirdPerson;
        prevTan = tan;
        boolean nvReset = !historyValid || prevCam == null || camJump;
        if (photo && prevCam != null && !Arrays.equals(prevCam, camNow)) { photo = false; photoTarget = null; photoThen = null; Hooks.say("Photo cancelled: the view moved"); }
        float aspect = tw / (float) th;
        lastTan = tan;
        lastAspect = aspect;
        int gx = (tw + 7) / 8, gy = (th + 7) / 8;
        int prev = cur;
        cur ^= 1;

        // 1. trace
        GL20.glUseProgram(prog);
        GL20.glUniform3i(loc(prog, "uSize"), sx, sy, sz);
        camera(prog, camNow, tan, aspect, tw, th);
        GL20.glUniform1i(loc(prog, "uFrame"), frame);
        GL20.glUniform1i(loc(prog, "uLightCount"), lightCount);
        GL20.glUniform1i(loc(prog, "uMobCount"), mobShadowsOff ? 0 : mobCount);
        GL20.glUniform1i(loc(prog, "uSamples"), photo ? Math.max(4, st.samples) : st.samples);
        GL20.glUniform1i(loc(prog, "uBounces"), st.bounces);
        GL20.glUniform1i(loc(prog, "uView"), st.view);
        boolean farOn = st.farTerrain && !Test.running();
        int fxMask = farOn ? st.effects() : (st.effects() & ~Settings.FX_FAR);
        GL20.glUniform1i(loc(prog, "uEffects"), fxMask);
        GL20.glUniform1i(loc(prog, "uReflect"), st.reflections);
        float[] sun;
        float sunR = 3.0f, sunG = 2.85f, sunB = 2.6f, day = 1.0f;
        if (g.indev && !Test.running()) {
            double rad = g.celestialAngle(partial) * Math.PI * 2.0;
            float syDir = (float) Math.cos(rad);
            float sxDir = (float) Math.sin(rad);
            day = Math.max(0f, Math.min(1f, syDir * 2.0f + 0.5f));
            if (syDir >= -0.05f) {
                sun = norm(sxDir * 0.90f + 0.22f, Math.max(0.06f, syDir * 0.90f), 0.36f);
                float warm = Math.max(0f, Math.min(1f, 1f - syDir * 3.2f));
                float fade = Math.max(0f, Math.min(1f, (syDir + 0.05f) * 5.0f));
                sunR = (3.0f + 0.35f * warm) * fade;
                sunG = (2.85f - 1.15f * warm) * fade;
                sunB = (2.60f - 1.65f * warm) * fade;
            } else {
                // Moonlight when sun is below horizon
                sun = norm(-sxDir * 0.85f + 0.20f, Math.max(0.15f, -syDir * 0.85f), -0.32f);
                float moonFade = Math.max(0f, Math.min(1f, (-syDir - 0.05f) * 4.0f)) * (st.darkNights ? 0.55f : 1.0f);
                sunR = 0.26f * moonFade; sunG = 0.34f * moonFade; sunB = 0.52f * moonFade;
            }
            if (borderLava) { // Indev Hell theme: moody crimson overcast light
                sunR *= 0.45f; sunG *= 0.25f; sunB *= 0.20f;
                day = Math.min(day, 0.35f);
            }
        } else {
            sun = norm(0.35f, 0.86f, 0.37f);
        }
        GL20.glUniform3f(loc(prog, "uSunDir"), sun[0], sun[1], sun[2]);
        lastSun = sun;
        GL20.glUniform3f(loc(prog, "uSunColor"), sunR, sunG, sunB);
        GL20.glUniform1f(loc(prog, "uDay"), day);
        GL20.glUniform1i(loc(prog, "uDarkNights"), st.darkNights ? 1 : 0);
        GL20.glUniform1i(loc(prog, "uBorderLava"), borderLava ? 1 : 0);
        GL20.glUniform1i(loc(prog, "uIndev"), g.indev ? 1 : 0);
        int skyRgb = g.skyColor(partial);
        float sr = lin(skyRgb >> 16), sg = lin(skyRgb >> 8), sb = lin(skyRgb);
        float skyScale = st.darkNights ? (0.45f + 0.55f * day) : 1.0f;
        GL20.glUniform3f(loc(prog, "uSkyTop"), sr * 1.8f * skyScale, sg * 1.8f * skyScale, sb * 1.8f * skyScale);
        GL20.glUniform3f(loc(prog, "uSkyHorizon"), (sr * 0.6f + 0.4f * day) * skyScale, (sg * 0.6f + 0.4f * day) * skyScale, (sb * 0.6f + 0.4f * day) * skyScale);
        GL20.glUniform3f(loc(prog, "uFogColor"), (sr * 0.6f + 0.4f * day) * skyScale, (sg * 0.6f + 0.4f * day) * skyScale, (sb * 0.6f + 0.4f * day) * skyScale);
        GL20.glUniform1f(loc(prog, "uWaterY"), waterY);
        GL20.glUniform1f(loc(prog, "uGroundY"), groundY);
        GL20.glUniform1f(loc(prog, "uTime"), (System.nanoTime() - start) / 1e9f);
        GL20.glUniform1f(loc(prog, "uCloudY"), sy + 2);
        GL20.glUniform1f(loc(prog, "uCloudShadow"), cloudsTex == 0 ? 0f : st.cloudShadows);
        GL20.glUniform1f(loc(prog, "uFogEnd"), st.fogDistance);
        // the sky the camera sees: the game's own (its sky plane at the level's height + 10 in the level's sky colour,
        // its clouds, under the fog the game set up this frame), so the traced sky is the game's colour, not paler
        readGameFog(skyRgb);
        GL20.glUniform3f(loc(prog, "uGameSky"), (skyRgb >> 16 & 255) / 255f, (skyRgb >> 8 & 255) / 255f, (skyRgb & 255) / 255f);
        GL20.glUniform3f(loc(prog, "uGameFog"), gameFog[0], gameFog[1], gameFog[2]);
        int cloudRgb = g.cloudColor(partial);
        GL20.glUniform3f(loc(prog, "uGameCloud"), (cloudRgb >> 16 & 255) / 255f, (cloudRgb >> 8 & 255) / 255f, (cloudRgb & 255) / 255f);
        GL20.glUniform2f(loc(prog, "uGameFogRange"), gameFog[3], gameFog[4]);
        GL20.glUniform1f(loc(prog, "uSkyPlaneY"), sy + 10);
        GL20.glUniform1f(loc(prog, "uExposure"), 0.5f);
        GL20.glUniform1f(loc(prog, "uBrightness"), st.brightness);
        GL20.glUniform1i(loc(prog, "uLook"), st.view == 0 ? st.look : 1);
        float held = st.heldLight && g.holdingTorch() ? 1f : 0f;
        GL20.glUniform4f(loc(prog, "uHeld"), v[0] + rx * 0.4f, v[1] - 0.3f, v[2] + rz * 0.4f, held);
        GL20.glUniform2f(loc(prog, "uJitter"), jitX, jitY);
        GL20.glUniform1i(loc(prog, "uPointSample"), dlssFrame || fsrFrame ? 1 : 0);
        GL20.glUniform2f(loc(prog, "uDof"), photo ? st.photoAperture : 0f, focus);
        GL20.glUniform1f(loc(prog, "uMaxDist"), st.traceDistance > 0 ? st.traceDistance : (farOn ? 760f : 600f));
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, worldTex);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlasTex);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, cloudsTex);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, infoBuf);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, lightBuf);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, mobBuf);
        image(0, lightTex, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(1, albedoTex, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
        image(2, geomTex[cur], GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(3, hazeTex, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(gx, gy, 1);
        barrier();

        float[] pc = prevCam == null ? camNow : prevCam;
        dlssActive = rrActive = false;
        if (dlssFrame) dlssInputs(camNow, pc, tan, aspect, tw, th, gx, gy);
        if (rrFrame) {
            if (rayReconstruct(camNow, tan, aspect, tw, th, w, h, gx, gy, nvReset)) {
                rrActive = dlssActive = true;
                rrFrames++;
                finishFrame(rrOut, w, h, camNow, t0);
                return true;
            }
            rrFailed = true; // the own denoiser from now on (F7 tries again), this frame too
            historyValid = false;
            Hooks.log("Ray Reconstruction failed, back to the path tracer's own denoiser: " + VkBridge.status);
        }

        // 2. temporal
        GL20.glUseProgram(progTemporal);
        camera(progTemporal, camNow, tan, aspect, tw, th);
        GL20.glUniform2f(loc(progTemporal, "uJitter"), jitX, jitY);
        GL20.glUniform2f(loc(progTemporal, "uPrevJitter"), prevJitX, prevJitY);
        GL20.glUniform3f(loc(progTemporal, "uPrevCam"), pc[0], pc[1], pc[2]);
        GL20.glUniform3f(loc(progTemporal, "uPrevFwd"), pc[3], pc[4], pc[5]);
        GL20.glUniform3f(loc(progTemporal, "uPrevRight"), pc[6], pc[7], pc[8]);
        GL20.glUniform3f(loc(progTemporal, "uPrevUp"), pc[9], pc[10], pc[11]);
        GL20.glUniform1i(loc(progTemporal, "uHistoryValid"), historyValid ? 1 : 0);
        GL20.glUniform1f(loc(progTemporal, "uMaxHistory"), photo ? 4096f : st.denoiser == 2 ? 32f : 64f);
        GL20.glUniform1i(loc(progTemporal, "uAdvanced"), st.denoiser == 2 ? 1 : 0);
        image(0, lightTex, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(1, geomTex[cur], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(2, accumTex[prev], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(3, geomTex[prev], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(4, accumTex[cur], GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(gx, gy, 1);
        barrier();

        // 3. spatial filter: Standard 3 passes, Advanced 5 (also by brightness); OFF none
        int src = accumTex[cur];
        int passes = st.denoiser == 0 || st.view != 0 ? 0 : st.denoiser == 1 ? 3 : 5;
        if (photo) passes = Math.min(passes, 2); // photo mode has hundreds of frames: only a light touch
        GL20.glUseProgram(progAtrous);
        camera(progAtrous, camNow, tan, aspect, tw, th);
        GL20.glUniform1i(loc(progAtrous, "uAdvanced"), st.denoiser == 2 ? 1 : 0);
        for (int i = 0; i < passes; i++) {
            int dst = tmpTex[i & 1];
            GL20.glUniform1i(loc(progAtrous, "uStep"), 1 << i);
            image(0, src, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
            image(1, geomTex[cur], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
            image(2, dst, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
            GL43.glDispatchCompute(gx, gy, 1);
            barrier();
            src = dst;
        }

        // 4. compose (+ optional quarter-res HDR bloom in Cinematic mode)
        boolean doBloom = st.isCinematic() && st.view == 0 && progBloom != 0;
        if (doBloom) computeBloom(src, albedoTex, false, st.look, tw, th, 0.5f, st.brightness);
        GL20.glUseProgram(progCompose);
        GL20.glUniform2i(loc(progCompose, "uRes"), tw, th);
        GL20.glUniform1f(loc(progCompose, "uExposure"), 0.5f);
        GL20.glUniform1f(loc(progCompose, "uBrightness"), st.brightness);
        GL20.glUniform1i(loc(progCompose, "uLook"), st.view == 0 ? st.look : 1);
        GL20.glUniform1i(loc(progCompose, "uCinematic"), doBloom ? 1 : 0);
        if (doBloom) { GL13.glActiveTexture(GL13.GL_TEXTURE0); GL11.glBindTexture(GL11.GL_TEXTURE_2D, bloomA); }
        image(0, src, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(1, albedoTex, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
        image(2, outTex, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
        image(3, hazeTex, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(gx, gy, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT);
        if (doBloom) { GL13.glActiveTexture(GL13.GL_TEXTURE0); GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0); }

        int shown = outTex;
        fsrActive = false;
        if (fsrFrame) { // FSR 3.1 builds the window-sized picture from the jittered frames (and does its own sharpening)
            dlssInputs(camNow, pc, tan, aspect, tw, th, gx, gy);
            if (fsr.dispatch(outTex, depthTex, motionTex, tw, th, w, h, jitX, jitY, tan, NEAR, (float) (Math.max(1.0, lastMs) / 1000.0), st.sharpen, nvReset)) {
                shown = fsr.output(); fsrActive = true; fsrFrames++;
            }
            GL20.glUseProgram(0);
        }
        if (st.sharpen > 0.001f && !photo && !dlssFrame && !fsrActive) { // sharpening (AMD RCAS, as the other tracers); photos as traced
            GL20.glUseProgram(progRcas);
            GL20.glUniform2i(loc(progRcas, "uSize"), tw, th);
            GL20.glUniform1f(loc(progRcas, "uSharpness"), (float) Math.pow(2.0, -2.0 * (1.0 - Math.min(1f, st.sharpen))));
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, outTex);
            image(0, sharpTex, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
            GL43.glDispatchCompute(gx, gy, 1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            shown = sharpTex;
        }
        if (dlssFrame) {
            int t = VkBridge.dlss(outTex, depthTex, motionTex, tw, th, w, h, dlssMode(), nvCamera(camNow, tan), nvReset);
            if (t != 0) { shown = t; dlssActive = true; dlssFrames++; }
        }
        finishFrame(shown, w, h, camNow, t0);
        // photo.samples per pixel: each photo frame traces at least 4 (uSamples above)
        if (photo && history * Math.max(4, st.samples) >= st.photoSamples) savePhoto(tw, th);
        return true;
    }

    /** Puts the game's GL state back, draws the picture, counts the frame. */
    private void finishFrame(int tex, int w, int h, float[] camNow, long t0) {
        GL20.glUseProgram(0);
        for (int u = 0; u < 8; u++) GL42.glBindImageTexture(u, 0, 0, false, 0, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        if ((settings.lowLatency == 2 || settings.frameGeneration) && VkBridge.reflexOn()) VkBridge.reflexFrame(3); // Reflex: the frame's commands are handed over
        draw(tex, w, h);
        if (settings.lowLatency == 0 && !settings.frameGeneration) {
            if (frameFences[frameFenceIdx] != null) GL32.glDeleteSync(frameFences[frameFenceIdx]);
            frameFences[frameFenceIdx] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            frameFenceIdx ^= 1;
        }
        prevCam = camNow;
        historyValid = true;
        frame++;
        history++;
        lastMs = (System.nanoTime() - t0) / 1e6;
    }

    // ---------------------------------------------------------------- NVIDIA (VkBridge)

    /** DLSS's mode from the render scale, as the other tracers: DLAA at 100%, then Quality, Balanced, Performance, Ultra Performance. */
    int dlssMode() {
        float s = settings.renderScale;
        return s >= 0.99f ? 6 : s >= 0.64f ? 3 : s >= 0.55f ? 2 : s >= 0.45f ? 1 : 4;
    }

    private int[] sizeCache;
    private String sizeKey;

    private int[] nvSizes(boolean rr, int w, int h) {
        String key = rr + "," + dlssMode() + "," + w + "," + h;
        if (!key.equals(sizeKey)) { sizeCache = rr ? VkBridge.rrSizes(dlssMode(), w, h) : VkBridge.dlssSizes(dlssMode(), w, h); sizeKey = key; }
        return sizeCache;
    }

    /** Halton(index, base) in 0..1, repeating over DLSS's recommended phase count (8 x the upscale squared). */
    private static float halton(int index, int base, int renderW, int outW) {
        float r = outW / (float) Math.max(1, renderW);
        int n = Math.max(8, (int) Math.ceil(8 * r * r));
        int i = index % n + 1;
        float f = 1, x = 0;
        while (i > 0) { f /= base; x += f * (i % base); i /= base; }
        return x;
    }

    /** The game's fog for its sky: colour (0..1), linear start and end in blocks. */
    final float[] gameFog = {-1, 0, 0, 0, 256};
    private final FloatBuffer fogBuf = BufferUtils.createFloatBuffer(16);

    /**
     * The fog the game set up for this frame's terrain (read from OpenGL right after the game drew it, afterTerrain):
     * Classic fogs linearly from 0, Indev from a quarter of the distance, both to the view distance, in a colour
     * between the level's fog and sky colours. Only linear fog is taken (the dense fog under water or lava is not the
     * sky's); until the first reading, the level's sky colour lightened as Classic's fog is.
     */
    private void readGameFog(int skyRgb) {
        if (gameFog[0] < 0) {
            for (int k = 0; k < 3; k++) gameFog[k] = 0.3f * ((skyRgb >> (16 - 8 * k)) & 255) / 255f + 0.7f;
        }
        if (!underGame || GL11.glGetInteger(GL11.GL_FOG_MODE) != GL11.GL_LINEAR) return;
        fogBuf.clear();
        GL11.glGetFloat(GL11.GL_FOG_COLOR, fogBuf);
        float start = GL11.glGetFloat(GL11.GL_FOG_START), end = GL11.glGetFloat(GL11.GL_FOG_END);
        if (end <= start || end <= 0) return;
        gameFog[0] = fogBuf.get(0); gameFog[1] = fogBuf.get(1); gameFog[2] = fogBuf.get(2);
        gameFog[3] = start; gameFog[4] = end;
    }

    /** jitter x, y in pixels, tan(half fov y), near, camera position, forward, right, up (VkNv.dlss). */
    private float[] nvCamera(float[] c, float tan) {
        return new float[]{jitX, jitY, tan, NEAR, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], c[9], c[10], c[11]};
    }

    private void dlssInputs(float[] c, float[] pc, float tan, float aspect, int tw, int th, int gx, int gy) {
        GL20.glUseProgram(progInputs);
        camera(progInputs, c, tan, aspect, tw, th);
        GL20.glUniform2f(loc(progInputs, "uJitter"), jitX, jitY);
        GL20.glUniform3f(loc(progInputs, "uPrevFwd"), pc[3], pc[4], pc[5]);
        GL20.glUniform3f(loc(progInputs, "uPrevRight"), pc[6], pc[7], pc[8]);
        GL20.glUniform3f(loc(progInputs, "uPrevUp"), pc[9], pc[10], pc[11]);
        GL20.glUniform3f(loc(progInputs, "uEyeDelta"), c[0] - pc[0], c[1] - pc[1], c[2] - pc[2]);
        GL20.glUniform1f(loc(progInputs, "uNear"), NEAR);
        image(0, geomTex[cur], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(1, depthTex, GL15.GL_WRITE_ONLY, GL30.GL_R32F);
        image(2, motionTex, GL15.GL_WRITE_ONLY, GL30.GL_RG16F);
        GL43.glDispatchCompute(gx, gy, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    /** Ray Reconstruction denoises and upscales; the result is tone mapped into rrOut. False if it refused. */
    private boolean rayReconstruct(float[] c, float tan, float aspect, int tw, int th, int w, int h, int gx, int gy, boolean reset) {
        Settings st = settings;
        GL20.glUseProgram(progRrPrep);
        camera(progRrPrep, c, tan, aspect, tw, th);
        GL20.glUniform2f(loc(progRrPrep, "uJitter"), jitX, jitY);
        GL20.glUniform1i(loc(progRrPrep, "uLook"), st.look);
        image(0, lightTex, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(1, albedoTex, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
        image(2, geomTex[cur], GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        image(3, rrHdr, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(4, rrDiffuse, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(5, rrNormal, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(6, rrSpecular, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        image(7, hazeTex, GL15.GL_READ_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(gx, gy, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        for (int u = 0; u < 8; u++) GL42.glBindImageTexture(u, 0, 0, false, 0, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
        int t = VkBridge.dlssRR(rrHdr, depthTex, motionTex, rrDiffuse, rrSpecular, rrNormal, tw, th, w, h, dlssMode(), nvCamera(c, tan), reset);
        if (t == 0) return false;
        if (rrOut == 0 || rrOutW != w || rrOutH != h) {
            if (rrOut != 0) GL11.glDeleteTextures(rrOut);
            rrOut = texture(w, h, GL11.GL_RGBA8, true);
            rrOutW = w; rrOutH = h;
        }
        boolean doBloom = st.isCinematic() && progBloom != 0;
        if (doBloom) computeBloom(t, 0, true, st.look, w, h, 0.5f, st.brightness);
        GL20.glUseProgram(progTonemap);
        GL20.glUniform2i(loc(progTonemap, "uRes"), w, h);
        GL20.glUniform1f(loc(progTonemap, "uExposure"), 0.5f);
        GL20.glUniform1f(loc(progTonemap, "uBrightness"), st.brightness);
        GL20.glUniform1i(loc(progTonemap, "uCinematic"), doBloom ? 1 : 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        if (doBloom) { GL13.glActiveTexture(GL13.GL_TEXTURE1); GL11.glBindTexture(GL11.GL_TEXTURE_2D, bloomA); }
        image(0, rrOut, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
        GL43.glDispatchCompute((w + 7) / 8, (h + 7) / 8, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        if (doBloom) { GL13.glActiveTexture(GL13.GL_TEXTURE1); GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0); }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return true;
    }

    /** Quarter-res separable HDR bloom for Cinematic mode (downsample + H blur + V blur -> bloomA). */
    private void computeBloom(int srcTex, int albTex, boolean fromHdr, int look, int srcW, int srcH, float exposure, float brightness) {
        int bw = Math.max(8, srcW / 4), bh = Math.max(8, srcH / 4);
        if (bw != bloomW || bh != bloomH || bloomA == 0) {
            if (bloomA != 0) { GL11.glDeleteTextures(bloomA); GL11.glDeleteTextures(bloomB); }
            bloomA = texture(bw, bh, GL30.GL_RGBA16F, true);
            bloomB = texture(bw, bh, GL30.GL_RGBA16F, true);
            bloomW = bw; bloomH = bh;
        }
        int bx = (bw + 7) / 8, by = (bh + 7) / 8;
        GL20.glUseProgram(progBloom);
        GL20.glUniform2i(loc(progBloom, "uDstSize"), bw, bh);
        GL20.glUniform1i(loc(progBloom, "uFromHdr"), fromHdr ? 1 : 0);
        GL20.glUniform1i(loc(progBloom, "uLook"), look);
        GL20.glUniform1f(loc(progBloom, "uExposure"), exposure);
        GL20.glUniform1f(loc(progBloom, "uBrightness"), brightness);
        // Pass 0: downsample + soft-knee bright pass
        GL20.glUniform1i(loc(progBloom, "uMode"), 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, srcTex);
        if (!fromHdr) { GL13.glActiveTexture(GL13.GL_TEXTURE1); GL11.glBindTexture(GL11.GL_TEXTURE_2D, albTex); }
        image(0, bloomA, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(bx, by, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        // Pass 1: horizontal blur
        GL20.glUniform1i(loc(progBloom, "uMode"), 1);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, bloomA);
        image(0, bloomB, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(bx, by, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        // Pass 2: vertical blur
        GL20.glUniform1i(loc(progBloom, "uMode"), 2);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, bloomB);
        image(0, bloomA, GL15.GL_WRITE_ONLY, GL30.GL_RGBA16F);
        GL43.glDispatchCompute(bx, by, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        if (!fromHdr) { GL13.glActiveTexture(GL13.GL_TEXTURE1); GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0); }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    private static void camera(int p, float[] c, float tan, float aspect, int w, int h) {
        GL20.glUniform3f(loc(p, "uCam"), c[0], c[1], c[2]);
        GL20.glUniform3f(loc(p, "uFwd"), c[3], c[4], c[5]);
        GL20.glUniform3f(loc(p, "uRight"), c[6], c[7], c[8]);
        GL20.glUniform3f(loc(p, "uUp"), c[9], c[10], c[11]);
        GL20.glUniform1f(loc(p, "uTan"), tan);
        GL20.glUniform1f(loc(p, "uAspect"), aspect);
        GL20.glUniform2i(loc(p, "uRes"), w, h);
    }

    private static void image(int unit, int tex, int access, int format) { GL42.glBindImageTexture(unit, tex, 0, false, 0, access, format); }
    private static void barrier() { GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT); }

    /**
     * Photo mode (F6, with photo.enabled): hold still, the picture adds up photo.samples samples per pixel, then it goes
     * to screenshots/ as a PNG. With photo.aperture above 0, depth of field focused on what the crosshair points at.
     */
    void startPhoto() {
        startPhoto(null, null);
        Hooks.say("Photo mode: hold still...");
    }

    /** A photo of the view now, into this file (null: screenshots/<date>), then the callback (the time-lapse's next frame). */
    void startPhoto(File target, Runnable then) {
        photo = true;
        photoTarget = target;
        photoThen = then;
        photoSaved = null;
        float[] c = prevCam;
        prevCam = null; // a new view: not "the view moved"
        if (c != null && g.thirdPerson()) focus = focusFromCam(c);
        else { float[] v = g.view(1f); if (v != null) focus = focusFrom(v); }
        resetHistory();
    }

    private float focusFromCam(float[] c) {
        byte[] b = g.blocks();
        int nx = g.sizeX(), ny = g.sizeY(), nz = g.sizeZ();
        if (b == null || nx <= 0) return 16f;
        for (double t = 0.05; t < 600; t += 0.05) {
            int x = (int) Math.floor(c[0] + c[3] * t), y = (int) Math.floor(c[1] + c[4] * t), z = (int) Math.floor(c[2] + c[5] * t);
            if (x < 0 || y < 0 || z < 0 || x >= nx || y >= ny || z >= nz) { if (y < 0) return (float) t; continue; }
            if (b[(y * nz + z) * nx + x] != 0) return (float) Math.max(0.3, t);
        }
        return 600f;
    }

    /** Distance to the first block (water counts) along the view from the eye, up to 600 blocks. */
    private float focusFrom(float[] v) {
        byte[] b = g.blocks();
        int nx = g.sizeX(), ny = g.sizeY(), nz = g.sizeZ();
        if (b == null || nx <= 0) return 16f;
        double yaw = Math.toRadians(v[3]), pitch = Math.toRadians(v[4]);
        double dx = Math.sin(yaw) * Math.cos(pitch), dy = -Math.sin(pitch), dz = -Math.cos(yaw) * Math.cos(pitch);
        for (double t = 0.05; t < 600; t += 0.05) {
            int x = (int) Math.floor(v[0] + dx * t), y = (int) Math.floor(v[1] + dy * t), z = (int) Math.floor(v[2] + dz * t);
            if (x < 0 || y < 0 || z < 0 || x >= nx || y >= ny || z >= nz) { if (y < 0) return (float) t; continue; }
            if (b[(y * nz + z) * nx + x] != 0) return (float) Math.max(0.3, t);
        }
        return 600f;
    }

    private void savePhoto(int w, int h) {
        photo = false;
        try {
            ByteBuffer b = BufferUtils.createByteBuffer(w * h * 4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, outTex);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int i = ((h - 1 - y) * w + x) * 4;
                    img.setRGB(x, y, (b.get(i) & 255) << 16 | (b.get(i + 1) & 255) << 8 | (b.get(i + 2) & 255));
                }
            File f = photoTarget;
            if (f == null) {
                File dir = new File("screenshots");
                String stamp = new SimpleDateFormat("yyyy-MM-dd_HH.mm.ss").format(new Date());
                f = new File(dir, "classicpt_" + stamp + ".png");
                for (int i = 2; f.exists(); i++) f = new File(dir, "classicpt_" + stamp + "_" + i + ".png");
            }
            f.getParentFile().mkdirs();
            ImageIO.write(img, "png", f);
            photoSaved = f.getPath();
            if (photoTarget == null) Hooks.say("Photo saved: " + f.getName());
        } catch (Exception e) {
            Hooks.say("Photo failed: " + e.getMessage());
        }
        Runnable then = photoThen;
        photoTarget = null; photoThen = null;
        if (then != null) then.run();
    }

    /** The traced picture over the whole window (scaled up if the render scale is under 1), the game's GL state kept. */
    private void draw(int tex, int w, int h) {
        java.nio.FloatBuffer pm = org.lwjgl.BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, pm); // the game's camera, for the depth the picture writes
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, 1, 0, 1, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        if (underGame) { GL11.glEnable(GL11.GL_DEPTH_TEST); GL11.glDepthFunc(GL11.GL_ALWAYS); GL11.glDepthMask(true); GL11.glColorMask(true, true, true, true); }
        else GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        if (progDraw != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, geomTex[cur]);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL20.glUseProgram(progDraw);
            GL20.glUniform1i(loc(progDraw, "uColor"), 0);
            GL20.glUniform1i(loc(progDraw, "uGeom"), 1);
            GL20.glUniform1i(loc(progDraw, "uDepth"), underGame ? 1 : 0);
            GL20.glUniform1f(loc(progDraw, "uTan"), lastTan);
            GL20.glUniform1f(loc(progDraw, "uAspect"), lastAspect);
            GL20.glUniform1f(loc(progDraw, "uA"), pm.get(10));
            GL20.glUniform1f(loc(progDraw, "uB"), pm.get(14));
        }
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0); GL11.glVertex2f(0, 0);
        GL11.glTexCoord2f(1, 0); GL11.glVertex2f(1, 0);
        GL11.glTexCoord2f(1, 1); GL11.glVertex2f(1, 1);
        GL11.glTexCoord2f(0, 1); GL11.glVertex2f(0, 1);
        GL11.glEnd();
        GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopAttrib();
    }

    void resetHistory() { history = 0; historyValid = false; }
    String renderSize() { return outW + " x " + outH + " to " + g.width() + " x " + g.height(); }
    int history() { return history; }

    private static int loc(int p, String n) { return GL20.glGetUniformLocation(p, n); }
    private static float lin(int c) { return (float) Math.pow((c & 255) / 255.0, 2.2); }
    private static float[] norm(float x, float y, float z) { float l = (float) Math.sqrt(x * x + y * y + z * z); return new float[]{x / l, y / l, z / l}; }
}
