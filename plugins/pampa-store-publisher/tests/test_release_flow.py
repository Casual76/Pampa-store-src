"""CLI e MCP fino alle richieste HTTP, intercettate prima della rete."""

import base64
import hashlib
import io
import json
import os
import sys
import tempfile
import unittest
from contextlib import ExitStack, redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch, sentinel
from zipfile import ZipFile

from test_wear import (
    CERT, PACKAGE, PHONE_BADGING, PHONE_TREE, PIN, REPOSITORY, STRINGS, WEAR_BADGING, WEAR_TREE, previous,
)

import android_apk
import publisher

API = "https://api.github.com/repos/Casual76"
APP = API + "/Fluidify"
STORE = API + "/Pampa-store"
ASSETS = "https://uploads.github.com/repos/Casual76/Fluidify/releases/5/assets"
TAG = "stable-fluidify-v2.0"


class ReleaseFlowTests(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory())).resolve()
        self.phone = self.root / "solo telefono.apk"
        self.watch = self.root / "orologio.apk"
        with ZipFile(self.phone, "w") as archive:
            archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0")
            archive.writestr("META-INF/CERT.RSA", b"")
        with ZipFile(self.watch, "w") as archive:
            archive.writestr("AndroidManifest.xml", "wear")
        self.params = dict(repoRoot=str(self.root), repoOwner="Casual76", repoName="Fluidify",
                           channel="stable", apkPath=str(self.phone), version="2.0", changelog="Novità")
        self.app = dict(id="fluidify", name="Fluidify", packageName=PACKAGE, repository=REPOSITORY)
        self.index = {"apps": [], "storeReleases": {}}
        self.calls = []
        self.failure = None
        self.change = None
        stack.enter_context(patch.dict(os.environ, {}, clear=True))
        stack.enter_context(patch.object(publisher, "github_request", side_effect=self.github))
        stack.enter_context(patch.object(publisher, "inspect_source_preflight",
                                         return_value={"ready": True, "commitSha": "abc"}))
        stack.enter_context(patch.object(publisher, "today_string", return_value="2026-12-15"))
        self.auth = stack.enter_context(patch.object(publisher, "resolve_token", return_value=sentinel.auth))
        stack.enter_context(patch("subprocess.run", side_effect=AssertionError("Comando esterno inatteso")))
        self.tools = stack.enter_context(patch.object(android_apk, "build_tools_dir",
                                                     side_effect=AssertionError("Build Tools inattesi")))

    def github(self, method, url, token, payload=None, **options):
        self.assertIs(sentinel.auth, token)
        self.calls.append((method, url, payload))
        if self.failure == (method, url):
            raise publisher.GitHubHttpError(503, url, "")
        if method == "GET":
            if "/contents/" in url:
                data = self.index if url.startswith(STORE + "/") else {"app": self.app}
                return {"content": base64.b64encode(json.dumps(data).encode()), "sha": url.split("/")[-3]}
            if "/releases/tags/" in url:
                if self.change:
                    self.change.write_bytes(b"file cambiato")
                raise publisher.GitHubHttpError(404, url, "")
            return {"default_branch": "master"}
        if method == "POST" and url == APP + "/releases":
            return {"id": 5, "upload_url": ASSETS + "{?name,label}"}
        if method == "PUT" or (method == "POST" and url.startswith(ASSETS)):
            return {}
        self.fail(f"Richiesta inattesa {method} {url}")

    def cli(self, *extra):
        args = ["publisher.py", "publish", "--repo-root", str(self.root), "--repo-owner", "Casual76",
                "--repo-name", "Fluidify", "--apk-path", str(self.phone), "--version", "2.0",
                "--channel", "stable", "--changelog", "Novità", *extra]
        with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()) as err:
            self.assertEqual(0, publisher.main(), err.getvalue())
        return json.loads(out.getvalue())

    def mcp(self, **overrides):
        return publisher.publish_from_params({**self.params, **overrides})

    def check_calls(self, result, dry=False, watch=False):
        self.auth.assert_called_with(required=not dry)
        self.assertEqual("dry-run" if dry else "publish", result["mode"])
        paths = [("GET", APP + "/contents/manifest.json"), ("GET", STORE + "/contents/manifest.json"),
                 ("GET", APP)]
        if not dry:
            paths += [("GET", APP + "/releases/tags/" + TAG), ("POST", APP + "/releases"),
                      ("POST", ASSETS + "?name=fluidify-2.0.apk")]
            if watch:
                paths.append(("POST", ASSETS + "?name=fluidify-wear-1.8.apk"))
            paths += [("PUT", APP + "/contents/manifest.json"), ("PUT", STORE + "/contents/manifest.json")]
        self.assertEqual(paths, [(m, u) for m, u, _ in self.calls])
        if not dry:
            self.assertEqual({
                "tag_name": TAG, "name": "Fluidify 2.0", "target_commitish": "abc", "prerelease": False,
                "body": "Novità\n\n---\nSource: Casual76/Fluidify@abc",
            }, self.calls[4][2])
            self.assertEqual(self.phone.read_bytes(), self.calls[5][2])
            if watch:
                self.assertEqual(self.watch.read_bytes(), self.calls[6][2])
            store = result.get("storeManifestPreview") or {"apps": [result["storeEntryPreview"]], "storeReleases": {}}
            for (_, _, body), repo, manifest in zip(
                self.calls[-2:], ("Fluidify", "Pampa-store"), (result["appManifestPreview"], store)
            ):
                self.assertEqual(repo, body["sha"])
                self.assertEqual(manifest, json.loads(base64.b64decode(body["content"])))
        self.calls.clear()

    def test_solo_telefono_come_1296869_senza_sdk_cli_e_mcp(self):
        for dry in (False, True):
            with self.subTest(dry=dry):
                cli = self.cli("--dry" if dry else "--skip-b")
                self.check_calls(cli, dry)
                self.assertNotIn("wearApk", cli)
                self.assertNotIn("checks", cli)
                self.assertNotIn("storeManifestPreview", cli)
                self.assertEqual({
                    "assetName": "fluidify-2.0.apk", "path": str(self.phone), "sizeBytes": self.phone.stat().st_size,
                    "sha256": hashlib.sha256(self.phone.read_bytes()).hexdigest(),
                }, cli["apk"])
                version = dict(version="2.0", releaseDate="2026-12-15", changelog="Novità", releaseTag=TAG,
                               apkAsset=cli["apk"]["assetName"], sizeBytes=cli["apk"]["sizeBytes"],
                               sha256=cli["apk"]["sha256"])
                expected = dict(self.app, repository=dict(REPOSITORY, ref="master"), iconUrl="", screenshots=[],
                                description="Fluidify Android app", category="General", developer="Pampa",
                                history=[], stable=version, beta=version)
                self.assertEqual({"app": expected}, cli["appManifestPreview"])
                self.assertEqual(dict(REPOSITORY, id="fluidify", ref="master"), cli["storeEntryPreview"])
                with patch.dict(os.environ, ANDROID_HOME=str(self.root / "inesistente")):
                    for flags in (({"dryRun": True}, {"dryRun": 1}, {"dryRun": "true"}, {"publish": 0})
                                  if dry else ({}, {"dryRun": "false"}, {"publish": "yes"}, {"wearApk": ""})):
                        self.assertEqual(cli, self.mcp(**flags))
                        self.check_calls(cli, dry)
        self.tools.assert_not_called()

    def test_solo_telefono_stesse_richieste_con_piattaforma_win32_simulata(self):
        with patch.object(sys, "platform", "win32"):
            self.check_calls(self.cli("--p", PACKAGE))
            self.check_calls(self.mcp(dryRun="on"), dry=True)
        self.tools.assert_not_called()

    def test_percorso_vuoto_come_assente_e_namespace_precedente(self):
        expected = self.cli()
        self.assertEqual(expected, self.cli("--wear-apk", "   "))
        self.assertEqual(expected, self.mcp(wearApk="   ", buildTools="ignorato"))
        args = publisher.build_publish_namespace(self.params)
        del args.wear_apk, args.build_tools
        self.assertEqual(expected, publisher.publish(args))

    def test_solo_telefono_mantiene_controlli_zip_e_meta_inf(self):
        for missing in ("MANIFEST.MF", "CERT.DSA"):
            with ZipFile(self.phone, "w") as archive:
                for name in ("MANIFEST.MF", "CERT.DSA"):
                    if name != missing:
                        archive.writestr("META-INF/" + name, "")
            with self.assertRaisesRegex(publisher.SkillError, "not signed"):
                self.mcp(dryRun=True)
        self.phone.write_bytes(b"")
        with self.assertRaisesRegex(publisher.SkillError, "not a valid ZIP"):
            self.mcp()

    def test_solo_telefono_conserva_anche_lo_storico_wear_non_interpretato(self):
        self.app["wear"] = dict(packageName=PACKAGE, signers=[PIN], stable=previous(40), history=[{}])
        self.assertEqual(self.app["wear"], self.mcp(dryRun=True)["appManifestPreview"]["app"]["wear"])

    def test_solo_telefono_blocca_il_cambio_prima_di_interrogare_il_nuovo_repository(self):
        self.app["wear"] = dict(packageName=PACKAGE, signers=[PIN], stable=previous(40))
        self.failure = ("GET", API + "/Altro")
        with self.assertRaisesRegex(publisher.SkillError, "cambiare repository"):
            self.mcp(releaseRepo="Altro")
        self.assertNotIn(self.failure, [call[:2] for call in self.calls])

    def test_solo_telefono_protegge_repository_app_e_store_prima_di_scrivere(self):
        for store in (False, True):
            if store:
                del self.app["wear"]
                self.app.update(id="pampa-store", packageName="com.pampa.store")
                dest = self.index["storeReleases"]
                dest["repository"] = dict(repoOwner="Casual76", repoName="Pampa-store")
            else:
                dest = self.app
            dest["wear"] = dict(packageName=self.app["packageName"], signers=[PIN], stable=previous(40))
            for dry in (False, True):
                with self.subTest(store=store, dry=dry), self.assertRaisesRegex(publisher.SkillError, "repository"):
                    self.mcp(releaseRepo="Altro", dryRun=dry)
            with patch.dict(os.environ, PAMPA_RELEASE_OWNER="Altro"), self.assertRaisesRegex(
                    publisher.SkillError, "repository"):
                self.mcp()
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})

    def enable_watch(self):
        self.tools.side_effect = None
        self.tools.return_value = self.root

        def run(tools, name, *args):
            wear = args[-1] == str(self.watch)
            if name == "apksigner":
                return CERT
            if "xmlstrings" in args:
                return STRINGS
            if "badging" in args:
                return WEAR_BADGING.replace("1.8-beta.2", "1.8") if wear else PHONE_BADGING
            return WEAR_TREE if wear else PHONE_TREE

        mock = patch.object(android_apk, "_run", side_effect=run)
        mock.start()
        self.addCleanup(mock.stop)

    def test_publish_con_due_apk_cli_e_mcp(self):
        self.enable_watch()
        cli = self.cli("--wear-apk", str(self.watch), "--publish")
        self.check_calls(cli, watch=True)
        self.assertEqual(TAG, cli["appManifestPreview"]["app"]["wear"]["stable"]["releaseTag"])
        self.assertEqual(cli, self.mcp(wearApk=str(self.watch), publish=True))
        self.check_calls(cli, watch=True)

    def test_entrambi_gli_apk_ricontrollati_prima_del_post(self):
        self.enable_watch()
        for path in (self.phone, self.watch):
            self.change = path
            original = path.read_bytes()
            with self.subTest(apk=path.name):
                with self.assertRaisesRegex(publisher.SkillError, "changed between inspection and upload") as error:
                    self.mcp(wearApk=str(self.watch), publish=True)
                self.assertIn(str(path), str(error.exception))
                self.assertEqual({"GET"}, {m for m, _, _ in self.calls})
            path.write_bytes(original)
            self.calls.clear()

    def test_recupero_dopo_errore_asset_o_indice(self):
        self.enable_watch()
        for target in [("POST", ASSETS + "?name=fluidify-wear-1.8.apk"), ("PUT", STORE + "/contents/manifest.json")]:
            self.failure = target
            with self.assertRaisesRegex(publisher.SkillError, "Recupero") as error:
                self.mcp(wearApk=str(self.watch), publish=True)
            self.assertIn(TAG, str(error.exception))
            self.assertIn("503", str(error.exception))
            self.assertEqual(target, self.calls[-1][:2])
            if target[0] == "POST":
                self.assertFalse(any(m == "PUT" for m, _, _ in self.calls))
            self.calls.clear()

    def test_recupero_al_ritentativo_se_solo_il_manifest_app_e_gia_aggiornato(self):
        self.enable_watch()
        self.app["stable"] = {"version": "2.0", "releaseTag": TAG}
        for force in (False, True):
            with self.subTest(force=force), self.assertRaisesRegex(publisher.SkillError, "Recupero.*indice"):
                self.mcp(wearApk=str(self.watch), publish=True, force=force)
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})

    def test_pacchetto_gia_presente_in_altro_manifest(self):
        self.enable_watch()
        self.index["apps"] = [dict(REPOSITORY, id="altra", repoName="Altra", ref="beta")]
        with self.assertRaisesRegex(publisher.SkillError, "duplicat"):
            self.mcp(wearApk=str(self.watch), publish=True)
        self.assertIn(("GET", API + "/Altra/contents/manifest.json?ref=beta", None), self.calls)
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})
