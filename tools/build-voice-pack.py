"""Build the optional phone-side ASR pack with the exact hashes pinned by the voice page."""
import argparse
import hashlib
import json
from pathlib import Path
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = "https://cdn.jsdelivr.net/npm/@lichess-org/vosk-browser@0.0.3/dist/"
MODEL = "https://ccoreilly.github.io/vosk-browser/models/"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--from-dir", type=Path, help="read the four original files locally")
    parser.add_argument("--output", type=Path, default=ROOT / "output/voice/ntv-zh-cn.ntvasr")
    args = parser.parse_args()
    js = (ROOT / "app/src/main/assets/control/js/voice-asr.js").read_text(encoding="utf-8")
    specs, _ = json.JSONDecoder().raw_decode(js.split("const files = ", 1)[1])
    pack = bytearray()
    for name, size, digest in specs:
        if args.from_dir:
            data = (args.from_dir / name).read_bytes()
        else:
            base = MODEL if name.endswith(".tar.gz") else RUNTIME
            with urlopen(base + name, timeout=120) as response:
                data = response.read(size + 1)
        if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
            raise SystemExit(f"Unexpected contents for {name}. Pack not written.")
        pack.extend(data)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temp = args.output.with_suffix(".ntvasr.part")
    temp.write_bytes(pack)
    temp.replace(args.output)
    print(args.output, len(pack), hashlib.sha256(pack).hexdigest())


if __name__ == "__main__":
    main()
