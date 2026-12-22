"""Build and verify StatusBar Lite using JDK 17+ and Android SDK Build Tools."""

import argparse
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parent
OUT = ROOT / "out"
DIST = ROOT.parent / "dist"
VERSIONS = {"api": "102.0.0", "service": "102.0.0", "interface": "102.0.0"}
DIGESTS = {
    "api": "423484a6e1807e7a423c4b88fcd8176d104318259d91791877fed88fe91479d0",
    "service": "a665e4af4638924047f5d5cb610553e15bc2c0ea2ce64a27afb6dee257ff014c",
    "interface": "4e0b76d6050be1d3dc0d35525180ad7d9b60a47fd8d8fe1d18c2bdc840be9ddb",
}
REPO = "https://maven-central.storage-download.googleapis.com/maven2/io/github/libxposed"


def artifact_stem():
    manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
    version = manifest.attrib["{http://schemas.android.com/apk/res/android}versionName"]
    parts = version.split(".")
    if len(parts) != 3 or not all(part.isascii() and part.isdigit() for part in parts):
        raise ValueError("versionName must be a three-part version")
    return f"StatusBarLite-{version}"


def run(*args):
    args = list(map(str, args))
    print(subprocess.list2cmdline(args), flush=True)
    subprocess.run(args, check=True)


def download(name, target):
    version = VERSIONS[name]
    url = f"{REPO}/{name}/{version}/{name}-{version}.aar"
    with urllib.request.urlopen(url, timeout=30) as response:
        data = response.read(2_000_001)
    if len(data) > 2_000_000:
        raise RuntimeError(f"unexpected AAR size: {name}")
    digest = hashlib.sha256(data).hexdigest()
    if digest != DIGESTS[name]:
        raise RuntimeError(f"unexpected AAR SHA-256: {name}")
    print(f"{name}:{version} SHA-256 {digest}", flush=True)
    with zipfile.ZipFile(io.BytesIO(data)) as library:
        target.write_bytes(library.read("classes.jar"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"))
    parser.add_argument("--dist-dir", type=Path, default=DIST, help="directory for finished artifacts (default: project-root dist)")
    parser.add_argument("--platform", default="android-37.0")
    parser.add_argument("--build-tools", default="37.0.0")
    args = parser.parse_args()
    if not args.sdk:
        parser.error("set ANDROID_HOME or supply --sdk")
    sdk = Path(args.sdk)
    android = sdk / "platforms" / args.platform / "android.jar"
    tools = sdk / "build-tools" / args.build_tools
    ext = ".exe" if os.name == "nt" else ""
    d8 = tools / "lib" / "d8.jar"
    signing = tools / "lib" / "apksigner.jar"
    OUT.mkdir(exist_ok=True)
    dist = args.dist_dir.resolve()
    dist.mkdir(parents=True, exist_ok=True)
    keystore = OUT / "local-test.p12"
    with tempfile.TemporaryDirectory(prefix="statusbar-lite-") as directory:
        work = Path(directory)
        libs = {name: work / f"{name}.jar" for name in VERSIONS}
        for name, jar in libs.items():
            download(name, jar)
        classes = work / "classes"
        classes.mkdir()
        all_src = sorted((ROOT / "src").rglob("*.java"))
        classpath = os.pathsep.join(map(str, [android, *libs.values()]))
        run("javac", "-encoding", "UTF-8", "--release", "17", "-classpath", classpath, "-d", classes, *all_src)
        tests = sorted((ROOT / "tests").rglob("*.java"))
        if tests:
            test_classes = work / "tests"
            test_classes.mkdir()
            run("javac", "--release", "17", "-classpath", classes, "-d", test_classes, *tests)
            for test in tests:
                name = ".".join(test.relative_to(ROOT / "tests").with_suffix("").parts)
                run("java", "-classpath", os.pathsep.join(map(str, [classes, test_classes])), name)
        code = work / "application.jar"
        run("jar", "cf", code, "-C", classes, ".")
        dex = work / "dex.zip"
        run("java", "-cp", d8, "com.android.tools.r8.D8", "--min-api", "36", "--lib", android,
            "--classpath", libs["api"], "--output", dex, code, libs["service"], libs["interface"])
        resources = work / "resources.zip"
        aapt = tools / f"aapt2{ext}"
        run(aapt, "compile", "--dir", ROOT / "res", "-o", resources)
        base = work / "base.apk"
        run(aapt, "link", "-I", android, "--manifest", ROOT / "AndroidManifest.xml", "-o", base, resources)
        with zipfile.ZipFile(base, "a") as package, zipfile.ZipFile(dex) as program:
            for name in program.namelist():
                if name.endswith(".dex"):
                    package.writestr(name, program.read(name))
            for source in sorted((ROOT / "packaging").rglob("*")):
                if source.is_file():
                    package.write(source, source.relative_to(ROOT / "packaging").as_posix())
        aligned = work / "aligned.apk"
        run(tools / f"zipalign{ext}", "-f", "4", base, aligned)
        if not keystore.exists():
            run("keytool", "-genkeypair", "-storetype", "PKCS12", "-keystore", keystore,
                "-storepass", "android", "-alias", "local-test", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "3650", "-dname", "CN=StatusBar Lite Local Test")
        candidate = work / f"{artifact_stem()}.apk"
        run("java", "-jar", signing, "sign", "--ks", keystore, "--ks-pass", "pass:android", "--out", candidate, aligned)
        run(tools / f"zipalign{ext}", "-c", "4", candidate)
        run("java", "-jar", signing, "verify", "--verbose", "--print-certs", candidate)
        run(aapt, "dump", "badging", candidate)
        with zipfile.ZipFile(candidate) as apk:
            if apk.testzip() is not None:
                raise ValueError("APK member CRC mismatch")
            if apk.read("META-INF/xposed/scope.list").decode().split() != ["com.android.systemui"]:
                raise ValueError("Unexpected Xposed scope")
            entry = apk.read("META-INF/xposed/java_init.list").decode().split()
            if entry != ["local.statusbar.lite.Entry"] or b"Llocal/statusbar/lite/Entry;" not in apk.read("classes.dex"):
                raise ValueError("Missing Xposed entry point")
        output = dist / candidate.name
        shutil.copyfile(candidate, output)
        print(f"APK: {output}\nSHA-256: {hashlib.sha256(output.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
