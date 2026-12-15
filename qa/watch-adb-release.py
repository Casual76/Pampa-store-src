"""Verifica offline degli artefatti di :app:assembleRelease. Argomento facoltativo: APK di riferimento."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


outputs = Path(__file__).resolve().parents[1] / "app/build/outputs"
apk, = (outputs / "apk/release").glob("*.apk")
size = apk.stat().st_size
print(f"{apk.name} {size} byte")
if len(sys.argv) > 1:
    before = Path(sys.argv[1]).stat().st_size
    print(f"Base {before} byte, delta {size - before:+d} byte")
mapping = outputs / "mapping/release"
retained = set()
host = None
current = None
with (mapping / "mapping.txt").open() as stream:
    for line in stream:
        if not line.startswith((" ", "#")) and " -> " in line:
            current = line.rstrip(":\n").partition(" -> ")[2]
        if "com.pampa.store.watch.adb.WatchAdbHost.<init>" in line or line.startswith("com.pampa.store.watch.adb.WatchAdbHost -> "):
            host = current
        if line.startswith(("org.bouncycastle.", "org.conscrypt.", "io.github.muntashirakon.")):
            original, _, renamed = line.rstrip(":\n").partition(" -> ")
            if original == renamed:
                retained.add(original)
removed = set((mapping / "usage.txt").read_text().splitlines())
for name in (
    "org.bouncycastle.jcajce.provider.asymmetric.RSA$Mappings",
    "org.bouncycastle.jcajce.provider.asymmetric.rsa.KeyFactorySpi",
    "io.github.muntashirakon.crypto.spake2.Spake2Context",
    "org.conscrypt.OpenSSLProvider",
    "org.conscrypt.Conscrypt",
):
    if name not in retained or name in removed:
        sys.exit(f"Classe rimossa o rinominata da R8: {name}")
    print(f"R8 OK {name}")
# Con l'ottimizzazione R8 il costruttore può essere incorporato in un'altra classe.
analyzer = shutil.which("apkanalyzer") or Path(os.environ.get("ANDROID_HOME", ".")) / "cmdline-tools/latest/bin/apkanalyzer"
if Path(analyzer).is_file():
    if not host:
        sys.exit("Costruttore di WatchAdbHost non trovato nel mapping")
    dex = subprocess.check_output([analyzer, "dex", "code", "--class", host, apk], text=True)
    for operation in ("KeyPairGenerator;->generateKeyPair(", '"X.509"', "CertificateFactory;->getInstance(",
                      "CertificateFactory;->generateCertificate(", "->getPublicKey(", "Arrays;->equals([B[B)",
                      "->verify(Ljava/security/PublicKey;)"):
        _, found, dex = dex.partition(operation)
        if not found:
            sys.exit(f"Operazione mancante nel DEX di {host}: {operation}")
    print(f"DEX OK {host} – generazione, rilettura di sistema, confronto e verifica della firma")
else:
    print("apkanalyzer non disponibile, controllo del corpo DEX saltato")
tool = shutil.which("zipalign") or Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/zipalign"
result = subprocess.run([tool, "-c", "-P", "16", "-v", "4", apk], text=True, capture_output=True)
if result.returncode:
    sys.exit(result.stdout + result.stderr)
print(result.stdout.splitlines()[-1])
failures = []
with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as temp:
    libs = [name for name in archive.namelist() if name.endswith(".so")]
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
        for library in ("spake2", "conscrypt"):
            if not any(path.startswith(f"lib/{abi}/") and library in path for path in libs):
                failures.append(f"{library} mancante per {abi}")
    for name in libs:
        so = Path(temp) / "lib.so"
        so.write_bytes(archive.read(name))
        elf = subprocess.check_output(["readelf", "-lW", so], text=True)
        loads = [line.split() for line in elf.splitlines() if line.strip().startswith("LOAD ")]
        print(name, *(load[-1] for load in loads))
        if not loads or any(int(row[-1], 0) < 16384 or (int(row[1], 0) - int(row[2], 0)) % 16384 for row in loads):
            failures.append(name)
if failures:
    sys.exit("Verificare i segmenti ELF e le ABI: " + ", ".join(failures))
