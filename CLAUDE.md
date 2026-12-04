# CLAUDE.md (Classic 0.30 & Indev 20100223 Path Tracer)

## Irreducible Rules
- Never `git push` without explicit owner approval; give push commands instead.
- Ask before downloading external files (name, source, size).
- Game tests run muted in background; kill only own test PIDs, never all `javaw`.
- Keep all code Java 8 compatible (`javac --release 8`). Do not add other Classic/Indev/Infdev versions without owner approval.
- Keep `trace.comp` light/Fresnel/wave constants and `vk/` NVIDIA classes synced with sibling tracers (`betapt`, `alphapt`, `tekkitsmp-pt`).
- Frame Generation requires a focused window (background tests check Reflex + FG init only).

## Build & Checks
- Build: `.\build.ps1` (no Gradle; `javac --release 8`).
- Install: `.\install.ps1 c0.30-s-1858` and `.\install.ps1 in-20100223`.
- Pack 4 builder: `python tools/build-indev-pack.py`.
- Lint & shader parity: `python ..\modpack-repo\tools\repo_lint.py`
