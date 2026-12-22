"""Collect real build/host evidence and publish a verified source bundle and patch."""

import argparse
import hashlib
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile
from build import artifact_stem


def sha(data):
    return hashlib.sha256(data).hexdigest()


base = Path(__file__).resolve().parent.parent
project = base / "StatusBarLite"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--sdk", required=True)
parser.add_argument("--dist-dir", type=Path, default=base / "dist", help="directory for finished artifacts (default: project-root dist)")
parser.add_argument("--serial", required=True)
parser.add_argument("--expect-baseline", help="optional expected SHA-256 of the surrounding README.md")
parser.add_argument("--inspect-existing", metavar="SHA256", help="check the exact installed candidate instead of rebuilding")
args = parser.parse_args()
dist = args.dist_dir.resolve()
if dist == project or project in dist.parents:
    parser.error("--dist-dir must be outside the StatusBarLite source tree")
dist.mkdir(parents=True, exist_ok=True)
stem = artifact_stem()
record = dist / f"{stem}-verification.txt"
files = sorted(p for p in project.rglob("*")
               if p.is_file() and all(x not in {"out", "__pycache__"} for x in p.relative_to(project).parts))


def capture(report, command, cwd=base, expect=(0,)):
    print("+ " + subprocess.list2cmdline(list(map(str, command))), flush=True)
    result = subprocess.run(command, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    report.write("\nCOMMAND " + subprocess.list2cmdline(list(map(str, command))) + f"\nEXIT {result.returncode}\n")
    report.write(result.stdout.decode("utf-8", errors="backslashreplace"))
    report.flush()
    if result.returncode not in expect:
        raise SystemExit(result.returncode)
    return result


with record.open("w", encoding="utf-8", newline="\n") as report:
    report.write("StatusBar Lite — candidate verification, not a phone functional test\n")
    baseline = base / "README.md"
    before = sha(baseline.read_bytes()) if baseline.exists() else None
    if args.expect_baseline is not None and before != args.expect_baseline.lower():
        raise SystemExit("Requested baseline fingerprint does not match")
    apk = dist / f"{stem}.apk"
    if args.inspect_existing:
        if sha(apk.read_bytes()) != args.inspect_existing.lower():
            raise SystemExit("Existing APK does not match the requested digest")
        sdk_tools = Path(args.sdk) / "build-tools" / "37.0.0"
        capture(report, ["java", "-jar", str(sdk_tools / "lib/apksigner.jar"), "verify", "--verbose", "--print-certs", str(apk)])
        with zipfile.ZipFile(apk) as existing:
            if existing.testzip() is not None or existing.read("META-INF/xposed/scope.list").decode().split() != ["com.android.systemui"]:
                raise SystemExit("Existing APK contents did not pass the check")
        report.write("Exact candidate inspected without rebuilding. JVM test suite is not rerun in inspect-existing mode.\n")
    else:
        capture(report, [sys.executable, str(project / "build.py"), "--sdk", args.sdk, "--dist-dir", str(dist)])
    capture(report, [sys.executable, str(project / "probe_host.py"), args.serial])
    capture(report, ["powershell.exe", "-NoProfile", "-File", str(project / "rollback.ps1"), "-Serial", args.serial])
    report.write("Rollback check above was read-only. No module installation, restart, or UI test ran.\n")
    chunks = []
    source_manifest = []
    for path in files:
        name = path.relative_to(base).as_posix()
        source_manifest.append(f"{sha(path.read_bytes())}  {name}")
        diff = subprocess.run(
            ["git", "-c", "core.autocrlf=false", "diff", "--no-index", "--binary", "--no-textconv",
             "--", "/dev/null", name],
            cwd=base, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        )
        if diff.returncode != 1 or not diff.stdout.startswith(b"diff --git "):
            raise RuntimeError(f"Cannot generate source patch for {name}: {diff.stderr!r}")
        chunks.append(diff.stdout)
    patch = dist / f"{stem}.patch"
    patch.write_bytes(b"".join(chunks))
    with tempfile.TemporaryDirectory(prefix="statusbar-patch-") as check:
        capture(report, ["git", "apply", "--check", str(patch)], cwd=check)
        capture(report, ["git", "apply", str(patch)], cwd=check)
        for original in files:
            restored = Path(check) / original.relative_to(base)
            if restored.read_bytes() != original.read_bytes():
                raise RuntimeError(f"Source patch round trip changed {original}")
    archive = dist / f"{stem}-source.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as source:
        for path in files:
            source.write(path, path.relative_to(base).as_posix())
    with zipfile.ZipFile(archive) as source:
        assert source.testzip() is None
        assert set(source.namelist()) == {p.relative_to(base).as_posix() for p in files}
        for path in files:
            assert source.read(path.relative_to(base).as_posix()) == path.read_bytes()
    after = sha(baseline.read_bytes()) if baseline.exists() else None
    if before != after:
        raise SystemExit("Surrounding README.md changed during verification")
    report.write(f"Surrounding README.md fingerprint unchanged: {after}\n")
    report.write("\nCandidate SHA-256 " + sha(apk.read_bytes()) + "\n")
    report.write("Patch SHA-256 " + sha(patch.read_bytes()) + "\n")
    report.write("Source ZIP SHA-256 " + sha(archive.read_bytes()) + "\n")
    source_inventory = ("\n".join(source_manifest) + "\n").encode("utf-8")
    report.write("Source snapshot SHA-256 " + sha(source_inventory) + "\n")
    report.write("Source inputs:\n" + source_inventory.decode("utf-8"))

print(record)
