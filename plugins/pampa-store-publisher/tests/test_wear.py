"""Contratto orologio §2–3. APK e Build Tools simulati, nessun accesso a GitHub."""

import hashlib
import io
import json
import os
import re
import struct
import sys
import tempfile
import unittest
import zlib
from contextlib import ExitStack
from pathlib import Path
from subprocess import CompletedProcess
from unittest.mock import patch
from zipfile import ZipFile

PLUGIN = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PLUGIN / "mcp"))

import android_apk
import publisher
import store_tools


TRUST = PLUGIN.parents[1] / "wear-protocol/src/main/kotlin/com/pampa/store/wear/protocol/WatchTrust.kt"
PIN = re.search(r'const val PAMPA = "([0-9a-f]{64})"', TRUST.read_text(encoding="utf-8")).group(1)
PACKAGE = "dev.pampa.fluidify"
WATCH = "android.hardware.type.watch"
MARKER = "com.pampa.store.WEAR_APK"
STANDALONE = "com.google.android.wearable.standalone"
ANDROID = "http://schemas.android.com/apk/res/android"
FEATURE = f"""      E: uses-feature (line=11)
        A: {ANDROID}:name(0x01010003)="{WATCH}" (Raw: "{WATCH}")
"""
META = f"""          E: meta-data (line=23)
            A: {ANDROID}:name(0x01010003)="{MARKER}" (Raw: "{MARKER}")
            A: {ANDROID}:value(0x01010024)=true
"""
ROOT = f"""N: android={ANDROID} (line=2)
  E: manifest (line=2)
"""
APPLICATION = "      E: application (line=13)\n"
PHONE_TREE = ROOT + APPLICATION
WEAR_TREE = ROOT + FEATURE + APPLICATION + META
PHONE_BADGING = f"package: name='{PACKAGE}' versionCode='30' versionName='2.0'\n"
WEAR_BADGING = (
    f"package: name='{PACKAGE}' versionCode='80' versionName='1.8-beta.2'\n"
    "minSdkVersion:'33'\ntargetSdkVersion:'35'\n"
)
STRINGS = "String pool of 1 unique UTF-16 non-sorted strings, 1 entries and 0 styles using 32 bytes:\nString #0 : x\n"
CERT = f"Signer #1 certificate SHA-256 digest: {PIN}\n"
REPOSITORY = {"repoOwner": "Casual76", "repoName": "Fluidify", "manifestPath": "manifest.json"}


def elf64(alignment=16384):
    # Un solo segmento PT_LOAD.
    header = bytearray(120)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<Q", header, 32, 64)
    struct.pack_into("<HH", header, 54, 56, 1)
    struct.pack_into("<I", header, 64, 1)
    struct.pack_into("<Q", header, 112, alignment)
    return header


def previous(code, sha="aa" * 32):
    return {
        "version": f"1.{code}", "versionCode": code, "minSdk": 33, "targetSdk": 35, "abis": [],
        "releaseTag": f"stable-fluidify-v1.{code}", "apkAsset": f"fluidify-wear-1.{code}.apk",
        "sha256": sha, "sizeBytes": 1000, "releaseDate": "2026-01-01", "changelog": "Prima",
    }


class WearPublisherTests(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.phone = self.root / "phone.apk"
        self.watch = self.root / "wear.apk"
        for path in (self.phone, self.watch):
            with ZipFile(path, "w") as archive:
                archive.writestr("AndroidManifest.xml", path.name)
        with ZipFile(self.phone, "a") as archive:
            archive.writestr("META-INF/MANIFEST.MF", "")
            archive.writestr("META-INF/CERT.EC", "")
        stack.enter_context(patch.dict(os.environ, ANDROID_HOME=str(self.root)))
        self.tools = self.root / "build-tools" / "37.0.0"
        self.tools.mkdir(parents=True)
        (self.tools / "source.properties").write_text("Pkg.Revision=37.0.0")
        (self.tools / "lib").mkdir()
        (self.tools / "lib/apksigner.jar").touch()
        for tool in ("aapt2", "apksigner", "zipalign"):
            suffix = (".bat" if tool == "apksigner" else ".exe") if os.name == "nt" else ""
            binary = self.tools / (tool + suffix)
            binary.touch()
            binary.chmod(0o755)
        self.outputs = {
            self.phone: {"badging": PHONE_BADGING, "xmltree": PHONE_TREE, "verify": CERT},
            self.watch: {
                "badging": WEAR_BADGING, "xmltree": WEAR_TREE,
                "verify": f"V2 Signer: certificate SHA-256 digest: {PIN.upper()}\n",
            },
        }
        self.params = {
            "repoRoot": str(self.root), "repoOwner": "Casual76", "repoName": "Fluidify",
            "apkPath": str(self.phone), "wearApk": str(self.watch), "buildTools": str(self.tools),
            "channel": "stable", "version": "2.0", "changelog": "Novità",
        }
        self.app = {
            "id": "fluidify", "packageName": PACKAGE, "name": "Fluidify", "description": "Musica",
            "repository": REPOSITORY.copy(),
        }
        self.index = {"apps": [], "storeReleases": {}}
        self.commands = []
        self.failure = None

        def mock(name, **kwargs):
            return stack.enter_context(patch.object(publisher, name, **kwargs))

        self.network = mock("github_request", side_effect=AssertionError("GitHub non previsto"))
        mock("load_app_manifest", return_value=({"app": self.app}, "sha-app"))
        mock("load_store_manifest", return_value=(self.index, "sha-index"))
        mock("get_repository_default_branch", return_value="master")
        mock("inspect_source_preflight", return_value={"ready": True, "commitSha": "abc"})
        mock("resolve_token", return_value=None)
        self.exists = mock("find_release", return_value=None)
        mock("today_string", return_value="2026-12-15")
        stack.enter_context(patch("subprocess.run", side_effect=self.run_tool))

    def run_tool(self, args, **kwargs):
        tool, *options = map(str, args)
        if Path(tool).stem == "java":
            self.assertEqual(["-jar", str(self.tools / "lib/apksigner.jar")], options[:2])
            tool, options = self.tools / "apksigner", options[2:]
        self.assertEqual(self.tools, Path(tool).parent)
        self.commands.append((Path(tool).stem, options))
        path = next(p for p in self.outputs if str(p) in options)
        if Path(tool).stem == "aapt2":
            self.assertEqual("dump", options[0])
            action = options[1]
            if action in ("xmltree", "xmlstrings"):
                self.assertIn("--file", options)
                self.assertIn("AndroidManifest.xml", options)
        elif Path(tool).stem == "apksigner":
            self.assertEqual(["verify", "--print-certs"], options[:2])
            action = "verify"
        else:
            self.assertEqual("zipalign", Path(tool).stem)
            self.assertEqual(["-c", "-P", "16", "4"], options[:-1])
            action = "zipalign"
        if self.failure == (path, action):
            return CompletedProcess(args, 1, "", "verifica fallita")
        default = STRINGS if action == "xmlstrings" else ""
        return CompletedProcess(args, 0, self.outputs[path].get(action, default), "")

    def plan(self, **overrides):
        result = publisher.publish_from_params({**self.params, **overrides})
        self.assertEqual("dry-run", result["mode"])
        self.network.assert_not_called()
        return result

    def section(self, **overrides):
        return self.plan(**overrides)["appManifestPreview"]["app"]["wear"]

    def reject(self, reason, **overrides):
        with self.assertRaisesRegex(publisher.SkillError, reason):
            self.plan(**overrides)
        self.network.assert_not_called()

    def set_versions(self, **versions):
        self.app["wear"] = {"packageName": PACKAGE, "signers": [PIN], "history": [], **versions}

    def test_dry_run_predefinito_legge_i_due_apk_e_scrive_solo_il_json_previsto(self):
        plan = self.plan()
        self.assertNotIn("wear", self.app)
        self.assertTrue(plan["checks"])
        self.assertEqual(8, len(self.commands))
        self.assertEqual("stable-fluidify-v2.0", plan["releaseTag"])
        self.assertEqual({
            "packageName": PACKAGE, "signers": [PIN], "history": [],
            "stable": {
                "version": "1.8-beta.2", "versionCode": 80, "minSdk": 33, "targetSdk": 35,
                "abis": [], "apkAsset": "fluidify-wear-1.8-beta.2.apk", "releaseTag": plan["releaseTag"],
                "sizeBytes": self.watch.stat().st_size, "sha256": hashlib.sha256(self.watch.read_bytes()).hexdigest(),
                "releaseDate": "2026-12-15", "changelog": "Novità",
            },
        }, plan["appManifestPreview"]["app"]["wear"])
        self.assertEqual("fluidify-2.0.apk", plan["apk"]["assetName"])
        self.assertTrue(store_tools.validate_pampa_store_manifest({"jsonContent": plan["appManifestPreview"]})["valid"])

    def test_codice_del_telefono_con_e_senza_orologio(self):
        tree = PHONE_TREE.replace(ROOT, ROOT + "    A: android:versionCodeMajor=1\n")
        with patch.dict(self.outputs[self.phone], xmltree=tree):
            for wear in ("", str(self.watch)):
                app = self.plan(wearApk=wear, dryRun=True)["appManifestPreview"]["app"]
                self.assertEqual(2**32 + 30, app["stable"]["versionCode"])
                self.assertEqual(app["stable"], app["beta"])

    def test_un_codice_piu_basso_di_quello_pubblicato_si_ferma(self):
        for channel in ("stable", "beta"):
            published = {"app": {"stable": {"version": "1.0"}, channel: {"version": "1.0", "versionCode": 31}}}
            with self.subTest(channel), patch.object(publisher, "load_app_manifest", return_value=(published, "sha")):
                with self.assertRaisesRegex(publisher.SkillError, "più basso"):
                    self.plan(wearApk="", dryRun=True)

    def test_codice_del_telefono_facoltativo(self):
        with patch.dict(self.outputs[self.phone], badging=PHONE_BADGING.replace("'30'", "''")):
            self.assertNotIn("versionCode", self.plan()["appManifestPreview"]["app"]["stable"])
        self.failure = (self.phone, "badging")
        app = self.plan(wearApk="", dryRun=True)["appManifestPreview"]["app"]
        self.assertNotIn("versionCode", app["stable"])

    def test_cli_mcp_flag_esplicito_e_schema(self):
        props = publisher.PUBLISH_TOOL_INPUT_SCHEMA["properties"]
        for key in ("wearApk", "apkPath", "buildTools", "publish", "dryRun"):
            self.assertIn(key, props)
        args = ["publish", "--channel", "beta", "--apk-path", str(self.phone), "--wear-apk", str(self.watch)]
        parser = publisher.build_parser()
        resolve = publisher.resolve_dry_run
        self.assertTrue(resolve(parser.parse_args(args)))
        self.assertTrue(resolve(parser.parse_args(args + ["--dry-run"])))
        self.assertFalse(resolve(parser.parse_args(args + ["--publish"])))
        self.assertFalse(publisher.build_publish_namespace({**self.params, "publish": True}).dry_run)
        self.assertTrue(resolve(publisher.build_publish_namespace(self.params)))
        for live, dry in (("true", "off"), (" yes ", 0), (1, "false")):
            ns = publisher.build_publish_namespace({**self.params, "publish": live, "dryRun": dry})
            self.assertFalse(resolve(ns))
        for flags in ({"publish": "on", "dryRun": 1}, {"publish": False, "dryRun": "0"},
                      {"publish": True, "dryRun": True}, {"dryRun": False}, {"dryRun": "false"}):
            with self.subTest(flags=flags), self.assertRaises(publisher.SkillError):
                publisher.build_publish_namespace({**self.params, **flags})

    def test_solo_telefono_pubblica_come_prima_senza_flag(self):
        # Gli altri orchestratori usano già il publisher: senza wearApk il comportamento non cambia.
        args = ["publish", "--channel", "beta", "--apk-path", str(self.phone)]
        parser = publisher.build_parser()
        resolve = publisher.resolve_dry_run
        self.assertFalse(resolve(parser.parse_args(args)))
        self.assertTrue(resolve(parser.parse_args(args + ["--dry-run"])))
        phone = {key: value for key, value in self.params.items() if key != "wearApk"}
        self.assertFalse(resolve(publisher.build_publish_namespace(phone)))
        self.assertFalse(resolve(publisher.build_publish_namespace({**phone, "dryRun": False})))
        self.assertTrue(resolve(publisher.build_publish_namespace({**phone, "dryRun": True})))

    def test_cli_stampa_il_piano_senza_scritture_ne_build(self):
        argv = [
            "publisher.py", "publish", "--channel", "beta", "--repo-root", str(self.root),
            "--repo-owner", "Casual76", "--repo-name", "Fluidify", "--apk-path", str(self.phone),
            "--wear-apk", str(self.watch), "--build-tools", str(self.tools),
        ]
        with patch.object(sys, "argv", argv), patch.object(sys, "stdout", io.StringIO()) as stdout:
            self.assertEqual(0, publisher.main())
        plan = json.loads(stdout.getvalue())
        self.assertEqual("dry-run", plan["mode"])
        self.assertTrue(plan["checks"])
        self.assertEqual("2.0", plan["version"])
        section = plan["appManifestPreview"]["app"]["wear"]
        self.assertNotIn("stable", section)
        self.assertEqual(section["beta"]["apkAsset"], plan["wearApk"]["assetName"])
        self.exists.assert_called_once_with(owner="Casual76", repo="Fluidify", tag="beta-fluidify-v2.0", token=None)
        self.network.assert_not_called()

    def test_scelta_build_tools_e_formato_firma_v3(self):
        for version in ("9.0.0", "36.0.2", "38.0.0-rc1"):
            (self.tools.parent / version).mkdir()
        with patch.dict(os.environ, ANDROID_HOME=str(self.root)), patch.dict(
            self.outputs[self.watch], verify=f"V3.0 Signer: certificate SHA-256 digest: {PIN}\n"
        ):
            self.assertEqual([PIN], self.section(buildTools="", dryRun=True)["signers"])

    def test_errore_aapt2_blocca_il_piano_per_entrambi_gli_apk(self):
        for apk in self.outputs:
            for action in ("badging", "xmltree", "xmlstrings"):
                with self.subTest(apk=apk.name, action=action):
                    self.failure = apk, action
                    self.reject("aapt2")

    def test_telefono_obbligatorio_e_tag_immutabile(self):
        self.reject("apkPath|apk-path", apkPath="")
        self.exists.return_value = {"tag_name": "stable-fluidify-v2.0"}
        self.reject("tag", force=True)

    def test_asset_distinti_anche_con_versioni_diverse(self):
        with patch.dict(self.outputs[self.phone], badging=PHONE_BADGING.replace("2.0", "wear-1.8-beta.2")):
            self.reject("asset", version="")

    def test_canali_indipendenti_e_storico_senza_duplicati(self):
        self.set_versions(stable=previous(40), beta=previous(72), history=[previous(30)])
        stable = self.section()
        self.assertEqual(previous(72), stable["beta"])
        self.assertEqual([previous(40), previous(30)], stable["history"])
        beta = self.section(channel="beta")
        self.assertEqual(previous(40), beta["stable"])
        self.assertEqual("beta-fluidify-v2.0", beta["beta"]["releaseTag"])
        self.assertEqual([previous(72), previous(30)], beta["history"])
        self.app["wear"]["history"].insert(0, previous(40))
        self.assertEqual(stable, self.section())

    def test_store_solo_nell_indice(self):
        self.app.update(id="pampa-store", packageName="com.pampa.store", repository={
            **REPOSITORY, "repoName": "Pampa-store",
        })
        for out in self.outputs.values():
            out["badging"] = out["badging"].replace(PACKAGE, "com.pampa.store")
        self.index["storeReleases"]["wear"] = {
            "packageName": "com.pampa.store", "signers": [PIN], "stable": previous(50), "history": [],
        }
        permission = '      E: uses-permission\n        A: android:name="android.permission.REQUEST_INSTALL_PACKAGES"\n'
        with patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE.replace(ROOT, ROOT + permission)):
            plan = self.plan(repoName="Pampa-store-src")
        self.assertNotIn("wear", plan["appManifestPreview"]["app"])
        store = plan["storeReleasePreview"]
        self.assertEqual(store, plan["storeManifestPreview"]["storeReleases"])
        self.assertEqual("com.pampa.store", store["wear"]["packageName"])
        self.assertEqual([previous(50)], store["wear"]["history"])
        self.assertEqual("pampa-store-wear-1.8-beta.2.apk", store["wear"]["stable"]["apkAsset"])
        self.assertEqual(store["stable"]["releaseTag"], store["wear"]["stable"]["releaseTag"])
        store["wear"]["stable"]["versionCode"] = "80"
        self.assertFalse(store_tools.validate_pampa_store_manifest({
            "jsonContent": {"apps": [], "storeReleases": store}
        })["valid"])
        self.index["storeReleases"]["wear"]["beta"] = previous(100)
        self.reject("versionCode", repoName="Pampa-store-src", channel="beta", force=True)

    def test_pin_e_repository_allineati_a_watchtrust(self):
        source = TRUST.read_text(encoding="utf-8")
        self.assertEqual(PIN, android_apk.RELEASE_SIGNER)
        self.assertIn("repositories.mapValues { setOf(PAMPA) }", source)
        self.assertIn(f'const val STORE_PACKAGE = "{android_apk.STORE_PACKAGE}"', source)
        source = source.replace("STORE_PACKAGE to", f'"{android_apk.STORE_PACKAGE}" to')
        self.assertEqual(dict(re.findall(r'"([\w.]+)" to "([\w.-]+)"', source)), android_apk.REPOSITORIES)
        self.assertIn(f'owner == "{android_apk.OWNER}"', source)

    def test_firma_obbligatoria_completa_su_entrambi_gli_apk(self):
        for apk in self.outputs:
            for output in ("", CERT.replace(PIN, "bb" * 32), CERT + CERT.replace("#1", "#2").replace(PIN, "bb" * 32)):
                with self.subTest(apk=apk.name, output=output):
                    with patch.dict(self.outputs[apk], verify=output):
                        self.reject("firmatar|certificat")
            with self.subTest(apk=apk.name, errore=True):
                self.failure = apk, "verify"
                self.reject("apksigner")
                self.failure = None

    def test_pacchetto_e_repository_non_sovrascrivibili(self):
        for apk in self.outputs:
            with patch.dict(self.outputs[apk], badging=self.outputs[apk]["badging"].replace(PACKAGE, PACKAGE + ".debug")):
                self.reject("pacchetto|packageName")
        self.reject("pacchetto|packageName", packageName="com.pampa.store", appId="pampa-store")
        self.reject("repository", releaseRepo="Altro")
        self.app["packageName"] = "dev.pampa.ignota"
        for out in self.outputs.values():
            out["badging"] = out["badging"].replace(PACKAGE, "dev.pampa.ignota")
        self.reject("WatchTrust")

    def test_feature_e_marcatore_obbligatori_sotto_application(self):
        nested = "          E: activity\n" + "".join("    " + line for line in META.splitlines(True))
        for tree, error in (
            (PHONE_TREE + META, WATCH), (WEAR_TREE.replace(META, ""), MARKER),
            (WEAR_TREE.replace("=true", "=false") + META.replace(MARKER, "altra"), MARKER),
            (WEAR_TREE.replace(META, nested), MARKER), (WEAR_TREE.replace("=true", '="true"'), MARKER),
            ("", "xmltree|manifest"),
        ):
            with self.subTest(tree=tree), patch.dict(self.outputs[self.watch], xmltree=tree):
                self.reject(error)

    def test_telefono_rifiuta_anche_feature_opzionale_e_meta_data_false(self):
        for tree, error in (
            (ROOT + FEATURE + "        A: android:required=false\n" + APPLICATION, WATCH),
            (PHONE_TREE + META.replace("=true", "=false"), MARKER),
            (PHONE_TREE + META.replace(MARKER, STANDALONE).replace("=true", "=false"), STANDALONE),
        ):
            with self.subTest(error=error), patch.dict(self.outputs[self.phone], xmltree=tree):
                self.reject(error)

    def test_stringhe_su_piu_righe_anche_se_sembrano_elementi_validi(self):
        for continuation in (FEATURE, "String #1 : y\n"):
            with patch.dict(self.outputs[self.watch], xmlstrings=STRINGS + continuation):
                self.reject("xmltree|xmlstrings")

    def test_feature_watch_obbligatoria_e_valori_multilinea(self):
        for required in ("false", "(type 0x12)0x0", "@0x7f090000"):
            tree = WEAR_TREE.replace(FEATURE, FEATURE + f"        A: android:required={required}\n")
            with patch.dict(self.outputs[self.watch], xmltree=tree):
                self.reject("required|obbligatori")
        forged = ROOT + '    A: android:label="riga\n' + FEATURE + '        A: android:label="fine"\n' + APPLICATION + META
        with patch.dict(self.outputs[self.watch], xmltree=forged):
            self.reject("xmltree")
        with patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE + '            A: android:label="fine" (Raw: "x\ny")\n'):
            self.reject("xmltree")

    def test_permesso_di_aggiornamento_e_consegna_nel_secondo_dex(self):
        permission = ('      E: uses-permission-sdk-23\n'
                      '        A: android:name="android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"\n')
        with patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE.replace(ROOT, ROOT + permission)):
            self.reject("UPDATE_PACKAGES_WITHOUT_USER_ACTION")
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("classes.dex", b"Lcom/example/WeatherWorker;")
        self.plan()
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("classes2.dex", b"Landroid/content/pm/PackageInstaller$Session;")
        self.reject("PackageInstaller")

    def test_play_services_che_citano_packageinstaller_restano_ammessi(self):
        # N1 del ricontrollo O7: play-services-wearable cita PackageInstaller e le sessioni in sola
        # lettura senza installare nulla. Solo l'apertura di una sessione d'installazione è consegna.
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("classes2.dex", b"Landroid/content/pm/PackageInstaller;"
                             b"Landroid/content/pm/PackageInstaller$SessionInfo;"
                             b"Landroid/content/pm/PackageInstaller$SessionCallback;")
        self.plan()
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("classes3.dex", b"Landroid/content/pm/PackageInstaller$SessionParams;")
        self.reject("PackageInstaller")

    def test_indizi_di_consegna_e_proprieta_anche_a_cavallo_dei_blocchi(self):
        for marker in (b"/WatchSelfUpdateWorker;", b"/WatchInstallResultReceiver;", b"/WatchUpdateActionReceiver;",
                       b"/WatchPackageReplacedReceiver;", b"_adb-tls-pairing._tcp", b"setRequestUpdateOwnership",
                       b"relinquishUpdateOwnership"):
            with self.subTest(marker=marker):
                with ZipFile(self.watch, "w") as archive:
                    archive.writestr("classes.dex", b"x" * (1024 * 1024 - 5) + marker)
                self.reject("consegna")

    def test_zip_corrotto_diventa_skillerror(self):
        for exc in (RuntimeError(), NotImplementedError(), zlib.error()):
            with self.subTest(exc=exc), patch.object(ZipFile, "testzip", side_effect=exc):
                self.reject("APK illeggibile")

    def test_build_tools_mcp_fuori_sdk_o_incompleti_non_vengono_eseguiti(self):
        import shutil
        outside = self.root / "altro" / "build-tools" / self.tools.name
        shutil.copytree(self.tools, outside)
        self.reject("Build Tools", buildTools=str(outside))
        self.reject("Build Tools", buildTools=str(self.root))
        (self.tools / ("zipalign.exe" if os.name == "nt" else "zipalign")).unlink()
        self.reject("Build Tools")
        self.assertEqual([], self.commands)

    @unittest.skipIf(os.name == "nt", "Il link simbolico può richiedere privilegi su Windows")
    def test_eseguibile_mcp_non_puo_uscire_dal_sdk(self):
        signer = self.tools / "apksigner"
        target = self.root / "estraneo"
        signer.rename(target)
        signer.symlink_to(target)
        self.reject("Build Tools")
        self.assertEqual([], self.commands)

    def test_sdk_locale_di_windows_e_revisione_degli_strumenti(self):
        directory = self.root / "Android" / "Sdk" / "build-tools" / self.tools.name
        directory.parent.mkdir(parents=True)
        self.tools.rename(directory)
        for name in ("aapt2.exe", "zipalign.exe"):
            binary = directory / name
            binary.touch()
            binary.chmod(0o755)
        with patch.object(sys, "platform", "win32"), patch.dict(
            os.environ, ANDROID_HOME="", ANDROID_SDK_ROOT="", LOCALAPPDATA=str(self.root)
        ):
            self.assertEqual(directory, android_apk.build_tools_dir(from_mcp=True))
            (directory / "source.properties").write_text("Pkg.Revision=36.0.0")
            with self.assertRaisesRegex(publisher.SkillError, "Versione"):
                android_apk.build_tools_dir(str(directory), from_mcp=True)

    def test_windows_usa_java_senza_bat(self):
        with patch.object(sys, "platform", "win32"), patch("subprocess.run") as run:
            run.return_value = CompletedProcess([], 0, "ok", "")
            apk = str(self.root / "wear%test%^.apk")
            android_apk._run(self.tools, "apksigner", "verify", "--print-certs", apk)
            command = run.call_args.args[0]
            self.assertEqual("java", Path(command[0]).stem)
            self.assertEqual(["-jar", str(self.tools / "lib/apksigner.jar"), "verify", "--print-certs", apk], command[1:])

    def test_telefono_blocca_anche_feature_risolta_nel_badging(self):
        with patch.dict(self.outputs[self.phone], badging=PHONE_BADGING + f"  uses-feature-not-required: name='{WATCH}'\n"):
            self.reject(WATCH)

    def test_nomi_non_risolti_e_booleani_in_una_risorsa_non_disattivano_i_controlli(self):
        with patch.dict(self.outputs[self.phone], xmltree=PHONE_TREE + META.replace(f'"{MARKER}"', '@0x7f090000')):
            self.reject("meta-data")
        with patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE.replace("=true", "=@0x7f090001")):
            self.reject(MARKER)

    def test_split_e_permessi_riservati(self):
        for extra in ('    A: split="config.it"\n', '    A: android:isSplitRequired=true\n',
                      '      E: uses-split (line=5)\n', '    A: configForSplit="base"\n'):
            with self.subTest(extra=extra), patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE.replace(ROOT, ROOT + extra)):
                self.reject("split")
        with patch.dict(self.outputs[self.watch], badging=WEAR_BADGING.replace("1.8-beta.2'", "1.8-beta.2' split='it'")):
            self.reject("split")
        permission = '      E: uses-permission\n        A: android:name="android.permission.REQUEST_INSTALL_PACKAGES"\n'
        with patch.dict(self.outputs[self.watch], xmltree=WEAR_TREE.replace(ROOT, ROOT + permission)):
            self.reject("REQUEST_INSTALL_PACKAGES")

    def test_codice_sdk_e_versione_obbligatori(self):
        for old, new, cause in (
            ("'33'", "'32'", "minSdk"), ("'35'", "'34'", "targetSdk"), ("'80'", "'0'", "versionCode"),
            ("'80'", "''", "versionCode"), ("1.8-beta.2", "", "versionName"), ("'35'", "''", "targetSdk"),
            ("1.8-beta.2", "../fuori", "apkAsset|versionName"),
        ):
            with self.subTest(cause=cause), patch.dict(self.outputs[self.watch], badging=WEAR_BADGING.replace(old, new)):
                self.reject(cause)
        with patch.dict(self.outputs[self.watch], badging=WEAR_BADGING.replace("minSdkVersion", "sdkVersion"),
                        xmltree=WEAR_TREE.replace(ROOT, ROOT + "    A: android:versionCodeMajor=1\n")):
            self.assertEqual(2**32 + 80, self.section()["stable"]["versionCode"])

    def test_dimensione_prima_degli_strumenti(self):
        for size in (0, 104857601):
            with self.subTest(size=size), self.watch.open("wb") as stream:
                stream.truncate(size)
                self.reject("100 MiB|104857600")

    def test_abi_da_lib_e_allineamento(self):
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("assets/finta.so", b"x")
            archive.writestr("lib/x86/libprova.so", elf64())
        self.reject("64 bit")
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("lib/arm64-v8a/libprova.so", elf64())
        self.assertEqual(["arm64-v8a", "x86"], self.section()["stable"]["abis"])
        self.failure = self.watch, "zipalign"
        self.reject("zipalign")
        self.failure = None
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("lib/mips/libprova.so", elf64())
        self.reject("ABI")

    def test_segmenti_elf_a_16_kb(self):
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("lib/x86_64/libprova.so", elf64(4096))
        self.reject("16 KB")

    def test_elf_troncato(self):
        with ZipFile(self.watch, "a") as archive:
            archive.writestr("lib/arm64-v8a/libprova.so", elf64()[:52])
        self.reject("ELF")

    def test_un_aggiornamento_del_solo_telefono_conserva_la_sezione_wear(self):
        self.set_versions(stable=previous(40), history=[previous(20)])
        self.assertEqual(self.app["wear"], self.section(wearApk="", dryRun=True))

    def test_hash_conflittuale_anche_fra_canali_o_nello_storico(self):
        for versions in ({"stable": previous(80)}, {"beta": previous(80)}, {"history": [previous(80)]},
                         {"beta": previous(33), "history": [previous(33, "bb" * 32)]}):
            self.set_versions(**versions)
            with self.subTest(versions=versions):
                self.reject("SHA-256", force=True)

    def test_version_code_crescente_anche_con_force(self):
        self.set_versions(stable=previous(81))
        self.reject("versionCode", force=True)
        self.reject("versionCode", channel="beta")
        self.set_versions(beta=previous(80, hashlib.sha256(self.watch.read_bytes()).hexdigest()))
        self.reject("versionCode", channel="beta")
        self.set_versions(stable=previous(70), beta=previous(90))
        self.assertEqual(80, self.section()["stable"]["versionCode"])
        self.reject("versionCode", channel="beta")

    def test_rifiuta_identita_e_schema_precedenti_incoerenti(self):
        self.set_versions(stable=previous(79))
        for key, value in (("signers", ["dd" * 32]), ("packageName", "altro"), ("history", [dict(previous(50), abis=["x86"])])):
            with self.subTest(key=key), patch.dict(self.app["wear"], {key: value}):
                self.reject("signers|firmatar|packageName|ABI")
                valid = store_tools.validate_pampa_store_manifest({"jsonContent": {"app": self.app}})["valid"]
                self.assertFalse(valid)


if __name__ == "__main__":
    unittest.main()
