#!/usr/bin/env python3
"""
Pack 4 builder: packages Indev 20100223 "Island Survival" as an importable MultiMC instance zip
from the working in-20100223 MultiMC instance with Classic PT installed.

Usage:
  python tools/build-indev-pack.py --instance "<path-to-in-20100223>" --out "<output-dir>"
"""
import argparse
import os
import shutil
import tempfile
import zipfile
from pathlib import Path

SKIP_DIRS = {
    "saves", "logs", "screenshots", "crash-reports", "inventorycontrols-test",
    "classicpt-test", "classicbots-test", "classicbots-voice", "betapt-nvidia",
}
SKIP_SUFFIXES = (".disabled", ".bak", ".before-classicpt", ".log", ".lck", ".mclevel")


def copy_clean(src: Path, dst: Path):
    for root, dirs, files in os.walk(src):
        rel = Path(root).relative_to(src)
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        target_dir = dst / rel
        target_dir.mkdir(parents=True, exist_ok=True)
        for f in files:
            if any(f.endswith(s) for s in SKIP_SUFFIXES) or ".before-" in f:
                continue
            shutil.copy2(Path(root) / f, target_dir / f)


def main():
    ap = argparse.ArgumentParser(description="Build Pack 4: Indev Island Survival MultiMC instance zip")
    ap.add_argument("--instance", required=True, help="Source Indev 20100223 MultiMC instance folder")
    ap.add_argument("--out", required=True, help="Output directory")
    ap.add_argument("--scenario", default="castaway", help="Default starting scenario (castaway, paradise, sky, woods, hell, flat)")
    args = ap.parse_args()

    src = Path(args.instance).resolve()
    if not (src / "mmc-pack.json").is_file():
        raise SystemExit(f"Source MultiMC instance missing mmc-pack.json: {src}")

    out_dir = Path(args.out).resolve() / "indevpt-island-survival"
    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / "indevpt-island-survival-client-multimc.zip"

    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "IndevPT-IslandSurvival"
        copy_clean(src, stage)

        cfg = stage / "instance.cfg"
        if cfg.is_file():
            lines = cfg.read_text(encoding="utf-8", errors="ignore").splitlines()
            out_lines = [l for l in lines if not l.startswith("name=")]
            out_lines.append("name=Indev 20100223 Island Survival (Path Traced)")
            cfg.write_text("\n".join(out_lines) + "\n", encoding="utf-8")

        mc_dir = stage / ".minecraft"
        cfg_dir = mc_dir / "config"
        cfg_dir.mkdir(parents=True, exist_ok=True)

        # Island survival scenario & auto-towns ON
        (cfg_dir / "indev-island.properties").write_text(
            "# Pack 4: Indev Island Survival (use /scenario <id> and /goals or K in-game)\n"
            "enabled=true\n"
            f"scenario={args.scenario}\n"
            "autoTowns=true\n",
            encoding="utf-8",
        )

        # Settler bots & towns ON by default
        (cfg_dir / "classicbots.properties").write_text(
            "# Indev Island Survival settler bots\n"
            "enabled=true\n"
            "autoSpawn=3\n"
            "towns=true\n",
            encoding="utf-8",
        )

        # Clean Indev Faithful path tracer defaults (F4 / F12 still open)
        (mc_dir / "classicpt.properties").write_text(
            "# Indev Island Survival tracer defaults (press F4 or F12 anytime to switch styles)\n"
            "enabled=true\n"
            "look=1\n"
            "denoiser=2\n"
            "bounces=2\n"
            "waves=true\n"
            "clouds=true\n"
            "farTerrain=true\n",
            encoding="utf-8",
        )

        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
            for root, _, files in os.walk(stage):
                for f in files:
                    fp = Path(root) / f
                    zf.write(fp, fp.relative_to(stage.parent))

    print(f"[build-indev-pack] Built IndevPT-IslandSurvival:\n  Client zip: {zip_path} ({zip_path.stat().st_size:,} bytes)")


if __name__ == "__main__":
    main()
