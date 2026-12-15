"""Verifica degli APK firmati. Nessun dato di fiducia proviene dal manifest remoto."""

from __future__ import annotations

import hashlib
import os
import re
import struct
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any

# Copia di WatchTrust.published per le installazioni senza sorgenti Kotlin. test_wear.py ne verifica la parità.
OWNER = "Casual76"
STORE_PACKAGE = "com.pampa.store"
RELEASE_SIGNER = "825738500ce9605429ffba3c4019228f992f2c37d1b70a2230a7ce2c25637e43"
REPOSITORIES = {
    STORE_PACKAGE: "Pampa-store",
    "dev.antigravity.classevivaexpressive": "classeviva-expressive",
    "dev.pampa.fluidify": "Fluidify",
    "dev.pampa.fluidweather": "FluidWeather",
    "dev.pampa.pampai": "PampAI",
}
WATCH = "android.hardware.type.watch"
MARKER = "com.pampa.store.WEAR_APK"
STANDALONE = "com.google.android.wearable.standalone"
MAX_BYTES = 100 * 1024 * 1024
ABI64 = {"arm64-v8a", "x86_64"}
ABIS = ABI64 | {"armeabi-v7a", "x86"}


class SkillError(RuntimeError):
    """Errore da mostrare a chi usa il publisher."""


def build_tools_dir(configured: str = "") -> Path:
    if configured:
        return Path(configured).expanduser().resolve()
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or "/opt/android-sdk"
    root = Path(sdk) / "build-tools"
    versions = [d for d in root.glob("*") if d.is_dir() and re.fullmatch(r"\d+(?:\.\d+)*", d.name)]
    if not versions:
        raise SkillError(f"Build Tools assenti in {root}. Specificare --build-tools.")
    return max(versions, key=lambda d: tuple(map(int, d.name.split("."))))


def _run(tools: Path, name: str, *args: str) -> str:
    suffix = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
    command = [str(tools / (name + suffix)), *args]
    try:
        result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8",
                                errors="replace", timeout=120, check=False)
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise SkillError(f"Impossibile eseguire {name} da {tools}: {exc}") from exc
    if result.returncode:
        reason = (result.stderr or result.stdout).strip()[:500]
        raise SkillError(f"{name} ha rifiutato {args[-1]}: {reason}")
    return result.stdout


def _signers(output: str) -> list[str]:
    # apksigner 35/36: «Signer #1 …», 37: «V2 Signer: …». Escludi i digest delle chiavi pubbliche.
    signers = []
    for line in output.splitlines():
        if "certificate SHA-256 digest:" not in line or "Signer" not in line:
            continue
        match = re.fullmatch(
            r"(?:V[\d.]+ )?Signer(?: #\d+)?:? certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", line.strip()
        )
        if not match:
            raise SkillError("apksigner: impronta del firmatario illeggibile.")
        signers.append(match[1].lower())
    if not signers:
        raise SkillError("apksigner: nessun certificato SHA-256 del firmatario.")
    return sorted(signers)


def _xmltree(dump: str) -> ET.Element:
    """Ricostruisce i genitori dall'indentazione di aapt2. Non confonde activity e application."""
    root = ET.Element("root")
    stack = [(-1, root)]
    for line in dump.splitlines():
        stripped = line.lstrip()
        if stripped.startswith("E: ") and len(stripped.split()) >= 2:
            depth = len(line) - len(stripped)
            while stack[-1][0] >= depth:
                stack.pop()
            node = ET.SubElement(stack[-1][1], stripped.split()[1])
            stack.append((depth, node))
        elif stripped.startswith("A: "):
            key, _, value = stripped[3:].partition("=")
            key = key.split("(")[0].strip().replace("http://schemas.android.com/apk/res/android:", "android:")
            value = value.split(" (Raw: ")[0].strip()
            if key == "android:name":
                value = value.strip('"')
            stack[-1][1].set(key, value)
    if len(root) != 1 or root[0].tag != "manifest" or root[0].find("application") is None:
        raise SkillError("aapt2 xmltree: manifest o application illeggibile.")
    return root[0]


def _true(value: str | None) -> bool:
    return value in {"true", "(type 0x12)0xffffffff", "(type 0x12)0x1"}


def _check_destination(root: ET.Element, package: str, wear: bool, badging: str) -> None:
    if not wear:
        for tag, forbidden in (("uses-feature", {WATCH}), ("meta-data", {MARKER, STANDALONE})):
            for node in root.iter(tag):
                name = node.get("android:name", "")
                if name.startswith(("@", "?")) or (not name and tag == "meta-data"):
                    raise SkillError(f"APK del telefono: nome {tag} non risolto da aapt2.")
                if name in forbidden:
                    raise SkillError(f"APK del telefono con dichiarazione riservata all'orologio: {name}.")
        if re.search(rf"^\s*uses-feature(?:-not-required)?: name='{re.escape(WATCH)}'", badging, re.MULTILINE):
            raise SkillError(f"APK del telefono con feature {WATCH}.")
        return

    if WATCH not in {node.get("android:name") for node in root.findall("uses-feature")}:
        raise SkillError(f"APK orologio senza la feature {WATCH}.")
    markers = [m for m in root.findall("application/meta-data") if m.get("android:name") == MARKER]
    if len(markers) != 1 or not _true(markers[0].get("android:value")):
        raise SkillError(f"APK orologio: serve {MARKER}=true direttamente in application.")
    if package != STORE_PACKAGE:
        for node in root:
            if node.tag.startswith("uses-permission") and node.get("android:name") in {
                "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.ENFORCE_UPDATE_OWNERSHIP",
            }:
                raise SkillError(f"Permesso riservato allo Store: {node.get('android:name')}.")


def _check_single_apk(root: ET.Element, package_line: str) -> None:
    split_attributes = {"split", "android:split", "configForSplit", "android:configForSplit", "android:requiredSplitTypes"}
    split_flags = ("android:isFeatureSplit", "android:isSplitRequired")
    requires_splits = any(
        m.get("android:name") == "com.android.vending.splits.required" and _true(m.get("android:value"))
        for m in root.findall("application/meta-data")
    )
    if (
        re.search(r"\bsplit='", package_line)
        or root.find("uses-split") is not None
        or split_attributes.intersection(root.attrib)
        or any(_true(node.get(key)) for node in [root, *root.findall("application")] for key in split_flags)
        or requires_splits
    ):
        raise SkillError("APK orologio split o con dipendenze da split: serve un APK unico.")


def _badging(output: str, root: ET.Element, wear: bool) -> dict[str, Any]:
    line = next((s for s in output.splitlines() if s.startswith("package:")), "")
    fields = dict(re.findall(r"(\w+)='([^']*)'", line))
    package = fields.get("name", "")
    version = fields.get("versionName", "")
    if not package or not version.strip():
        raise SkillError("aapt2: packageName o versionName assente.")
    data: dict[str, Any] = {"packageName": package, "versionName": version}
    if wear:
        _check_single_apk(root, line)
        try:
            major = int(root.get("android:versionCodeMajor", "0"))
            code = int(fields.get("versionCode", ""))
        except ValueError as exc:
            raise SkillError("aapt2: versionCode assente o illeggibile.") from exc
        if not 0 <= code < 2**32 or not 0 <= major < 2**31 or not (major or code):
            raise SkillError("versionCode deve essere un intero positivo a 64 bit.")
        data["versionCode"] = (major << 32) | code
        levels = (("minSdk", "minSdkVersion|sdkVersion", 33), ("targetSdk", "targetSdkVersion", 35))
        for key, pattern, minimum in levels:
            level = re.search(rf"^(?:{pattern}):'(\d+)'", output, re.MULTILINE)
            if not level or int(level[1]) < minimum:
                raise SkillError(f"APK orologio: {key} deve essere almeno {minimum}.")
            data[key] = int(level[1])
    _check_destination(root, package, wear, output)
    return data


def check_abis(abis: list[str]) -> None:
    if not isinstance(abis, list) or any(not isinstance(abi, str) or abi not in ABIS for abi in abis):
        raise SkillError(f"ABI non ammesse: {abis}.")
    if abis and not ABI64.intersection(abis):
        raise SkillError("Le librerie native richiedono almeno una ABI a 64 bit.")


def _check_elf(archive: zipfile.ZipFile, entry: zipfile.ZipInfo) -> None:
    # zipalign controlla l'offset nell'APK, non i segmenti PT_LOAD del file ELF.
    error = SkillError(f"{entry.filename}: libreria ELF non valida o non allineata a 16 KB.")
    with archive.open(entry) as library:
        header = library.read(64)
        if len(header) < 52 or header[:6] not in (b"\x7fELF\x01\x01", b"\x7fELF\x02\x01"):
            raise error
        wide = header[4] == 2
        if wide and len(header) < 64:
            raise error
        offset, = struct.unpack_from("<Q" if wide else "<I", header, 32 if wide else 28)
        size, count = struct.unpack_from("<HH", header, 54 if wide else 42)
        if size != (56 if wide else 32) or offset + size * count > entry.file_size:
            raise error
        library.seek(offset)
        found = False
        for _ in range(count):
            segment = library.read(size)
            if int.from_bytes(segment[:4], "little") == 1:  # PT_LOAD
                found = True
                align = int.from_bytes(segment[-8:] if wide else segment[-4:], "little")
                if align < 16384 or align & (align - 1):
                    raise error
        if not found:
            raise error


def _check_zip(path: Path, wear: bool) -> list[str]:
    with zipfile.ZipFile(path) as archive:
        bad = archive.testzip()
        if bad:
            raise SkillError(f"Archivio APK corrotto: {bad}.")
        if not wear:
            return []
        libraries = [entry for entry in archive.infolist()
                     if entry.filename.startswith("lib/") and entry.filename.endswith(".so")]
        abis = sorted({entry.filename.split("/")[1] for entry in libraries})
        check_abis(abis)
        for entry in libraries:
            _check_elf(archive, entry)
        return abis


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def inspect_apk(path: Path, tools: Path | None = None, *, wear: bool = False) -> dict[str, Any]:
    tools = tools or build_tools_dir()
    try:
        size = path.stat().st_size
        if wear and not 1 <= size <= MAX_BYTES:
            raise SkillError("Dimensione APK orologio fuori limite: da 1 byte a 100 MiB inclusi.")
        digest = sha256_file(path)
        certs = _signers(_run(tools, "apksigner", "verify", "--print-certs", str(path)))
        badging = _run(tools, "aapt2", "dump", "badging", str(path))
        tree = _xmltree(_run(tools, "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", str(path)))
        data = _badging(badging, tree, wear)
        abis = _check_zip(path, wear)
        if wear:
            if abis:
                _run(tools, "zipalign", "-c", "-P", "16", "4", str(path))
            data["abis"] = abis
        if path.stat().st_size != size or sha256_file(path) != digest:
            raise SkillError(f"APK modificato durante la verifica: {path}.")
        return {**data, "signers": certs, "sizeBytes": size, "sha256": digest}
    except (OSError, zipfile.BadZipFile, EOFError) as exc:
        raise SkillError(f"APK illeggibile {path}: {exc}") from exc
