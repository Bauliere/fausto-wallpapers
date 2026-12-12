"""Build a Fausto Android wallpaper with JDK 17 and Android SDK Build Tools 35."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--tools", type=Path, required=True, help="SDK build-tools directory")
    parser.add_argument("--android-jar", type=Path, required=True)
    parser.add_argument("--keystore", type=Path, required=True)
    parser.add_argument("--alias", default="crt")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("app", choices=["syzygy", "jr-tray", "diarios"])
    args = parser.parse_args()
    if not os.environ.get("TRAMA_SIGN_PASS"):
        parser.error("Set TRAMA_SIGN_PASS to the keystore password")
    src = Path(__file__).resolve().parent / "android" / args.app
    tools = args.tools.resolve()
    android_jar = args.android_jar.resolve()
    suffix = ".exe" if os.name == "nt" else ""
    output = args.out.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="trama-build-") as tmp:
        work = Path(tmp)
        for name in ("gen", "classes", "dex"):
            (work / name).mkdir()

        def run(*cmd):
            subprocess.run([str(arg) for arg in cmd], cwd=work, check=True)

        aapt = tools / ("aapt2" + suffix)
        align = tools / ("zipalign" + suffix)
        signer = tools / "lib/apksigner.jar"
        run(aapt, "compile", "--dir", src / "res", "-o", "res.zip")
        run(aapt, "link", "-I", android_jar, "--manifest", src / "AndroidManifest.xml",
            "-A", src / "assets", "--java", "gen", "-o", "app.apk", "res.zip")
        run("javac", "--release", "11", "-encoding", "UTF-8", "-classpath", android_jar,
            "-d", "classes", *(work / "gen").rglob("*.java"), *(src / "src").rglob("*.java"))
        run("jar", "cf", "classes.jar", "-C", "classes", ".")
        run("java", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "33" if args.app == "diarios" else "30",
            "--lib", android_jar, "--output", "dex", "classes.jar")
        with ZipFile(work / "app.apk", "a") as apk:
            apk.write(work / "dex/classes.dex", "classes.dex", ZIP_DEFLATED)
        run(align, "-f", "4", "app.apk", "aligned.apk")
        run("java", "-jar", signer, "sign", "--ks", args.keystore.resolve(),
            "--ks-key-alias", args.alias, "--ks-pass", "env:TRAMA_SIGN_PASS",
            "--v4-signing-enabled", "false", "--out", "signed.apk", "aligned.apk")
        run("java", "-jar", signer, "verify", "--verbose", "signed.apk")
        run(align, "-c", "4", "signed.apk")
        shutil.copyfile(work / "signed.apk", output)


if __name__ == "__main__":
    main()
