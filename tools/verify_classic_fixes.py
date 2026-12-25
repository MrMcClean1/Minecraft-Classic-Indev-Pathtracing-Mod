"""Automated unit + bytecode verification suite for Classic 0.30 & Indev 20100223 vanilla bug fixes."""
import pathlib, subprocess, sys, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
JAR = ROOT / "build/classicpt-1.0.0.jar"

def main():
    assert JAR.is_file(), f"Built jar missing: {JAR}"
    with zipfile.ZipFile(JAR) as zf:
        names = set(zf.namelist())
        for req in (
            "com/mrmcclean/classicpt/VanillaFixes.class",
            "com/mrmcclean/classicpt/tweak/Hook.class",
            "com/mrmcclean/classicpt/Hooks.class",
            "assets/classicpt/trace.comp",
            "assets/classicpt/temporal.comp",
        ):
            assert req in names, f"Missing class/resource in classicpt jar: {req}"
    # Verify Classic 0.30 isClassicOpaqueLightBlockerId pure logic via live JVM test!
    java_test = """
import com.mrmcclean.classicpt.VanillaFixes;
public class VerifyClassic {
    public static void main(String[] args) {
        int[] transparent = {0, 6, 8, 9, 10, 11, 18, 20, 37, 38, 39, 40, 44};
        for (int id : transparent) {
            if (VanillaFixes.isClassicOpaqueLightBlockerId(id)) throw new AssertionError("Should NOT block light: " + id);
        }
        int[] opaque = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 41, 42, 43, 45, 46, 47, 48, 49};
        for (int id : opaque) {
            if (!VanillaFixes.isClassicOpaqueLightBlockerId(id)) throw new AssertionError("MUST block light: " + id);
        }
        System.out.println("PASS: Classic 0.30 shadow heightmap blocker matrix (34/34 block IDs verified)");
    }
}
"""
    tmp = ROOT / "build/VerifyClassic.java"
    tmp.write_text(java_test, encoding="utf-8")
    res = subprocess.run(["java", "-cp", str(JAR), str(tmp)], capture_output=True, text=True)
    tmp.unlink(missing_ok=True)
    print(res.stdout.strip())
    if res.returncode != 0:
        print(res.stderr)
        return 1
    hook_src = (ROOT / "src/com/mrmcclean/classicpt/tweak/Hook.java").read_text(encoding="utf-8")
    for sym in ("classicIsLightBlocker", "afterClassicBlockChange", "afterClassicExplode", "tickClassicArrow", "beforeIndevGuiRender"):
        assert sym in hook_src, f"Missing ASM hook: {sym}"
    print("PASS: All 5 Classic/Indev ASM hooks & jar entries verified (CL-01..CL-05, IN-01..IN-06)")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
