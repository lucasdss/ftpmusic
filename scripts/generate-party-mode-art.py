#!/usr/bin/env python3
"""Generate Party Mode picker WebPs via Motile LiteLLM (gpt-image).

Outputs:
  compose/app/src/main/res/drawable-nodpi/party_mode_listen_along.webp
  compose/app/src/main/res/drawable-nodpi/party_mode_host_speaker.webp

Env (same as collection covers):
  LITELLM_API_KEY   — required (e.g. cat ../mediaserver/mediaserver-automation/scripts/litellm_virtual_key.local)
  LITELLM_BASE_URL  — default http://127.0.0.1:4000/v1
  LITELLM_IMAGE_MODEL — default gpt-image-2.5-flare

Example:
  export LITELLM_API_KEY="$(cat ../mediaserver/mediaserver-automation/scripts/litellm_virtual_key.local)"
  export LITELLM_BASE_URL="http://127.0.0.1:4000/v1"
  uv run --with Pillow python scripts/generate-party-mode-art.py --quality low --force

Note: Motile virtual key alone is not enough if the upstream OpenAI provider
key in litellm_provider_keys.env is expired — LiteLLM will return HTTP 401.
Refresh that provider key, then re-run with --force to replace drawables.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
OUT_DIR = ROOT / "compose/app/src/main/res/drawable-nodpi"

DEFAULT_LITELLM_BASE = "http://127.0.0.1:4000/v1"
DEFAULT_LITELLM_IMAGE_MODEL = "gpt-image-2.5-flare"
DEFAULT_WEBP_SIZE = 512

BRAND_CONSTRAINTS = (
    "Square illustration for a dark music app (FTP Music). "
    "Background near-black navy #101018 / #12121E. "
    "Accent energy teal #00C8B4 to purple #B040E8. "
    "Centered clear thumbnail motif, soft atmospheric lighting, no photoreal UI chrome. "
    "Absolutely no text, letters, numbers, logos, watermarks, faces, or brand marks."
)

PROMPTS: dict[str, str] = {
    "party_mode_listen_along": (
        f"{BRAND_CONSTRAINTS} "
        "Party mode Listen Along: several glowing personal devices and earbuds "
        "softly synced to the same music wave, each device hearing the shared track "
        "in a browser-listen vibe. Intimate multi-device listen party, not a stage. "
        "Abstract devices only — silhouettes of phones/earbuds as light forms."
    ),
    "party_mode_host_speaker": (
        f"{BRAND_CONSTRAINTS} "
        "Party mode Shared Speaker: one central glowing phone or speaker radiates "
        "music into a room while smaller remote control glows orbit around it. "
        "Host device is the single sound source; guests control remotely. "
        "Bold single-speaker energy, room ambience rings, abstract device forms only."
    ),
}


def run_litellm_image(
    prompt: str,
    png_out: Path,
    *,
    api_key: str,
    base_url: str,
    model: str,
    quality: str,
    api_size: str = "1024x1024",
    retries: int = 4,
) -> None:
    """Call LiteLLM OpenAI-compatible images API via curl (LAN-privacy safe)."""
    url = base_url.rstrip("/") + "/images/generations"
    body = {
        "model": model,
        "prompt": prompt,
        "size": api_size,
        "n": 1,
        "quality": quality,
    }
    last_err = ""
    for attempt in range(1, retries + 1):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as tmp:
            json.dump(body, tmp)
            body_path = Path(tmp.name)
        try:
            cmd = [
                "curl",
                "-sS",
                "-m",
                "180",
                "-o",
                "-",
                "-w",
                "\n%{http_code}",
                "-X",
                "POST",
                "-H",
                f"Authorization: Bearer {api_key}",
                "-H",
                "Content-Type: application/json",
                "-H",
                "Accept: application/json",
                "--data-binary",
                f"@{body_path}",
                url,
            ]
            out = subprocess.check_output(cmd, text=True)
        except subprocess.CalledProcessError as exc:
            last_err = (exc.output or "") + (exc.stderr or "")
            time.sleep(min(2**attempt, 30))
            continue
        finally:
            body_path.unlink(missing_ok=True)
        if "\n" not in out:
            last_err = out
            time.sleep(min(2**attempt, 30))
            continue
        raw, _, code_s = out.rpartition("\n")
        try:
            code = int(code_s.strip())
        except ValueError:
            last_err = out
            continue
        if code in (429, 500, 502, 503, 504):
            last_err = f"HTTP {code}: {raw[:300]}"
            time.sleep(min(2**attempt, 30))
            continue
        if code != 200:
            raise RuntimeError(f"LiteLLM images HTTP {code}: {raw[:500]}")
        data = json.loads(raw)
        items = data.get("data") or []
        if not items:
            raise RuntimeError(f"LiteLLM images empty data: {raw[:300]}")
        item = items[0]
        if item.get("b64_json"):
            png_out.write_bytes(base64.b64decode(item["b64_json"]))
            return
        if item.get("url"):
            subprocess.run(
                ["curl", "-sS", "-m", "120", "-o", str(png_out), item["url"]],
                check=True,
            )
            return
        raise RuntimeError(f"LiteLLM images missing b64_json/url: {list(item.keys())}")
    raise RuntimeError(f"LiteLLM images failed after {retries} tries: {last_err[:500]}")


def postprocess_to_webp(png_path: Path, webp_path: Path, size: int) -> None:
    img = Image.open(png_path).convert("RGB")
    if img.size != (size, size):
        img = img.resize((size, size), Image.Resampling.LANCZOS)
    webp_path.parent.mkdir(parents=True, exist_ok=True)
    img.save(webp_path, "WEBP", quality=92, method=6)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--quality", default="low", choices=["low", "medium", "high", "auto"])
    parser.add_argument(
        "--litellm-model",
        default=os.environ.get("LITELLM_IMAGE_MODEL", DEFAULT_LITELLM_IMAGE_MODEL),
    )
    parser.add_argument(
        "--litellm-base-url",
        default=os.environ.get("LITELLM_BASE_URL", DEFAULT_LITELLM_BASE),
    )
    parser.add_argument("--size", type=int, default=DEFAULT_WEBP_SIZE)
    parser.add_argument("--force", action="store_true", help="Overwrite existing WebPs")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument(
        "--only",
        choices=list(PROMPTS.keys()),
        action="append",
        help="Generate only named asset(s); default all",
    )
    args = parser.parse_args()

    api_key = os.environ.get("LITELLM_API_KEY", "").strip()
    if not args.dry_run and not api_key:
        raise SystemExit("LITELLM_API_KEY required")

    targets = args.only or list(PROMPTS.keys())
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    print(
        f"LiteLLM model={args.litellm_model} quality={args.quality} "
        f"base={args.litellm_base_url} out={OUT_DIR}",
        file=sys.stderr,
    )

    with tempfile.TemporaryDirectory(prefix="party-mode-art-") as tmp:
        tmp_dir = Path(tmp)
        for name in targets:
            webp_path = OUT_DIR / f"{name}.webp"
            if webp_path.exists() and not args.force:
                print(f"skip {name} (exists; use --force)", file=sys.stderr)
                continue
            prompt = PROMPTS[name]
            if args.dry_run:
                print(f"dry-run {name}: {prompt[:120]}…", file=sys.stderr)
                continue
            png_path = tmp_dir / f"{name}.png"
            print(f"generate {name}…", file=sys.stderr)
            run_litellm_image(
                prompt,
                png_path,
                api_key=api_key,
                base_url=args.litellm_base_url,
                model=args.litellm_model,
                quality=args.quality,
            )
            postprocess_to_webp(png_path, webp_path, args.size)
            print(f"wrote {webp_path}", file=sys.stderr)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
