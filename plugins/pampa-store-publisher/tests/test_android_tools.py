"""Formati reali del revisore O7 e integrazione facoltativa con l'SDK Android locale."""

import os
import secrets
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from test_wear import MARKER, PACKAGE, WATCH, elf64

import android_apk
import wear_manifest

# SHA-256 dei certificati pubblici degli APK di prova, mai autorizzati in WatchTrust.
OLD = "455a097cedee1aaa94a29e70eb25e651c02dff04485b09f2615920e5bbb5aae7"
CURRENT = "82a2d1ab3bfb91e9ea2fc81bf9874cc4ca79667e5d62da9fdfe3ce9d2f4a6b66"
SDK = Path("/opt/android-sdk")
TOOLS = sorted(d for d in (SDK / "build-tools").glob("*") if all(
    (d / tool).is_file() for tool in ("aapt2", "apksigner", "zipalign")))
JARS = sorted((SDK / "platforms").glob("android-*/android.jar"))


class SignerTests(unittest.TestCase):
    def test_rotazione_usa_il_certificato_attuale_indipendentemente_dall_ordine(self):
        # apksigner verify --print-certs su wear-rot34 e wear-rotdev, 35/36 e 37.
        for new, old in (("Signer", "Signer"), ("V3.1 Signer:", "V3.0 Signer:")):
            for minimum in ("34", "33 (dev release=true)"):
                current = f"{new} (minSdkVersion={minimum}, maxSdkVersion=2147483647) certificate SHA-256 digest: {CURRENT}\n"
                previous = f"{old} (minSdkVersion=24, maxSdkVersion=33) certificate SHA-256 digest: {OLD}\n"
                for output in (current + previous, previous + current):
                    with self.subTest(output=output):
                        signers = android_apk._signers(output)
                        self.assertEqual([CURRENT], signers)
                        with patch.object(wear_manifest, "RELEASE_SIGNER", CURRENT):
                            wear_manifest._check_signers(signers)
                        with patch.object(wear_manifest, "RELEASE_SIGNER", OLD), self.assertRaisesRegex(
                                android_apk.SkillError, "WatchTrust"):
                            wear_manifest._check_signers(signers)

    def test_timbro_di_origine_escluso_e_firmatari_contemporanei_distinti(self):
        stamp = f"Source Stamp Signer certificate SHA-256 digest: {OLD}\n"
        signer = f"V2 Signer #1: certificate SHA-256 digest: {CURRENT}\n"
        self.assertEqual([CURRENT], android_apk._signers(stamp + signer))
        with self.assertRaises(android_apk.SkillError):
            android_apk._signers(stamp)
        pair = signer + signer.replace("#1", "#2").replace(CURRENT, OLD)
        with self.assertRaisesRegex(android_apk.SkillError, "WatchTrust"):
            wear_manifest._check_signers(android_apk._signers(pair))
        with self.assertRaises(android_apk.SkillError):
            android_apk._signers(signer + signer.replace(CURRENT, "???"))


@unittest.skipUnless(TOOLS and shutil.which("java"), "Build Tools o Java assenti")
class AndroidIntegrationTests(unittest.TestCase):
    @unittest.skipUnless(JARS and shutil.which("keytool"), "android.jar o keytool assente")
    def test_apk_minimo_firmato_con_libreria_allineata(self):
        # Come mk.sh del revisore, con firma usa e getta nella sola cartella temporanea.
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            tools = TOOLS[-1]

            def run(*args, **kwargs):
                subprocess.run(args, cwd=work, capture_output=True, check=True, timeout=120, **kwargs)

            (work / "AndroidManifest.xml").write_text(f"""
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PACKAGE}"
          android:versionCode="80" android:versionName="1.8">
  <uses-feature android:name="{WATCH}" android:required="true"/>
  <application><meta-data android:name="{MARKER}" android:value="true"/></application>
</manifest>""", encoding="utf-8")
            run(tools / "aapt2", "link", "-o", "raw.apk", "-I", JARS[-1], "--manifest", "AndroidManifest.xml",
                "--min-sdk-version", "33", "--target-sdk-version", "36")
            with ZipFile(work / "raw.apk", "a") as archive:
                archive.writestr("lib/arm64-v8a/libprova.so", elf64())
            run(tools / "zipalign", "-P", "16", "4", "raw.apk", "aligned.apk")
            env = dict(os.environ, TEMP_PASS=secrets.token_hex(16))
            run("keytool", "-genkeypair", "-keystore", "test.p12", "-alias", "test", "-keyalg", "EC",
                "-dname", "CN=Prova", "-storepass:env", "TEMP_PASS", env=env)
            run(tools / "apksigner", "sign", "--ks", "test.p12", "--ks-pass", "env:TEMP_PASS",
                "--out", "wear.apk", "aligned.apk", env=env)
            for version in TOOLS:
                with self.subTest(version=version.name):
                    info = android_apk.inspect_apk(work / "wear.apk", version, wear=True)
                    self.assertEqual(["arm64-v8a"], info["abis"])
                    self.assertEqual(PACKAGE, info["packageName"])
                    self.assertEqual(80, info["versionCode"])
                    self.assertEqual(1, len(info["signers"]))

    @unittest.skipUnless(os.getenv("PAMPA_TEST_APKS"), "APK del revisore O7 non forniti")
    def test_apk_originali_del_revisore(self):
        root = Path(os.environ["PAMPA_TEST_APKS"])
        tools = TOOLS[-1]
        for name, signers in (("wear-v12", [OLD]), ("wear-v23", [OLD]), ("wear-2signers", [OLD, CURRENT]),
                              ("wear-rot", [CURRENT]), ("wear-rot31", [CURRENT]), ("wear-rot34", [CURRENT]),
                              ("wear-rotdev", [CURRENT]), ("lib16", [OLD])):
            with self.subTest(apk=name):
                info = android_apk.inspect_apk(root / (name + ".apk"), tools, wear=True)
                self.assertEqual(signers, info["signers"])
        for name, reason in (("v-split", "split"), ("v-usessplit", "split"), ("v-splitreq", "split"),
                             ("v-reqfalse", "required|obbligatori"), ("v-forge", "xmlstrings.*più righe"), ("lib32", "64 bit"),
                             ("lib4", "16 KB"), ("mis3", "zipalign")):
            with self.subTest(apk=name), self.assertRaisesRegex(android_apk.SkillError, reason):
                android_apk.inspect_apk(root / (name + ".apk"), tools, wear=True)
