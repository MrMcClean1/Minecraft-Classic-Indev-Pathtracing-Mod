package com.mrmcclean.classicpt;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

/**
 * The tracer's settings, kept in .minecraft/classicpt.properties. The names, choices and keys follow the Tekkit, Beta
 * and Alpha path tracers' betapt-settings.properties (keep them in step; the table in HANDOFF.md lists each option by
 * version): F7 on/off, F4 preset (Fast, Standard, Fancy), F9 denoiser (OFF, Standard, Advanced), F10 look (Beta,
 * Traced, Realistic), F6 photo mode (when photo.enabled), Home the view (path traced, colours, normals, light),
 * Page Down a time-lapse keyframe and Page Up records it (when timelapse.enabled).
 * The settings screen (F12, SettingsUi) sets all of it; the file also holds what has no key: bounces, render scale,
 * brightness, sharpening, reflections, cloud shadows, fog and trace distance, the effects, photo and time-lapse.
 * NVIDIA RTX (as the other tracers' Effects > NVIDIA RTX, all off by default, an RTX card and the DLLs in
 * .minecraft/betapt-nvidia needed): upscaler=dlss (its mode from renderScale), rayReconstruction, frameGeneration,
 * lowLatency 0 off / 1 on / 2 NVIDIA Reflex.
 * Older files' own names (denoiser 0-2, look 0-2, heldLight, wavingPlants, waterWaves) still load.
 */
final class Settings {
    static final String[] PRESETS = {"Fast", "Standard", "Fancy"};
    static final String[] STYLES = {"Off", "Classic", "Faithful", "Realistic", "Cinematic"};
    static final String[] DENOISERS = {"OFF", "Standard", "Advanced"};
    static final String[] LOOKS = {"Classic", "Traced", "Realistic", "Cinematic"};
    static final String[] VIEWS = {"Path traced", "Colours", "Normals", "Light"};

    static String styleName(int idx, boolean indev) {
        if (idx < 0 || idx >= STYLES.length) return "Custom";
        return idx == 1 ? (indev ? "Indev" : "Classic") : STYLES[idx];
    }

    static String lookName(int idx, boolean indev) {
        if (idx < 0 || idx >= LOOKS.length) return "Custom";
        return idx == 0 ? (indev ? "Indev" : "Classic") : LOOKS[idx];
    }

    static String styleList(int active, boolean indev) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < STYLES.length; i++) {
            if (i > 0) sb.append(" | ");
            String n = styleName(i, indev);
            sb.append(i == active ? "*" + n + "*" : n);
        }
        return sb.toString();
    }

    static int styleByName(String word) {
        if (word == null) return -1;
        String w = word.trim().toLowerCase();
        if (w.equals("off") || w.equals("0")) return 0;
        if (w.equals("classic") || w.equals("indev") || w.equals("beta") || w.equals("vanilla") || w.equals("1")) return 1;
        if (w.equals("faithful") || w.equals("default") || w.equals("2")) return 2;
        if (w.equals("realistic") || w.equals("3")) return 3;
        if (w.equals("cinematic") || w.equals("4")) return 4;
        return -1;
    }
    static final int UPSCALER_BASIC = 0, UPSCALER_DLSS = 1, UPSCALER_FSR = 2;
    static final int REFLECT_OFF = 0, REFLECT_WATER = 1, REFLECT_ALL = 2;
    static final String[] REFLECTIONS = {"OFF", "Water", "All"};
    // trace.comp, the same bits as Alpha/Beta (pt_base.glsl) where they have them
    static final int FX_WET = 1, FX_HAZE = 2, FX_SPARKLE = 4, FX_GODRAYS = 8, FX_WAVING = 16, FX_WAVES = 32, FX_CLOUDS = 64, FX_FASTLEAVES = 128, FX_CINEMATIC = 256, FX_FAR = 512;

    int preset = 1, denoiser = 2, look = 1, view = 0;
    int bounces = 2, samples = 2;
    float renderScale = 1f, brightness = 1f, cloudShadows = 0.55f, fogDistance = 0f;
    /** Auto render scale (on by default, as Beta PT's Auto): the render scale is the most it uses; it goes lower to hold 60 fps. */
    boolean autoScale = true;
    int reflections = REFLECT_WATER;
    boolean waving = false, waves = true, clouds = true, heldLight = true;
    boolean wetSurfaces = true, rainHaze = false, darkNights = false;
    int upscaler = UPSCALER_BASIC, lowLatency = 0;
    boolean rayReconstruction = false, frameGeneration = false;
    /** Sharpening after the picture is made (AMD RCAS, as the other tracers): 0 = off (the default here). */
    float sharpen = 0f;
    /** How far camera rays look, in blocks: 0 = as far as the level goes (Auto). */
    int traceDistance = 0;
    // photo mode (F6) and the time-lapse recorder, off by default as everywhere
    boolean photoEnabled = false;
    int photoSamples = 256;
    float photoAperture = 0f; // lens radius in blocks, 0 = no depth of field
    static final float MAX_APERTURE = 0.5f;
    boolean timelapseEnabled = false, timelapseVideo = true;
    int timelapseFrames = 120, timelapseFps = 30;
    /** On when the game starts (`enabled`; on by default, as in the other versions: MrMcClean, 2026-11-22). */
    boolean startOn = true;
    /** Optional effects: sun shafts, snow/ore sparkle, solid (Fast) leaves, cinematic shaders, distant horizon terrain (on by default). */
    boolean godRays = false, snowSparkle = false, fastLeaves = false, cinematic = false, farTerrain = true;
    /** Inventory Tweaks QoL (shift-click crafting/chests, drag spread, double-click gather, R/middle-click sort; on by default). */
    boolean invTweaks = true;

    boolean isCinematic() { return cinematic || look == 3; }

    int effects() {
        return (wetSurfaces ? FX_WET : 0) | (rainHaze ? FX_HAZE : 0) | (waving ? FX_WAVING : 0) | (waves ? FX_WAVES : 0)
                | (clouds ? FX_CLOUDS : 0) | (godRays ? FX_GODRAYS : 0) | (snowSparkle ? FX_SPARKLE : 0)
                | (fastLeaves ? FX_FASTLEAVES : 0) | (isCinematic() ? FX_CINEMATIC : 0) | (farTerrain ? FX_FAR : 0);
    }

    /** The presets set samples, bounces and render scale, as in the other tracers. */
    void applyPreset(int p) {
        preset = p;
        if (p == 0) { samples = 1; bounces = 1; renderScale = 0.5f; }
        else if (p == 1) { samples = 2; bounces = 2; renderScale = 1f; }
        else { samples = 4; bounces = 3; renderScale = 1f; }
    }

    /** Style preset (F4, matching Alpha/Beta/Tekkit): 0 Off, 1 Beta, 2 Faithful, 3 Realistic, 4 Cinematic, -1 Custom. */
    int stylePreset(boolean enabled) {
        if (!enabled) return 0;
        if (look == 0 && denoiser == 1 && bounces == 1 && reflections == REFLECT_OFF && !heldLight && !cinematic
                && cloudShadows <= 0.01f && !wetSurfaces && !rainHaze && !snowSparkle && !godRays && !waving && !waves && !darkNights) return 1;
        if (look == 1 && denoiser == 2 && bounces == 2 && reflections == REFLECT_WATER && heldLight && !cinematic
                && Math.abs(cloudShadows - 0.55f) < 0.02f && wetSurfaces && !rainHaze && !snowSparkle && !godRays && !waving && waves && !darkNights) return 2;
        if (look == 2 && denoiser == 2 && bounces == 2 && reflections == REFLECT_ALL && heldLight && !cinematic
                && Math.abs(cloudShadows - 0.85f) < 0.02f && wetSurfaces && rainHaze && snowSparkle && godRays && waving && waves && darkNights) return 3;
        if (look == 3 && denoiser == 2 && bounces == 2 && reflections == REFLECT_ALL && heldLight && cinematic
                && Math.abs(cloudShadows - 0.75f) < 0.02f && wetSurfaces && rainHaze && !snowSparkle && godRays && waving && waves && !darkNights) return 4;
        return -1;
    }

    void applyStyle(int style) {
        if (style == 0) { Hooks.enabled = false; return; }
        Hooks.enabled = true;
        if (style == 1) {
            look = 0; denoiser = 1; bounces = 1; reflections = REFLECT_OFF; heldLight = false; cloudShadows = 0f;
            wetSurfaces = false; rainHaze = false; snowSparkle = false; godRays = false; waving = false; waves = false; cinematic = false; darkNights = false;
        } else if (style == 2) {
            look = 1; denoiser = 2; bounces = 2; reflections = REFLECT_WATER; heldLight = true; cloudShadows = 0.55f;
            wetSurfaces = true; rainHaze = false; snowSparkle = false; godRays = false; waving = false; waves = true; cinematic = false; darkNights = false;
        } else if (style == 3) {
            look = 2; denoiser = 2; bounces = 2; reflections = REFLECT_ALL; heldLight = true; cloudShadows = 0.85f;
            wetSurfaces = true; rainHaze = true; snowSparkle = true; godRays = true; waving = true; waves = true; cinematic = false; darkNights = true;
        } else {
            look = 3; denoiser = 2; bounces = 2; reflections = REFLECT_ALL; heldLight = true; cloudShadows = 0.75f;
            wetSurfaces = true; rainHaze = true; snowSparkle = false; godRays = true; waving = true; waves = true; cinematic = true; darkNights = false;
        }
    }

    private static File file() { return new File("classicpt.properties"); }

    void load() {
        Properties p = new Properties();
        try { FileInputStream in = new FileInputStream(file()); p.load(in); in.close(); } catch (Exception ignored) { return; }
        apply(p);
    }

    /** A set of saved settings (the other tracers' names, or this one's older ones); anything missing stays as it is. */
    void apply(Properties p) {
        preset = i(p, "preset", preset);
        // denoiser: the other tracers' denoise=true/false + denoiser=standard/advanced, or the older 0-2
        String dn = p.getProperty("denoiser");
        if (dn != null) {
            dn = dn.trim().toLowerCase();
            denoiser = dn.equals("standard") ? 1 : dn.equals("advanced") ? 2 : i(p, "denoiser", denoiser);
        }
        if (p.getProperty("denoise") != null && !b(p, "denoise", true)) denoiser = 0;
        else if (p.getProperty("denoise") != null && denoiser == 0) denoiser = 2;
        // look: the other tracers' look.realism 0..1 (0 Beta, 0.25 their default, 1 realistic), or the older 0-3
        if (p.getProperty("look") != null) look = Math.max(0, Math.min(LOOKS.length - 1, i(p, "look", look)));
        else if (p.getProperty("look.realism") != null) { float r = f(p, "look.realism", 0.25f); look = r < 0.125f ? 0 : r < 0.625f ? 1 : 2; }
        bounces = i(p, "bounces", bounces); samples = i(p, "samples", samples);
        if (!"auto".equalsIgnoreCase(p.getProperty("renderScale", "").trim())) renderScale = f(p, "renderScale", renderScale);
        autoScale = !"false".equalsIgnoreCase(p.getProperty("renderScale.auto", "true").trim()); // renderScale.auto=false: a fixed scale
        brightness = f(p, "brightness", brightness);
        cloudShadows = f(p, "cloudShadows", cloudShadows); fogDistance = f(p, "fogDistance", fogDistance);
        String rf = p.getProperty("reflections");
        if (rf != null) {
            rf = rf.trim();
            reflections = rf.equals("2") || rf.equalsIgnoreCase("all") ? REFLECT_ALL
                    : (rf.equals("1") || rf.equalsIgnoreCase("true") || rf.equalsIgnoreCase("water") ? REFLECT_WATER : REFLECT_OFF);
        }
        waving = b(p, "fx.wavingPlants", b(p, "wavingPlants", waving));
        waves = b(p, "fx.waterWaves", b(p, "waterWaves", waves));
        wetSurfaces = b(p, "fx.wetSurfaces", wetSurfaces);
        rainHaze = b(p, "fx.rainHaze", rainHaze);
        if (p.getProperty("nights") != null) darkNights = "dark".equalsIgnoreCase(p.getProperty("nights").trim());
        clouds = b(p, "clouds", clouds);
        if (p.getProperty("heldLights") != null) heldLight = i(p, "heldLights", 2) > 0; // 0 off, 1 yours, 2 everyone's (single player: the same)
        else heldLight = b(p, "heldLight", heldLight);
        String up = String.valueOf(p.getProperty("upscaler")).trim();
        upscaler = "dlss".equalsIgnoreCase(up) ? UPSCALER_DLSS : "fsr".equalsIgnoreCase(up) ? UPSCALER_FSR : UPSCALER_BASIC;
        lowLatency = Math.max(0, Math.min(2, i(p, "lowLatency", lowLatency)));
        rayReconstruction = b(p, "rayReconstruction", rayReconstruction); frameGeneration = b(p, "frameGeneration", frameGeneration);
        sharpen = Math.max(0f, Math.min(1f, f(p, "sharpen", sharpen)));
        traceDistance = Math.max(0, Math.min(1024, i(p, "traceDistance", traceDistance)));
        photoEnabled = b(p, "photo.enabled", photoEnabled);
        photoSamples = Math.max(1, Math.min(65536, i(p, "photo.samples", photoSamples)));
        photoAperture = Math.max(0f, Math.min(MAX_APERTURE, f(p, "photo.aperture", photoAperture)));
        timelapseEnabled = b(p, "timelapse.enabled", timelapseEnabled);
        timelapseFrames = Math.max(2, Math.min(100000, i(p, "timelapse.frames", timelapseFrames)));
        timelapseFps = Math.max(1, Math.min(240, i(p, "timelapse.fps", timelapseFps)));
        timelapseVideo = b(p, "timelapse.video", timelapseVideo);
        startOn = b(p, "enabled", startOn);
        godRays = b(p, "fx.godRays", godRays);
        snowSparkle = b(p, "fx.snowSparkle", snowSparkle);
        cinematic = b(p, "fx.cinematic", cinematic);
        farTerrain = b(p, "fx.farTerrain", farTerrain);
        invTweaks = b(p, "invTweaks", invTweaks);
        syncInvTweaksFile();
        if (p.getProperty("leaves") != null) fastLeaves = "fast".equalsIgnoreCase(p.getProperty("leaves").trim());
        renderScale = Math.max(0.25f, Math.min(1f, renderScale));
        if ("off".equalsIgnoreCase(up)) renderScale = 1f; // the others' "off": native size
        bounces = Math.max(1, Math.min(4, bounces));
        samples = Math.max(1, Math.min(8, samples));
    }

    void save() {
        Properties p = new Properties();
        p.setProperty("preset", "" + preset);
        p.setProperty("denoise", "" + (denoiser != 0)); p.setProperty("denoiser", denoiser == 1 ? "standard" : "advanced");
        p.setProperty("look", "" + look);
        p.setProperty("look.realism", look == 0 ? "0.0" : look == 1 ? "0.25" : "1.0");
        p.setProperty("bounces", "" + bounces); p.setProperty("samples", "" + samples);
        p.setProperty("renderScale", "" + renderScale); p.setProperty("renderScale.auto", "" + autoScale); p.setProperty("brightness", "" + brightness); p.setProperty("sharpen", "" + sharpen);
        p.setProperty("cloudShadows", "" + cloudShadows); p.setProperty("fogDistance", "" + fogDistance); p.setProperty("traceDistance", "" + traceDistance);
        p.setProperty("reflections", "" + reflections); p.setProperty("fx.wavingPlants", "" + waving); p.setProperty("fx.waterWaves", "" + waves);
        p.setProperty("fx.wetSurfaces", "" + wetSurfaces); p.setProperty("fx.rainHaze", "" + rainHaze); p.setProperty("nights", darkNights ? "dark" : "bright");
        p.setProperty("clouds", "" + clouds); p.setProperty("heldLights", heldLight ? "2" : "0");
        p.setProperty("upscaler", upscaler == UPSCALER_DLSS ? "dlss" : upscaler == UPSCALER_FSR ? "fsr" : "basic"); p.setProperty("lowLatency", "" + lowLatency);
        p.setProperty("enabled", "" + startOn); p.setProperty("fx.godRays", "" + godRays); p.setProperty("fx.snowSparkle", "" + snowSparkle); p.setProperty("fx.cinematic", "" + cinematic); p.setProperty("fx.farTerrain", "" + farTerrain);
        p.setProperty("invTweaks", "" + invTweaks);
        syncInvTweaksFile();
        p.setProperty("leaves", fastLeaves ? "fast" : "fancy");
        p.setProperty("rayReconstruction", "" + rayReconstruction); p.setProperty("frameGeneration", "" + frameGeneration);
        p.setProperty("photo.enabled", "" + photoEnabled); p.setProperty("photo.samples", "" + photoSamples); p.setProperty("photo.aperture", "" + photoAperture);
        p.setProperty("timelapse.enabled", "" + timelapseEnabled); p.setProperty("timelapse.frames", "" + timelapseFrames);
        p.setProperty("timelapse.fps", "" + timelapseFps); p.setProperty("timelapse.video", "" + timelapseVideo);
        try {
            FileOutputStream o = new FileOutputStream(file());
            p.store(o, "Classic PT (path tracer) settings, the same names as the other path tracers'. Keys: F7 on/off, F4 preset, F9 denoiser,"
                    + " F10 look, F6 photo (photo.enabled), Home view, Page Down time-lapse keyframe, Page Up record (timelapse.enabled)."
                    + " preset 0-2 Fast/Standard/Fancy, renderScale 0.25-1, fogDistance 0 = off, traceDistance 0 = Auto, sharpen 0-1;"
                    + " photo.aperture 0-0.5 blocks (depth of field); enabled = on at start; upscaler basic/fsr/dlss (FSR 3.1, any GPU);"
                    + " fx.godRays, fx.snowSparkle, leaves fast/fancy; NVIDIA RTX: rayReconstruction, frameGeneration,"
                    + " lowLatency 0-2 (2 = Reflex)");
            o.close();
        } catch (Exception ignored) {
        }
    }

    private void syncInvTweaksFile() {
        try {
            File f = new File("config", "inventorycontrols.properties");
            Properties ip = new Properties();
            if (f.isFile()) try (FileInputStream in = new FileInputStream(f)) { ip.load(in); } catch (Exception ignored) {}
            ip.setProperty("enabled", "" + invTweaks);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(f)) { ip.store(out, "Inventory Tweaks QoL controls (synced with classicpt.properties)"); } catch (Exception ignored) {}
            // Update live Indev InvControls if loaded in the Indev classloader
            Class<?> c = Class.forName("com.mrmcclean.classicpt.bots.InvControls", false, Settings.class.getClassLoader());
            c.getField("enabled").setBoolean(null, invTweaks);
        } catch (Throwable ignored) {}
    }

    private static int i(Properties p, String k, int d) { try { return Integer.parseInt(p.getProperty(k).trim()); } catch (Exception e) { return d; } }
    private static float f(Properties p, String k, float d) { try { return Float.parseFloat(p.getProperty(k).trim()); } catch (Exception e) { return d; } }
    private static boolean b(Properties p, String k, boolean d) { String v = p.getProperty(k); return v == null ? d : Boolean.parseBoolean(v.trim()); }
}
