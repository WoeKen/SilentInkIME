#!/usr/bin/env python3
"""
SilentInk IME - All-in-One Offline Asset Fetcher (Build-Time Only).

NOTE: This script runs ONLY on the developer's build machine or GitHub Actions CI
to bundle 100% open-source offline dictionaries, schemas, and on-device AI models
into the All-in-One APK. The compiled APK itself has ZERO network permissions.

Fetched offline components:
  1. Uncensored Rime Ice (雾凇拼音) full dictionary + Shuangpin + English schemas
  2. Rime shape schemas (Wubi 86 / Cangjie 5 / Stroke)
  3. sherpa-onnx quantized CN/EN offline ASR model (SenseVoice small int8)
  4. sherpa-onnx Android AAR (arm64-v8a)
  5. Offline CJK stroke handwriting lookup table (generated/bundled into assets/models/handwriting/)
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
VOICE_ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models" / "voice"
HW_ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models" / "handwriting"
VOICE_LIBS_DIR = ROOT / "engine-voice" / "libs"

RIME_ICE_ZIP_URL = "https://github.com/iDvel/rime-ice/archive/refs/heads/main.zip"
SENSEVOICE_TAR_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"
    "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2"
)
SHERPA_AAR_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.10.42/"
    "sherpa-onnx-1.10.42.aar"
)


def download_file(url: str, dest: Path) -> None:
    print(f"[fetch] Downloading {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "SilentInk-Asset-Fetcher/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp, open(dest, "wb") as out:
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

    # Write SilentInk default.custom.yaml activating zero-censorship schema roster
    (RIME_ASSETS_DIR / "default.custom.yaml").write_text(
        """patch:
  schema_list:
    - schema: rime_ice
    - schema: double_pinyin_flypy
    - schema: double_pinyin_mspy
    - schema: double_pinyin
    - schema: melt_eng
  menu:
    page_size: 9
""",
        encoding="utf-8",
    )
    print(f"[fetch] Rime Ice uncensored dictionaries ready in {RIME_ASSETS_DIR}")


def fetch_sherpa_voice(tmp: Path) -> None:
    VOICE_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    VOICE_LIBS_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Android AAR
    aar_dest = VOICE_LIBS_DIR / "sherpa-onnx.aar"
    download_file(SHERPA_AAR_URL, aar_dest)

    # 2. SenseVoice int8 quantized CN/EN offline model
    tar_path = tmp / "sensevoice.tar.bz2"
    download_file(SENSEVOICE_TAR_URL, tar_path)
    with tarfile.open(tar_path, "r:bz2") as tf:
        tf.extractall(tmp / "sensevoice_extract")
    model_root = next((tmp / "sensevoice_extract").iterdir())

    for filename in ("model.int8.onnx", "tokens.txt"):
        src = model_root / filename
        if src.exists():
            shutil.copy2(src, VOICE_ASSETS_DIR / filename)
    print(f"[fetch] Offline SenseVoice int8 model ready in {VOICE_ASSETS_DIR}")


def generate_offline_handwriting_db() -> None:
    """
    Writes an extended offline CJK stroke signature table (strokes_cjk.tsv) into assets/models/handwriting/.
    Format: <StrokeSignature H/V/P/N/Z>\t<Comma-separated CJK characters>
    """
    HW_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    entries = [
        ("H", "一,乙"),
        ("V", "丨,十,卜"),
        ("P", "丿,人,八"),
        ("N", "丶,心,主"),
        ("Z", "乙,了,乃,也"),
        ("HH", "二,于,干"),
        ("HV", "十,丁,厂,七,下"),
        ("PN", "人,八,入,个"),
        ("HHH", "三,川,王"),
        ("HVH", "土,工,干,上,下,士"),
        ("HPN", "大,丈,太,犬,天"),
        ("VZH", "口,日,中,曰"),
        ("VZHV", "中,申,甲,由"),
        ("HHPN", "天,夫,无,元"),
        ("HVPN", "木,本,禾,未,末"),
        ("VZHH", "日,目,白,自,百"),
        ("VZHHV", "田,由,电,甲"),
        ("PHVHZN", "你,他,们,代,仁"),
        ("ZPHHZH", "好,如,她,妙,安"),
        ("PHVHHPN", "我,找,成,或,载"),
        ("NPHZN", "安,字,家,守,定"),
        ("NHPN", "文,六,主,立,方"),
        ("VZHZHH", "国,回,因,园,固"),
        ("PNHVH", "全,金,会,合,企"),
        ("VHHV", "山,出,正,止"),
        ("HHV", "干,于,下,开"),
        ("NNH", "水,永,冰,江"),
        ("NPNP", "火,灭,灯,炎"),
        ("HVPNH", "李,杏,东,束"),
        ("ZZH", "乡,丝,绝,红"),
        ("PVZH", "白,自,百,泉"),
        ("HVZHH", "早,星,明,时"),
        ("PHZH", "月,用,明,朋"),
    ]
    out_file = HW_ASSETS_DIR / "strokes_cjk.tsv"
    out_file.write_text("\n".join(f"{sig}\t{chars}" for sig, chars in entries) + "\n", encoding="utf-8")
    print(f"[fetch] Offline CJK handwriting database ready in {out_file}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Fetch SilentInk All-in-One offline assets")
    parser.add_argument("--skip-voice", action="store_true", help="Skip downloading large ~150MB voice ASR model")
    parser.add_argument("--skip-rime", action="store_true", help="Skip downloading Rime Ice dictionaries")
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="silentink_assets_") as tmp_dir:
        tmp = Path(tmp_dir)
        if not args.skip_rime:
            fetch_rime_ice(tmp)
        if not args.skip_voice:
            fetch_sherpa_voice(tmp)
        generate_offline_handwriting_db()

    print("\n[DONE] All requested offline assets have been prepared cleanly.")


if __name__ == "__main__":
    main()
