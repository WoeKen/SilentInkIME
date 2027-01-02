#!/usr/bin/env python3
"""
SilentInk IME - All-in-One Offline Asset Fetcher (Build-Time Only).

Fetches 100% open-source offline dictionaries, shape tables, and on-device AI models
into the workspace before building the All-in-One APK.
The compiled APK itself declares ZERO network permissions.
"""

from __future__ import annotations

import argparse
import shutil
import tarfile
import tempfile
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RIME_ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets" / "rime"
SHAPE_DICTS_DIR = RIME_ASSETS_DIR / "shape_dicts"
VOICE_ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models" / "voice"
HW_ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models" / "handwriting"
VOICE_LIBS_DIR = ROOT / "app" / "libs"

RIME_ICE_ZIP_URL = "https://github.com/iDvel/rime-ice/archive/refs/heads/main.zip"
RIME_STROKE_URL = "https://raw.githubusercontent.com/rime/rime-stroke/master/stroke.dict.yaml"
RIME_WUBI_URL = "https://raw.githubusercontent.com/rime/rime-wubi/master/wubi86.dict.yaml"
STREAMING_VOICE_TAR_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"
    "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2"
)
SHERPA_AAR_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/"
    "sherpa-onnx-2.0.4.aar"
)


def download_file(url: str, dest: Path) -> None:
    print(f"[fetch] Downloading {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "SilentInk-Asset-Fetcher/1.4"})
    with urllib.request.urlopen(req, timeout=240) as resp, open(dest, "wb") as out:
        shutil.copyfileobj(resp, out)


def fetch_rime_ice(tmp: Path) -> None:
    RIME_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    zip_path = tmp / "rime-ice.zip"
    download_file(RIME_ICE_ZIP_URL, zip_path)
    with zipfile.ZipFile(zip_path, "r") as zf:
        zf.extractall(tmp / "rime_ice_extract")
    extracted_root = next((tmp / "rime_ice_extract").iterdir())

    for item in extracted_root.iterdir():
        if item.name.startswith(".") or item.name in {"others", "README.md", "LICENSE"}:
            continue
        dest = RIME_ASSETS_DIR / item.name
        if item.is_dir():
            if dest.exists():
                shutil.rmtree(dest)
            shutil.copytree(item, dest)
        elif item.suffix in {".yaml", ".txt"}:
            shutil.copy2(item, dest)

    print(f"[fetch] Rime Ice uncensored dictionaries ready in {RIME_ASSETS_DIR}")


def fetch_shape_and_handwriting() -> None:
    SHAPE_DICTS_DIR.mkdir(parents=True, exist_ok=True)
    HW_ASSETS_DIR.mkdir(parents=True, exist_ok=True)

    stroke_file = SHAPE_DICTS_DIR / "stroke.dict.yaml"
    wubi_file = SHAPE_DICTS_DIR / "wubi86.dict.yaml"
    download_file(RIME_STROKE_URL, stroke_file)
    download_file(RIME_WUBI_URL, wubi_file)

    # Compile offline CJK handwriting stroke signature table from rime-stroke
    mapping: dict[str, list[str]] = {}
    in_body = False
    total = 0
    with open(stroke_file, "r", encoding="utf-8", errors="ignore") as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if not in_body:
                if line == "...":
                    in_body = True
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            ch = parts[0].strip()
            code = parts[1].strip().upper().replace("S", "V")
            if not ch or not code:
                continue
            bucket = mapping.setdefault(code, [])
            if len(bucket) < 12 and ch not in bucket:
                bucket.append(ch)
                total += 1

    out_file = HW_ASSETS_DIR / "strokes_cjk.tsv"
    with open(out_file, "w", encoding="utf-8", newline="\n") as out:
        for sig, chars in mapping.items():
            out.write(f"{sig}\t{','.join(chars)}\n")
    print(f"[fetch] Built {out_file} with {total} CJK stroke mappings across {len(mapping)} signatures")


def fetch_sherpa_voice(tmp: Path) -> None:
    VOICE_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    VOICE_LIBS_DIR.mkdir(parents=True, exist_ok=True)

    aar_dest = VOICE_LIBS_DIR / "sherpa-onnx.aar"
    download_file(SHERPA_AAR_URL, aar_dest)

    tar_path = tmp / "x_asr_streaming.tar.bz2"
    download_file(STREAMING_VOICE_TAR_URL, tar_path)
    with tarfile.open(tar_path, "r:bz2") as tf:
        tf.extractall(tmp / "voice_extract")
    model_root = next((tmp / "voice_extract").iterdir())

    # Remove stale legacy SenseVoice files so APK stays lean (~130MB instead of 370MB)
    for stale in VOICE_ASSETS_DIR.glob("*.onnx"):
        stale.unlink()
    stale_tokens = VOICE_ASSETS_DIR / "tokens.txt"
    if stale_tokens.exists():
        stale_tokens.unlink()

    copied = []
    for src in sorted(model_root.iterdir()):
        if not src.is_file():
            continue
        name = src.name
        if name == "tokens.txt" or (name.endswith(".onnx") and (
            name.startswith("encoder") or name.startswith("decoder") or name.startswith("joiner")
        )):
            shutil.copy2(src, VOICE_ASSETS_DIR / name)
            copied.append(name)
    if len(copied) < 4:
        raise RuntimeError(f"Expected streaming transducer files (encoder/decoder/joiner/tokens), got: {copied}")
    print(f"[fetch] Offline X-ASR 480ms streaming zh-en-punct int8 model ready in {VOICE_ASSETS_DIR}: {copied}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Fetch SilentInk All-in-One offline assets")
    parser.add_argument("--skip-voice", action="store_true", help="Skip downloading SenseVoice ASR model")
    parser.add_argument("--skip-rime", action="store_true", help="Skip downloading Rime Ice dictionaries")
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="silentink_assets_") as tmp_dir:
        tmp = Path(tmp_dir)
        if not args.skip_rime:
            fetch_rime_ice(tmp)
            fetch_shape_and_handwriting()
        if not args.skip_voice:
            fetch_sherpa_voice(tmp)

    print("\n[DONE] All requested offline assets have been prepared cleanly.")


if __name__ == "__main__":
    main()
