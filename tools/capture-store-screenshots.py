#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Capture Fastlane phoneScreenshots on the MA-REQ AVD.

Requires a debug APK (demo graph is BuildConfig.DEBUG only), adb, the
roomeq_api35 AVD, and Pillow. Writes 1.png (Measure with example graph) and
2.png (Setup with music.example) under fastlane/metadata/android/en-US/images/
phoneScreenshots/, cropped to at most 2:1 for F-Droid.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

PACKAGE = "audio.roomeq"
ACTIVITY = "audio.roomeq/.MainActivity"
AVD = "roomeq_api35"
HOST_EXAMPLE = "music.example"
PORT_EXAMPLE = "8095"
MAX_ASPECT = 2.0  # height / width


class AdbError(RuntimeError):
    pass


def root_dir() -> Path:
    return Path(__file__).resolve().parents[1]


def env_with_sdk(root: Path) -> dict[str, str]:
    android_home = Path(
        os.environ.get("ANDROID_HOME")
        or os.environ.get("ANDROID_SDK_ROOT")
        or root / ".android-sdk"
    )
    env = os.environ.copy()
    env["ANDROID_HOME"] = str(android_home)
    env["ANDROID_SDK_ROOT"] = str(android_home)
    env["ANDROID_SDK_HOME"] = str(root / ".android")
    env["ANDROID_AVD_HOME"] = str(root / ".android" / "avd")
    path_parts = [
        str(android_home / "platform-tools"),
        str(android_home / "emulator"),
        env.get("PATH", ""),
    ]
    env["PATH"] = os.pathsep.join(path_parts)
    jdk = root / ".jdk"
    if (jdk / "bin" / "java").is_file():
        env["JAVA_HOME"] = str(jdk)
        env["PATH"] = str(jdk / "bin") + os.pathsep + env["PATH"]
    return env


def run(
    args: list[str],
    *,
    env: dict[str, str],
    check: bool = True,
    capture: bool = False,
    timeout: float | None = None,
) -> subprocess.CompletedProcess[str]:
    result = subprocess.run(
        args,
        env=env,
        check=False,
        text=True,
        capture_output=capture,
        timeout=timeout,
    )
    if check and result.returncode != 0:
        err = (result.stderr or result.stdout or "").strip()
        raise AdbError(f"command failed ({result.returncode}): {' '.join(args)}\n{err}")
    return result


def adb(env: dict[str, str], *args: str, check: bool = True, timeout: float | None = 120) -> str:
    result = run(["adb", *args], env=env, check=check, capture=True, timeout=timeout)
    return (result.stdout or "").strip()


def adb_serial(env: dict[str, str], serial: str, *args: str, check: bool = True) -> str:
    return adb(env, "-s", serial, *args, check=check)


def list_devices(env: dict[str, str]) -> list[str]:
    out = adb(env, "devices")
    serials: list[str] = []
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            serials.append(parts[0])
    return serials


def wait_for_device(env: dict[str, str], timeout_s: float = 180) -> str:
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        serials = list_devices(env)
        if serials:
            serial = serials[0]
            boot = adb_serial(env, serial, "shell", "getprop", "sys.boot_completed", check=False)
            if boot.strip() == "1":
                # Package manager ready
                pm = adb_serial(env, serial, "shell", "pm", "path", "android", check=False)
                if "package:" in pm:
                    return serial
        time.sleep(2)
    raise AdbError("timed out waiting for a booted emulator")


def start_emulator(root: Path, env: dict[str, str]) -> subprocess.Popen[bytes]:
    script = root / "tools" / "run-emulator.sh"
    if not script.is_file():
        raise AdbError(f"missing {script}")
    log_path = root / ".android" / "screenshot-emulator.log"
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log_file = open(log_path, "wb")
    proc = subprocess.Popen(
        [str(script), "-no-window", "-no-audio"],
        env=env,
        stdout=log_file,
        stderr=subprocess.STDOUT,
        start_new_session=True,
    )
    return proc


def ensure_device(root: Path, env: dict[str, str], *, start_if_needed: bool) -> tuple[str, subprocess.Popen[bytes] | None]:
    serials = list_devices(env)
    if serials:
        return wait_for_device(env, timeout_s=30), None
    if not start_if_needed:
        raise AdbError("no adb device; start the emulator or pass --start-emulator")
    print("starting emulator", AVD, flush=True)
    proc = start_emulator(root, env)
    try:
        serial = wait_for_device(env, timeout_s=240)
    except Exception:
        proc.terminate()
        raise
    return serial, proc


def install_debug_apk(root: Path, env: dict[str, str], serial: str) -> None:
    apk = root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    print("assembling debug APK", flush=True)
    run([str(root / "gradlew"), ":app:assembleDebug"], env=env, check=True)
    if not apk.is_file():
        raise AdbError(f"missing {apk}")
    print("installing", apk.name, flush=True)
    adb_serial(env, serial, "install", "-r", str(apk))


def write_prefs(env: dict[str, str], serial: str) -> None:
    xml = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="host">{HOST_EXAMPLE}</string>
    <string name="port">{PORT_EXAMPLE}</string>
    <string name="sweep_source">Sendspin</string>
    <boolean name="sendspin_auto_pair" value="true" />
</map>
"""
    adb_serial(env, serial, "shell", "am", "force-stop", PACKAGE, check=False)
    # Relative path under run-as home; absolute /data/data paths fail on some images.
    proc = subprocess.run(
        ["adb", "-s", serial, "shell", "run-as", PACKAGE, "tee", "shared_prefs/roomeq.xml"],
        input=xml,
        text=True,
        env=env,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0 or HOST_EXAMPLE not in (proc.stdout or ""):
        # First launch may not have created shared_prefs yet.
        adb_serial(env, serial, "shell", "am", "start", "-n", ACTIVITY)
        time.sleep(2)
        adb_serial(env, serial, "shell", "am", "force-stop", PACKAGE)
        time.sleep(0.4)
        proc = subprocess.run(
            ["adb", "-s", serial, "shell", "run-as", PACKAGE, "tee", "shared_prefs/roomeq.xml"],
            input=xml,
            text=True,
            env=env,
            capture_output=True,
            check=False,
        )
        if proc.returncode != 0:
            raise AdbError(f"failed to write prefs: {proc.stderr or proc.stdout}")


def grant_mic(env: dict[str, str], serial: str) -> None:
    adb_serial(
        env,
        serial,
        "shell",
        "pm",
        "grant",
        PACKAGE,
        "android.permission.RECORD_AUDIO",
        check=False,
    )


def dump_ui(env: dict[str, str], serial: str) -> str:
    remote = "/sdcard/roomeq_ui.xml"
    adb_serial(env, serial, "shell", "uiautomator", "dump", remote)
    with tempfile.NamedTemporaryFile(suffix=".xml", delete=False) as tmp:
        local = tmp.name
    try:
        adb_serial(env, serial, "pull", remote, local)
        return Path(local).read_text(encoding="utf-8", errors="replace")
    finally:
        Path(local).unlink(missing_ok=True)


def texts(xml: str) -> list[str]:
    return re.findall(r'text="([^"]*)"', xml)


def find_bounds(xml: str, label: str) -> tuple[int, int, int, int] | None:
    pattern = rf'text="{re.escape(label)}"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
    match = re.search(pattern, xml)
    if not match:
        pattern = rf'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*text="{re.escape(label)}"'
        match = re.search(pattern, xml)
    if not match:
        return None
    return tuple(int(g) for g in match.groups())  # type: ignore[return-value]


def tap_centre(env: dict[str, str], serial: str, bounds: tuple[int, int, int, int]) -> None:
    x1, y1, x2, y2 = bounds
    adb_serial(env, serial, "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def tap_text(env: dict[str, str], serial: str, label: str) -> bool:
    bounds = find_bounds(dump_ui(env, serial), label)
    if bounds is None:
        return False
    tap_centre(env, serial, bounds)
    return True


def swipe(env: dict[str, str], serial: str, x1: int, y1: int, x2: int, y2: int, ms: int = 300) -> None:
    adb_serial(
        env,
        serial,
        "shell",
        "input",
        "swipe",
        str(x1),
        str(y1),
        str(x2),
        str(y2),
        str(ms),
    )


def dismiss_permission(env: dict[str, str], serial: str) -> None:
    xml = dump_ui(env, serial)
    for label in ("While using the app", "Only this time", "Allow"):
        bounds = find_bounds(xml, label)
        if bounds is not None:
            tap_centre(env, serial, bounds)
            time.sleep(0.8)
            return


def nav_tab(env: dict[str, str], serial: str, which: str) -> None:
    """Bottom nav: Measure left, Setup right on a 1080-wide frame."""
    # Prefer text bounds when present.
    if tap_text(env, serial, which):
        time.sleep(0.6)
        return
    xml = dump_ui(env, serial)
    # Fallback coordinates for phoneScreenshots AVD (1080×2400 class).
    size = adb_serial(env, serial, "shell", "wm", "size")
    match = re.search(r"(\d+)x(\d+)", size)
    width, height = (1080, 2400) if not match else (int(match.group(1)), int(match.group(2)))
    y = int(height * 0.92)
    x = int(width * (0.25 if which == "Measure" else 0.75))
    adb_serial(env, serial, "shell", "input", "tap", str(x), str(y))
    time.sleep(0.6)
    _ = xml


def scroll_until(
    env: dict[str, str],
    serial: str,
    *,
    need_any: list[str],
    forbid_any: list[str] | None = None,
    direction: str = "up",
    attempts: int = 12,
) -> list[str]:
    forbid_any = forbid_any or []
    size = adb_serial(env, serial, "shell", "wm", "size")
    match = re.search(r"(\d+)x(\d+)", size)
    width, height = (1080, 2400) if not match else (int(match.group(1)), int(match.group(2)))
    x = width // 2
    for _ in range(attempts):
        t = texts(dump_ui(env, serial))
        joined = set(t)
        if any(n in joined or any(n in item for item in t) for n in need_any):
            if not any(f in joined for f in forbid_any):
                return t
        if direction == "up":
            swipe(env, serial, x, int(height * 0.72), x, int(height * 0.28), 340)
        else:
            swipe(env, serial, x, int(height * 0.28), x, int(height * 0.72), 340)
        time.sleep(0.35)
    return texts(dump_ui(env, serial))


def screencap(env: dict[str, str], serial: str, dest: Path) -> None:
    remote = "/sdcard/roomeq_shot.png"
    adb_serial(env, serial, "shell", "screencap", "-p", remote)
    adb_serial(env, serial, "pull", remote, str(dest))


def crop_for_fdroid(src: Path, dest: Path) -> None:
    from PIL import Image

    image = Image.open(src).convert("RGB")
    width, height = image.size
    max_height = int(width * MAX_ASPECT)
    if height > max_height:
        # Keep the status strip and title; Measure framing already scrolls the graph in.
        top = 0
        image = image.crop((0, top, width, top + max_height))
    dest.parent.mkdir(parents=True, exist_ok=True)
    image.save(dest, optimize=True)


def capture_setup(env: dict[str, str], serial: str, raw: Path) -> None:
    nav_tab(env, serial, "Setup")
    for _ in range(3):
        swipe(env, serial, 540, 600, 540, 1600, 250)
        time.sleep(0.25)
    t = texts(dump_ui(env, serial))
    if HOST_EXAMPLE not in t:
        raise AdbError(f"Setup host is not {HOST_EXAMPLE}; texts={t[:20]}")
    if any(re.fullmatch(r"\d+\.\d+\.\d+\.\d+", item) for item in t):
        raise AdbError(f"Setup still shows a numeric host: {t[:25]}")
    screencap(env, serial, raw)


def capture_measure(env: dict[str, str], serial: str, raw: Path) -> None:
    nav_tab(env, serial, "Measure")
    scroll_until(env, serial, need_any=["Load example graph"], direction="up", attempts=10)
    if not tap_text(env, serial, "Load example graph"):
        raise AdbError("Load example graph not found (debug APK required)")
    time.sleep(1.2)
    scroll_until(
        env,
        serial,
        need_any=["Desired", "Delay", "Example graph for screenshots"],
        forbid_any=["Load example graph"],
        direction="up",
        attempts=14,
    )
    # Pull the title back into the first viewport. The status strip and Setup
    # summary pushed the graph down; store crop needs MA-REQ + the plot.
    size = adb_serial(env, serial, "shell", "wm", "size")
    match = re.search(r"(\d+)x(\d+)", size)
    width, height = (1080, 2400) if not match else (int(match.group(1)), int(match.group(2)))
    x = width // 2
    for _ in range(8):
        t = texts(dump_ui(env, serial))
        has_graph = any(
            "Desired" in item or "Delay" in item or "Example graph" in item for item in t
        )
        has_title = "MA-REQ" in t or "Current setup" in t
        if has_graph and has_title and "Load example graph" not in t:
            break
        if has_graph and not has_title:
            swipe(env, serial, x, int(height * 0.32), x, int(height * 0.68), 280)
            time.sleep(0.3)
            continue
        if not has_graph:
            swipe(env, serial, x, int(height * 0.68), x, int(height * 0.32), 280)
            time.sleep(0.3)
            continue
        break
    t = texts(dump_ui(env, serial))
    if "Load example graph" in t:
        swipe(env, serial, x, int(height * 0.72), x, int(height * 0.40), 300)
        time.sleep(0.35)
        t = texts(dump_ui(env, serial))
    if not any(
        "Desired" in item or "Delay" in item or "Example graph" in item for item in t
    ):
        raise AdbError(f"Measure graph not visible: {t[:20]}")
    screencap(env, serial, raw)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--start-emulator",
        action="store_true",
        help=f"start {AVD} when no device is connected",
    )
    parser.add_argument(
        "--stop-emulator",
        action="store_true",
        help="kill the emulator process this script started",
    )
    parser.add_argument(
        "--skip-install",
        action="store_true",
        help="use the APK already installed on the device",
    )
    args = parser.parse_args()

    root = root_dir()
    env = env_with_sdk(root)
    if shutil.which("adb", path=env["PATH"]) is None:
        print("adb not found; set ANDROID_HOME", file=sys.stderr)
        return 1

    out_dir = root / "fastlane" / "metadata" / "android" / "en-US" / "images" / "phoneScreenshots"
    emu_proc: subprocess.Popen[bytes] | None = None
    try:
        serial, emu_proc = ensure_device(root, env, start_if_needed=args.start_emulator)
        print("device", serial, flush=True)
        # Avoid LAN discovery chips with real addresses in Setup.
        adb_serial(env, serial, "shell", "svc", "wifi", "disable", check=False)
        adb_serial(env, serial, "shell", "svc", "data", "disable", check=False)

        if not args.skip_install:
            install_debug_apk(root, env, serial)
        grant_mic(env, serial)
        write_prefs(env, serial)
        adb_serial(env, serial, "shell", "am", "start", "-n", ACTIVITY)
        time.sleep(2.5)
        dismiss_permission(env, serial)

        with tempfile.TemporaryDirectory(prefix="roomeq-shots-") as tmp:
            tmp_path = Path(tmp)
            setup_raw = tmp_path / "setup.png"
            measure_raw = tmp_path / "measure.png"
            print("capturing Setup", flush=True)
            capture_setup(env, serial, setup_raw)
            print("capturing Measure", flush=True)
            capture_measure(env, serial, measure_raw)
            crop_for_fdroid(measure_raw, out_dir / "1.png")
            crop_for_fdroid(setup_raw, out_dir / "2.png")

        print(f"wrote {out_dir / '1.png'}", flush=True)
        print(f"wrote {out_dir / '2.png'}", flush=True)
        return 0
    except (AdbError, subprocess.CalledProcessError, OSError) as exc:
        print(exc, file=sys.stderr)
        return 1
    finally:
        if args.stop_emulator and emu_proc is not None and emu_proc.poll() is None:
            emu_proc.terminate()
            try:
                emu_proc.wait(timeout=20)
            except subprocess.TimeoutExpired:
                emu_proc.kill()


if __name__ == "__main__":
    sys.exit(main())
