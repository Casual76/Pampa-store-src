"""Verifica degli APK firmati. Nessun dato di fiducia proviene dal manifest remoto."""

from __future__ import annotations

import hashlib
import os
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
import zlib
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


def build_tools_dir(configured: str = "", *, from_mcp: bool = False) -> Path:
    """MCP può scegliere la versione, ma solo dentro l'SDK configurato dal server."""
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk and sys.platform == "win32" and os.getenv("LOCALAPPDATA"):
        sdk = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk"
    root = Path(sdk or "/opt/android-sdk").expanduser().resolve() / "build-tools"
    version = re.compile(r"[0-9]+(?:\.[0-9]+)*")
    if configured:
        tools = Path(configured).expanduser().resolve()
    else:
        versions = [d for d in root.glob("*") if d.is_dir() and version.fullmatch(d.name)]
        if not versions:
            raise SkillError(f"Build Tools assenti in {root}. Specificare --build-tools.")
        tools = max(versions, key=lambda d: tuple(map(int, d.name.split(".")))).resolve()

    if from_mcp and tools.parent != root:
        raise SkillError(f"Per MCP i Build Tools devono trovarsi in {root}.")
    if tools.parent.name != "build-tools" or not version.fullmatch(tools.name):
        raise SkillError("Specificare la cartella dei Build Tools build-tools/<versione>.")
    windows = sys.platform == "win32"
    binaries = ("aapt2.exe", "zipalign.exe") if windows else ("aapt2", "zipalign", "apksigner")
    for name in (*binaries, "lib/apksigner.jar", "source.properties"):
        path = tools / name
        if not path.is_file() or path.resolve() != path or (name in binaries and not os.access(path, os.X_OK)):
            raise SkillError(f"Build Tools incompleti o non validi: {path}.")
    try:
        properties = (tools / "source.properties").read_text(encoding="utf-8").splitlines()
    except (OSError, UnicodeError) as exc:
        raise SkillError(f"Build Tools illeggibili in {tools}: {exc}") from exc
    if f"Pkg.Revision={tools.name}" not in properties:
        raise SkillError(f"Versione dei Build Tools non corrispondente a {tools.name}.")
    return tools


def _run(tools: Path, name: str, *args: str) -> str:
    if sys.platform == "win32" and name == "apksigner":
        # Evita l'espansione di %VAR% e ^ da parte di cmd.exe tramite apksigner.bat.
        home = os.getenv("JAVA_HOME")
        java = str(Path(home) / "bin/java.exe") if home else "java.exe"
        command = [java, "-jar", str(tools / "lib/apksigner.jar"), *args]
    else:
        suffix = ".exe" if sys.platform == "win32" else ""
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
    """Legge tutti i firmatari correnti, distinguendo la rotazione dalle firme simultanee."""
    cert = re.compile(
        r"(?:V[\d.]+ )?Signer(?: #\d+)?:?"
        r"(?: \(minSdkVersion=(\d+)(?: \(dev release=(?:true|false)\))?, maxSdkVersion=(\d+)\))?"
        r" certificate SHA-256 digest:\s*([0-9a-fA-F]{64})"
    )
    signers = []
    for line in output.splitlines():
        line = line.strip()
        if "certificate SHA-256 digest:" not in line or "Signer" not in line:
            continue
        if line.startswith("Source Stamp Signer"):
            continue  # Il timbro di origine è indipendente dai certificati di firma dell'APK.
        match = cert.fullmatch(line)
        if not match:
            raise SkillError("apksigner: impronta del firmatario illeggibile.")
        minimum, maximum, digest = match.groups()
        if maximum and int(minimum) > int(maximum):
            raise SkillError("apksigner: intervallo SDK del firmatario non valido.")
        signers.append((int(maximum) if maximum else None, digest.lower()))
    if not signers:
        raise SkillError("apksigner: nessun certificato SHA-256 del firmatario.")
    # In v3.1 la chiave corrente copre gli SDK più recenti. L'ordine delle righe non è significativo.
    if any(limit is None for limit, _ in signers) and any(limit is not None for limit, _ in signers):
        raise SkillError("apksigner: intervalli SDK dei firmatari ambigui.")
    latest = max((limit for limit, _ in signers if limit is not None), default=None)
    return sorted(digest for limit, digest in signers if limit == latest)


def _check_xml_strings(dump: str) -> None:
    # xmltree non protegge gli a capo negli attributi. Il conteggio indipendente di xmlstrings
    # impedisce che una riga di continuazione venga scambiata per un elemento del manifest.
    lines = dump.splitlines()
    count = re.search(r", (\d+) entries\b", lines[0]) if lines else None
    if not count or len(lines) - 1 != int(count[1]) or any(
        not line.startswith(f"String #{index} :") for index, line in enumerate(lines[1:])
    ):
        raise SkillError("aapt2 xmlstrings: stringhe del manifest illeggibili o su più righe.")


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
            key, separator, text = stripped[3:].partition("=")
            value, raw, original = text.partition(" (Raw: ")
            if (not separator or not value or len(line) - len(stripped) != stack[-1][0] + 2
                    or (value.startswith('"') and not value.endswith('"'))
                    or (raw and not original.endswith(")"))):
                raise SkillError("aapt2 xmltree: attributo incompleto o su più righe.")
            key = key.split("(")[0].strip().replace("http://schemas.android.com/apk/res/android:", "android:")
            value = value.strip()
            if key == "android:name":
                value = value.strip('"')
            stack[-1][1].set(key, value)
        elif stripped and not stripped.startswith("N: "):
            raise SkillError("aapt2 xmltree: riga di continuazione imprevista.")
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

    features = [node for node in root.findall("uses-feature") if node.get("android:name") == WATCH]
    if not features:
        raise SkillError(f"APK orologio senza la feature {WATCH}.")
    if any(not _true(node.get("android:required", "true")) for node in features):
        raise SkillError(f"APK orologio: la feature {WATCH} deve essere obbligatoria (required=true).")
    markers = [m for m in root.findall("application/meta-data") if m.get("android:name") == MARKER]
    if len(markers) != 1 or not _true(markers[0].get("android:value")):
        raise SkillError(f"APK orologio: serve {MARKER}=true direttamente in application.")
    if package != STORE_PACKAGE:
        for node in root:
            if node.tag.startswith("uses-permission") and node.get("android:name") in {
                "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.ENFORCE_UPDATE_OWNERSHIP",
                "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION", "android.permission.INSTALL_PACKAGES",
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
    try:
        major = int(root.get("android:versionCodeMajor", "0"))
        code = int(fields.get("versionCode", ""))
    except ValueError as exc:
        if wear:
            raise SkillError("aapt2: versionCode assente o illeggibile.") from exc
    else:
        if 0 <= code < 2**32 and 0 <= major < 2**31 and (major or code):
            data["versionCode"] = (major << 32) | code
        elif wear:
            raise SkillError("versionCode deve essere un intero positivo a 64 bit.")
    if wear:
        _check_single_apk(root, line)
        levels = (("minSdk", "minSdkVersion|sdkVersion", 33), ("targetSdk", "targetSdkVersion", 35))
        for key, pattern, minimum in levels:
            level = re.search(rf"^(?:{pattern}):'(\d+)'", output, re.MULTILINE)
            if not level or int(level[1]) < minimum:
                raise SkillError(f"APK orologio: {key} deve essere almeno {minimum}.")
            data[key] = int(level[1])
    _check_destination(root, package, wear, output)
    return data


def phone_version_code(path: Path, configured: str, *, from_mcp: bool) -> int | None:
    # Il solo telefono si può pubblicare anche senza SDK.
    with zipfile.ZipFile(path) as archive:
        if "AndroidManifest.xml" not in archive.namelist():
            return None
    try:
        tools = build_tools_dir(configured, from_mcp=from_mcp)
        badging = _run(tools, "aapt2", "dump", "badging", str(path))
        tree = _xmltree(_run(tools, "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", str(path)))
        return _badging(badging, tree, wear=False).get("versionCode")
    except (OSError, SkillError):
        return None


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


def _check_delivery_code(archive: zipfile.ZipFile) -> None:
    # Indizi diretti anche nei DEX secondari. I worker e i receiver generici sono leciti.
    # Solo l'apertura di una sessione d'installazione è consegna: play-services-wearable cita
    # PackageInstaller e le sessioni in sola lettura ($SessionInfo, $SessionCallback) senza installare.
    markers = (
        b"Landroid/content/pm/PackageInstaller$Session;", b"Landroid/content/pm/PackageInstaller$SessionParams;",
        b"setRequestUpdateOwnership", b"relinquishUpdateOwnership",
        b"Lio/github/muntashirakon/adb/", b"_adb-tls-pairing._tcp", b"_adb-tls-connect._tcp",
        b"/WatchSelfUpdateWorker;", b"/WatchInstallResultReceiver;",
        b"/WatchPackageReplacedReceiver;", b"/WatchUpdateActionReceiver;",
    )
    overlap = max(map(len, markers)) - 1
    for entry in archive.infolist():
        if not re.fullmatch(r"classes[0-9]*\.dex", entry.filename):
            continue
        with archive.open(entry) as stream:
            tail = b""
            while chunk := stream.read(1024 * 1024):
                block = tail + chunk
                for marker in markers:
                    if marker in block:
                        raise SkillError(f"Codice di consegna riservato allo Store in {entry.filename}: {marker.decode()}.")
                tail = block[-overlap:]


def _check_zip(path: Path, wear: bool, package: str) -> list[str]:
    with zipfile.ZipFile(path) as archive:
        bad = archive.testzip()
        if bad:
            raise SkillError(f"Archivio APK corrotto: {bad}.")
        if not wear:
            return []
        if package != STORE_PACKAGE:
            _check_delivery_code(archive)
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
        manifest = ("--file", "AndroidManifest.xml", str(path))
        _check_xml_strings(_run(tools, "aapt2", "dump", "xmlstrings", *manifest))
        tree = _xmltree(_run(tools, "aapt2", "dump", "xmltree", *manifest))
        data = _badging(badging, tree, wear)
        abis = _check_zip(path, wear, data["packageName"])
        if wear:
            if abis:
                _run(tools, "zipalign", "-c", "-P", "16", "4", str(path))
            data["abis"] = abis
        if path.stat().st_size != size or sha256_file(path) != digest:
            raise SkillError(f"APK modificato durante la verifica: {path}.")
        return {**data, "signers": certs, "sizeBytes": size, "sha256": digest}
    except SkillError:
        raise
    except (OSError, zipfile.BadZipFile, EOFError, zlib.error, RuntimeError) as exc:
        raise SkillError(f"APK illeggibile {path}: {exc}") from exc
