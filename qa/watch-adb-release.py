"""Verifica offline della release di :app e della variante minificata di collaudo."""
import argparse
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


outputs = Path(__file__).resolve().parents[1] / "app/build/outputs"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("base", nargs="?", type=Path, help="APK di riferimento per la misura")
parser.add_argument("--apk", type=Path, help="APK da verificare (obbligatorio se ne esiste più di uno)")
parser.add_argument("--mapping", type=Path, default=outputs / "mapping/release", help="cartella mapping e usage di R8")
parser.add_argument("--qa", action="store_true", help="richiedi ID .debug e catalogo locale di collaudo")
parser.add_argument("--senza-dex", action="store_true", help="solo diagnostica, non convalida B1")
args = parser.parse_args()
apk = args.apk
if apk is None:
    candidates = sorted((outputs / "apk/release").glob("*.apk"))
    if len(candidates) != 1:
        parser.error(f"Trovati {len(candidates)} APK, specificare --apk")
    apk = candidates[0]
if not apk.is_file():
    parser.error(f"APK mancante: {apk}")
size = apk.stat().st_size
print(f"{apk.name} {size} byte")
if args.base:
    before = args.base.stat().st_size
    print(f"Base {before} byte, delta {size - before:+d} byte")
sdk = Path(os.environ.get("ANDROID_HOME", "."))
analyzer = shutil.which("apkanalyzer") or sdk / "cmdline-tools/latest/bin/apkanalyzer"
if not args.senza_dex and not Path(analyzer).is_file():
    sys.exit("Serve apkanalyzer per B1. Solo per diagnostica usare --senza-dex.")

retained = set()
# R8 può incorporare la funzione in una classe diversa o unirne più di una.
targets = {
    "com.pampa.store.watch.adb.WatchAdbHost": "<init>",
    "com.pampa.store.watch.adb.LibAdbSession": "upgrade",
    "io.github.muntashirakon.adb.AdbPairingKt": "pairWatch",
}
classes = {name: set() for name in targets}
current = None
with (args.mapping / "mapping.txt").open() as stream:
    for line in stream:
        if not line.startswith((" ", "#")) and " -> " in line:
            original, _, current = line.rstrip(":\n").partition(" -> ")
            if original.startswith("org.conscrypt."):
                sys.exit(f"Conscrypt ancora incluso: {original}")
            if original == current:
                retained.add(original)
            if original in classes:
                classes[original].add(current)
        elif "WatchAdbHost.<init>(" in line or "LibAdbSession.upgrade(" in line or "AdbPairingKt.pairWatch(" in line:
            for name, method in targets.items():
                if f"{name}.{method}(" in line:
                    classes[name].add(current)
removed = set((args.mapping / "usage.txt").read_text().splitlines())
for name in (
    "org.bouncycastle.jcajce.provider.asymmetric.RSA$Mappings",
    "org.bouncycastle.jcajce.provider.asymmetric.rsa.KeyFactorySpi",
    "io.github.muntashirakon.crypto.spake2.Spake2Context",
):
    if name not in retained or name in removed:
        sys.exit(f"Classe rimossa o rinominata da R8: {name}")
    print(f"R8 OK {name}")


def dex_code(name):
    return subprocess.check_output([analyzer, "dex", "code", "--class", name, apk], text=True)


def expand_exporter(method):
    # Per minSdk < 31 R8 può spostare l'API in un metodo sintetico. Segui solo
    # l'invocazione effettiva del pairing, fino al metodo con quella precisa firma.
    pattern = r"invoke-static(?:/range)? .*?, L([^;]+);->(\S+\(Ljavax/net/ssl/SSLSocket;\)\[B)"

    def expand(match):
        name, signature = match.groups()
        owner = name.replace("/", ".")
        for body in dex_code(owner).split(".end method"):
            if re.search(r"^\.method .* " + re.escape(signature) + r"$", body, re.MULTILINE):
                return body
        return match.group()

    return re.sub(pattern, expand, method)


def check_dex(owner, operations):
    for name in sorted(classes[owner]):
        for body in dex_code(name).split(".end method"):
            if targets[owner] == "pairWatch":
                if "Spake2Context;" not in body:
                    continue
                body = expand_exporter(body)
            for operation in operations:
                _, found, body = body.partition(operation)
                if not found:
                    break
            else:
                print(f"DEX OK {name} – {owner}.{targets[owner]}")
                return
    sys.exit(f"Sequenza mancante nel DEX di {owner}: {operations}")


if args.senza_dex:
    print("Solo diagnostica, controllo DEX e variante disattivato esplicitamente")
else:
    package = subprocess.check_output([analyzer, "manifest", "application-id", apk], text=True).strip()
    if package != ("com.pampa.store.debug" if args.qa else "com.pampa.store"):
        sys.exit(f"Variante inattesa: {package}. Per la release di collaudo serve --qa.")
    with zipfile.ZipFile(apk) as archive:
        local = any(b"watch-catalog.json" in archive.read(name) for name in archive.namelist() if name.endswith(".dex"))
    if local != args.qa:
        sys.exit("Catalogo locale non coerente con la variante")
    print(f"Variante OK {package}, catalogo locale: {local}")
    check_dex("com.pampa.store.watch.adb.WatchAdbHost", (
        "KeyPairGenerator;->generateKeyPair(", '"X.509"', "CertificateFactory;->getInstance(",
        "CertificateFactory;->generateCertificate(", "->getPublicKey(", "Arrays;->equals([B[B)",
        "->verify(Ljava/security/PublicKey;)",
    ))
    check_dex("com.pampa.store.watch.adb.LibAdbSession", (
        '"TLSv1.3"', "SSLContext;->getInstance(", "->setEnabledProtocols(", "->startHandshake(",
    ))
    check_dex("io.github.muntashirakon.adb.AdbPairingKt", (
        "0x40", r"adb-label\u0000", "Landroid/net/ssl/SSLSockets;->exportKeyingMaterial(", "Spake2Context;",
    ))

tool = shutil.which("zipalign") or sdk / "build-tools/36.0.0/zipalign"
result = subprocess.run([tool, "-c", "-P", "16", "-v", "4", apk], text=True, capture_output=True)
if result.returncode:
    sys.exit(result.stdout + result.stderr)
print(result.stdout.splitlines()[-1])
failures = []
with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as temp:
    libs = [name for name in archive.namelist() if name.endswith(".so")]
    failures.extend(path for path in libs if "conscrypt" in path.lower())
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
        if f"lib/{abi}/libspake2.so" not in libs:
            failures.append(f"SPAKE2 mancante per {abi}")
    for name in libs:
        so = Path(temp) / "lib.so"
        so.write_bytes(archive.read(name))
        elf = subprocess.check_output(["readelf", "-lW", so], text=True)
        loads = [line.split() for line in elf.splitlines() if line.strip().startswith("LOAD ")]
        print(name, *(load[-1] for load in loads))
        if not loads or any(int(row[-1], 0) < 16384 or (int(row[1], 0) - int(row[2], 0)) % 16384 for row in loads):
            failures.append(name)
if failures:
    sys.exit("Verificare le librerie, i segmenti ELF e le ABI: " + ", ".join(failures))
