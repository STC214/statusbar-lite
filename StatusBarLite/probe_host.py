"""Read-only check of the SystemUI signatures used by the candidate."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("serial")
parser.add_argument("--details", action="store_true", help="include selected native method bodies")
args = parser.parse_args()
adb = ["adb", "-s", args.serial]
analyzer = shutil.which("apkanalyzer.bat") or shutil.which("apkanalyzer")
if analyzer is None:
    parser.error("apkanalyzer is required on PATH")
root = Path(analyzer).resolve().parent.parent
java = Path(os.environ["JAVA_HOME"], "bin", "java.exe") if os.name == "nt" and os.environ.get("JAVA_HOME") else "java"
cases = {
    "statusbar.phone.MiuiPhoneStatusBarView": r'mStatusBarLeftContainer:|mSystemIconArea:|mFullscreenStatusBarNotificationIconArea:|mDripStatusBarNotificationIconArea:|mClock:|\.method.*(?:onFinishInflate|updateCutoutLocation|onAttachedToWindow|onConfigurationChanged)',
    "statusbar.phone.ui.IconManager": r'^\.field.*m(?:Group|Location):|^\.method.*setBlockList',
    "statusbar.views.MiuiStatusIconContainer": r'^\.method.*IgnoredSlots',
    "statusbar.pipeline.shared.ui.binder.HomeStatusBarIconBlockListBinder$bind$1$1$1": r'\.method.*emit\(|setBlockList',
    "statusbar.window.StatusBarWindowControllerImpl": r'^\.method.*(?:Height|apply)|SystemBarUtils;->getStatusBarHeight|^\.field.*(?:[Hh]eight|mContext)',
    "statusbar.views.MiuiClock": r'^\.method.*(?:Time|Clock|Attach)|^\.field.*[Ss]econd',
    "statusbar.views.NetworkSpeedView": r'^\.method.*(?:setNetworkSpeed|setBlocked|setVisibilityByController|onDarkChanged|onAttachedToWindow)|^\.field.*(?:mBlocked|mVisible|mSlot|mNetworkSpeed|[Cc]olor)',
    "statusbar.phone.ui.StatusBarIconControllerImpl": r'^\.method.*(?:setNetworkSpeedIcon|refreshIconGroup|addIconGroup|removeIconGroup)',
    "statusbar.StatusBarStateControllerImpl": r'^\.method.*setState',
    "statusbar.phone.ui.TintedIconManager$Factory": r'^\.method.*createMiuiIconManager',
    "statusbar.phone.ui.DarkIconManager": r'^\.method.*onIconAdded',
    "statusbar.phone.MiuiLightDarkIconManager": r'^\.method.*onIconAdded',
}
required = {
    "statusbar.phone.MiuiPhoneStatusBarView": ("mStatusBarLeftContainer:Landroid/view/View;", "mSystemIconArea:Landroid/view/View;",
        "mFullscreenStatusBarNotificationIconArea:Landroid/view/ViewGroup;", "mDripStatusBarNotificationIconArea:Landroid/view/ViewGroup;",
        "onAttachedToWindow()V", "onConfigurationChanged(Landroid/content/res/Configuration;)V", "updateCutoutLocation()V"),
    "statusbar.phone.ui.IconManager": ("mGroup:Landroid/view/ViewGroup;", "mLocation:Lcom/android/systemui/statusbar/phone/StatusBarLocation;", "setBlockList(Ljava/util/List;)V"),
    "statusbar.views.MiuiStatusIconContainer": ("setIgnoredSlots(Ljava/util/List;)V", "addIgnoredSlots(Ljava/util/List;)V"),
    "statusbar.pipeline.shared.ui.binder.HomeStatusBarIconBlockListBinder$bind$1$1$1": ("emit(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;", "IconManager;->setBlockList(Ljava/util/List;)V"),
    "statusbar.window.StatusBarWindowControllerImpl": ("mContext:Landroid/content/Context;", "refreshStatusBarHeight()V", "apply(Lcom/android/systemui/statusbar/window/StatusBarWindowControllerImpl$State;)V",
        "SystemBarUtils;->getStatusBarHeight(Landroid/content/Context;)I", "SystemBarUtils;->getStatusBarHeightForRotation(Landroid/content/Context;I)I"),
    "statusbar.views.MiuiClock": ("onAttachedToWindow()V", "updateTime()V"),
    "statusbar.views.NetworkSpeedView": ("setNetworkSpeed(Ljava/lang/String;Ljava/lang/String;)V", "setBlocked(Z)V", "setVisibilityByController(Z)V"),
    "statusbar.phone.ui.StatusBarIconControllerImpl": ("setNetworkSpeedIcon(", "addIconGroup(", "removeIconGroup("),
    "statusbar.StatusBarStateControllerImpl": ("setState(IZ)Z",),
    "statusbar.phone.ui.TintedIconManager$Factory": (
        "createMiuiIconManager(Landroid/view/ViewGroup;Lcom/android/systemui/statusbar/phone/StatusBarLocation;ZI)",
    ),
    "statusbar.phone.ui.DarkIconManager": ("onIconAdded(ILjava/lang/String;ZLcom/android/systemui/statusbar/phone/StatusBarIconHolder;)V",),
    "statusbar.phone.MiuiLightDarkIconManager": ("onIconAdded(ILjava/lang/String;ZLcom/android/systemui/statusbar/phone/StatusBarIconHolder;)V",),
}
details = {
    "statusbar.phone.MiuiPhoneStatusBarView": ("updateCutoutLocation", "updateNotificationIconAreaInnnerParent", "onConfigurationChanged"),
    "statusbar.window.StatusBarWindowControllerImpl": ("attach", "refreshStatusBarHeight"),
    "statusbar.phone.ui.IconManager": ("setBlockList",),
    "statusbar.views.MiuiStatusIconContainer": ("setIgnoredSlots", "addIgnoredSlots"),
    "statusbar.views.NetworkSpeedView": ("setNetworkSpeed", "setBlocked", "setVisibilityByController", "onAttachedToWindow", "onDetachedFromWindow"),
    "statusbar.phone.ui.StatusBarIconControllerImpl": ("setNetworkSpeedIcon",),
}

with tempfile.TemporaryDirectory(prefix="statusbar-host-") as directory:
    apk = Path(directory, "MiuiSystemUI.apk")
    paths = subprocess.check_output(adb + ["shell", "pm", "path", "com.android.systemui"], encoding="utf-8").splitlines()
    app = next(line for line in paths if line.startswith("package:") and line.endswith("/MiuiSystemUI.apk"))
    sdk = subprocess.check_output(adb + ["shell", "getprop", "ro.build.version.sdk"], encoding="utf-8").strip()
    package = subprocess.check_output(adb + ["shell", "dumpsys", "package", "com.android.systemui"], encoding="utf-8")
    version = re.search(r"\bversionCode=(\d+)", package)
    if sdk != "37" or version is None or int(version.group(1)) <= 0:
        raise SystemExit(f"Unsupported phone baseline: SDK={sdk}; SystemUI versionCode={version.group(1) if version else '?'}")
    print(f"Probing phone baseline: SDK={sdk}; SystemUI versionCode={version.group(1)}", flush=True)
    subprocess.run(adb + ["pull", app.removeprefix("package:"), str(apk)], check=True)
    with apk.open("rb") as data:
        print("Host APK SHA-256 " + hashlib.file_digest(data, "sha256").hexdigest(), flush=True)

    def probe(case):
        owner, pattern = case
        cmd = [str(java), f"-Dcom.android.sdklib.toolsdir={root}", "-cp", str(root / "lib/apkanalyzer-classpath.jar"),
               "com.android.tools.apk.analyzer.ApkAnalyzerCli", "dex", "code", "--class", "com.android.systemui." + owner, str(apk)]
        result = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
        lines = list(dict.fromkeys(line.strip() for line in result.stdout.splitlines() if re.search(pattern, line)))
        if args.details:
            for body in re.findall(r"^\.method\b.*?^\.end method", result.stdout, re.M | re.S):
                if any(f" {method}(" in body.partition("\n")[0] for method in details.get(owner, ())):
                    lines.append(body)
        missing = [item for item in required[owner] if item not in result.stdout]
        return owner, result.returncode, lines, missing

    with ThreadPoolExecutor(max_workers=3) as executor:
        failed = []
        for name, status, lines, missing in executor.map(probe, cases.items()):
            print(f"{name} exit={status}")
            print("\n".join(lines))
            if status or missing:
                failed.append(name)
                print("Missing signatures:", missing)
        if failed:
            raise SystemExit("Host class inspection failed: " + ", ".join(failed))
        print(f"Verified {sum(map(len, required.values()))} host signatures (static only).")
