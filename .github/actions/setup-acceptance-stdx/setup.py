"""按 runner 平台安装官方 stdx，始终核对发行摘要与完整包输入。"""
import hashlib
import json
import os
from pathlib import Path
import urllib.request
import zipfile


def main():
    distributions = json.loads(Path(__file__).with_name("distributions.json").read_text(encoding="utf-8"))
    distribution = distributions[os.environ["RUNNER_OS"]]
    root = Path(os.environ["RUNNER_TEMP"]) / "cangjie-acceptance-stdx"
    archive = root / "archive" / distribution["package"]
    archive.parent.mkdir(parents=True, exist_ok=True)
    if not archive.exists():
        with urllib.request.urlopen(distribution["url"], timeout=60) as response:
            with archive.open("wb") as output:
                while block := response.read(1024 * 1024):
                    output.write(block)
    with archive.open("rb") as source:
        actual_sha256 = hashlib.file_digest(source, "sha256").hexdigest()
    if actual_sha256 != distribution["sha256"]:
        raise SystemExit(f"Official stdx ZIP checksum mismatch: {actual_sha256}")
    destination = root / "install"
    destination.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive) as package:
        for entry in package.infolist():
            if not (destination / entry.filename).resolve().is_relative_to(destination.resolve()):
                raise SystemExit(f"Unsafe stdx archive entry: {entry.filename}")
        package.extractall(destination)
    manifests = list(destination.rglob("package.json"))
    if len(manifests) != 1:
        raise SystemExit(f"Expected one official stdx manifest, got {manifests}")
    metadata = json.loads(manifests[0].read_text(encoding="utf-8"))
    if metadata.get("cjc_version") != "1.1.3" or metadata.get("version") != "1.1.3.1":
        raise SystemExit(f"Official stdx version mismatch: {metadata}")
    package_root = manifests[0].parent / "dynamic" / "stdx"
    if not (package_root / "stdx.effect.cjo").is_file():
        raise SystemExit(f"Missing complete official stdx package: {package_root}")
    with Path(os.environ["GITHUB_ENV"]).open("a", encoding="utf-8") as environment:
        environment.write(f"CANGJIE_STDX_PATH={package_root}\n")
    print(f"Verified official stdx 1.1.3.1 for SDK 1.1.3: {actual_sha256}")


if __name__ == "__main__":
    main()
