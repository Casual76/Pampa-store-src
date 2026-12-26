import http.server
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import zipfile
from pathlib import Path
from subprocess import CompletedProcess
from unittest.mock import patch


sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mcp"))

import publisher
import store_tools


class StoreManifestTests(unittest.TestCase):
    def setUp(self) -> None:
        self.existing = {
            "apps": [
                {
                    "id": "fluidify",
                    "repoOwner": "Casual76",
                    "repoName": "Fluidify",
                    "manifestPath": "manifest.json",
                    "ref": "",
                }
            ],
            "storeReleases": {
                "stable": {"version": "1.3.2"},
                "beta": {"version": "1.3.2"},
            },
        }
        self.version_info = {
            "version": "1.4.0",
            "releaseDate": "2026-08-24",
            "changelog": "Android redesign",
            "releaseTag": "stable-pampa-store-v1.4.0",
            "apkAsset": "pampa-store-1.4.0.apk",
            "sizeBytes": 3_570_367,
        }

    def upsert(self, channel: str, version_info: dict) -> dict:
        return publisher.upsert_store_manifest(
            existing_manifest=self.existing,
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="pampa-store",
            repo_owner="Casual76",
            repo_name="Pampa-store-src",
            manifest_path="manifest.json",
            channel=channel,
            version_info=version_info,
        )

    def test_stable_store_release_updates_stable_and_beta(self) -> None:
        updated = self.upsert("stable", self.version_info)

        self.assertEqual(
            {"repoOwner": "Casual76", "repoName": "Pampa-store"},
            updated["storeReleases"]["repository"],
        )
        self.assertEqual(self.version_info, updated["storeReleases"]["stable"])
        self.assertEqual(self.version_info, updated["storeReleases"]["beta"])
        self.assertNotIn("pampa-store", [entry["id"] for entry in updated["apps"]])
        self.assertEqual("1.3.2", self.existing["storeReleases"]["stable"]["version"])

    def test_beta_store_release_preserves_stable(self) -> None:
        beta = dict(self.version_info)
        beta["version"] = "1.4.1-beta01"
        beta["releaseTag"] = "beta-pampa-store-v1.4.1-beta01"

        updated = self.upsert("beta", beta)

        self.assertEqual("Pampa-store", updated["storeReleases"]["repository"]["repoName"])
        self.assertEqual("1.3.2", updated["storeReleases"]["stable"]["version"])
        self.assertEqual(beta, updated["storeReleases"]["beta"])

    def test_store_release_repository_can_be_overridden_without_changing_source(self) -> None:
        updated = publisher.upsert_store_manifest(
            existing_manifest=self.existing,
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="pampa-store",
            repo_owner="Casual76",
            repo_name="Pampa-store-src",
            manifest_path="manifest.json",
            channel="stable",
            version_info=self.version_info,
            release_owner="PampaDistribution",
            release_repo="android-downloads",
        )

        self.assertEqual(
            {"repoOwner": "PampaDistribution", "repoName": "android-downloads"},
            updated["storeReleases"]["repository"],
        )

    def test_apps_removed_on_purpose_never_come_back_to_the_index(self) -> None:
        for app_id in (*publisher.RETIRED_APPS, "KeyVoice "):
            with self.subTest(app_id), self.assertRaisesRegex(publisher.SkillError, "tolta dal catalogo"):
                publisher.upsert_store_manifest(
                    existing_manifest=self.existing, store_owner="Casual76", store_repo="Pampa-store", app_id=app_id,
                    repo_owner="Casual76", repo_name="Repo", manifest_path="manifest.json", ref="main",
                )
        self.assertEqual(8, len(publisher.RETIRED_APPS))

    def test_publishing_an_app_keeps_its_entry_frozen_for_older_stores(self) -> None:
        def entry_after(repo_name: str) -> dict:
            updated = publisher.upsert_store_manifest(
                existing_manifest=self.existing, store_owner="Casual76", store_repo="Pampa-store", app_id="fluidify",
                repo_owner="Casual76", repo_name=repo_name, manifest_path="manifest.json", ref="main",
            )
            return publisher.find_store_entry(updated, "fluidify")

        def ref_after(repo_name: str) -> str:
            return entry_after(repo_name)["ref"]

        commit = "c6162addeae721d0ef33843c34b13a686b52e21a"
        self.assertEqual("main", ref_after("Fluidify"))
        self.existing["apps"][0]["ref"] = commit
        self.assertEqual(commit, ref_after("Fluidify"))
        self.assertEqual("main", ref_after("Fluidify2"))
        # Un origin scritto in piccolo è lo stesso repository: resta ferma, e con la grafia dell'indice.
        self.assertEqual((commit, "Fluidify"), (entry_after("fluidify")["ref"], entry_after("fluidify")["repoName"]))
        self.assertEqual("", store_tools.live_ref(self.existing["apps"][0]))
        self.assertEqual("master", store_tools.live_ref({"ref": "master"}))


class ReleaseRepositoryTests(unittest.TestCase):
    def test_pampa_store_defaults_to_the_public_store_repository(self) -> None:
        resolved = publisher.resolve_release_repository(
            source_repository={"repoOwner": "Casual76", "repoName": "Pampa-store-src"},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="pampa-store",
            package_name="com.pampa.store",
        )

        self.assertEqual({"repoOwner": "Casual76", "repoName": "Pampa-store"}, resolved)

    def test_other_apps_keep_their_source_repository_by_default(self) -> None:
        resolved = publisher.resolve_release_repository(
            source_repository={"repoOwner": "Casual76", "repoName": "Fluidify"},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="fluidify",
            package_name="com.casual.fluidify",
        )

        self.assertEqual({"repoOwner": "Casual76", "repoName": "Fluidify"}, resolved)

    def test_any_app_can_override_its_distribution_repository(self) -> None:
        resolved = publisher.resolve_release_repository(
            source_repository={"repoOwner": "Casual76", "repoName": "Fluidify"},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="fluidify",
            package_name="com.casual.fluidify",
            release_owner="PampaDistribution",
            release_repo="android-downloads",
        )

        self.assertEqual(
            {"repoOwner": "PampaDistribution", "repoName": "android-downloads"},
            resolved,
        )

    def test_app_manifest_uses_distribution_while_store_index_keeps_source(self) -> None:
        version_info = {
            "version": "2.0.0",
            "releaseTag": "stable-fluidify-v2.0.0",
            "apkAsset": "fluidify-2.0.0.apk",
        }
        app_manifest = publisher.upsert_app_manifest(
            existing_manifest=None,
            repo_owner="Casual76",
            repo_name="Fluidify",
            manifest_path="manifest.json",
            app_id="fluidify",
            app_name="Fluidify",
            description="Voice app",
            package_name="com.casual.fluidify",
            developer="Pampa",
            category="Utility",
            channel="stable",
            version_info=version_info,
            release_owner="PampaDistribution",
            release_repo="android-downloads",
        )
        store_manifest = publisher.upsert_store_manifest(
            existing_manifest={"apps": [], "storeReleases": {}},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="fluidify",
            repo_owner="Casual76",
            repo_name="Fluidify",
            manifest_path="manifest.json",
            channel="stable",
            version_info=version_info,
            release_owner="PampaDistribution",
            release_repo="android-downloads",
        )

        distribution = app_manifest["app"]["repository"]
        self.assertEqual(
            {
                "repoOwner": "PampaDistribution",
                "repoName": "android-downloads",
                "manifestPath": "manifest.json",
                "ref": "",
            },
            distribution,
        )
        release = app_manifest["app"]["stable"]
        asset_url = (
            f"https://github.com/{distribution['repoOwner']}/{distribution['repoName']}/releases/download/"
            f"{release['releaseTag']}/{release['apkAsset']}"
        )
        self.assertEqual(
            "https://github.com/PampaDistribution/android-downloads/releases/download/"
            "stable-fluidify-v2.0.0/fluidify-2.0.0.apk",
            asset_url,
        )
        self.assertEqual("Fluidify", store_manifest["apps"][0]["repoName"])


class NetworkTests(unittest.TestCase):
    """Un server vero, lento o che si pianta: il limite di tempo vale per ogni pezzo, non per tutto il file."""

    def serve(self, handle):
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *words) -> None:
                pass

            do_POST = do_GET = handle

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f"http://127.0.0.1:{server.server_port}/"

    def test_a_slow_upload_that_keeps_moving_is_not_cut(self) -> None:
        received = []

        def slow(request) -> None:
            left, total = int(request.headers["Content-Length"]), 0
            while left:
                chunk = request.rfile.read(min(left, 1 << 20))
                left, total = left - len(chunk), total + len(chunk)
                time.sleep(0.12)
            received.append((total, request.headers["Content-Type"]))
            request.send_response(200)
            request.send_header("Content-Length", "2")
            request.end_headers()
            request.wfile.write(b"{}")

        url, started = self.serve(slow), time.monotonic()
        with patch.object(publisher, "NETWORK_TIMEOUT_SECONDS", 1):
            self.assertEqual({}, publisher.github_request("POST", url, None, payload=b"x" * (24 << 20), headers={"Content-Type": "application/x"}))
        self.assertGreater(time.monotonic() - started, 1.5)
        self.assertEqual([(24 << 20, "application/x")], received)

    def test_a_connection_that_stops_halfway_is_a_clear_error(self) -> None:
        released = threading.Event()

        def stuck(request) -> None:
            request.send_response(200)
            request.send_header("Content-Length", "100")
            request.end_headers()
            request.wfile.write(b"{")
            released.wait(20)

        url, started = self.serve(stuck), time.monotonic()
        self.addCleanup(released.set)
        with patch.object(publisher, "NETWORK_TIMEOUT_SECONDS", 0.4), self.assertRaisesRegex(publisher.SkillError, "Network error"):
            publisher.github_request("GET", url, None)
        self.assertLess(time.monotonic() - started, 5, "la connessione è ferma: decide il limite di tempo, non chi sta di là")


class ApkSignatureTests(unittest.TestCase):
    def check(self, name: str, *extra: str, kinds: tuple[int, ...] = ()) -> None:
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder, name)
            with zipfile.ZipFile(apk, "w") as archive:
                for entry in ("AndroidManifest.xml", *extra):
                    archive.writestr(entry, "x")
            if kinds:
                data = bytearray(apk.read_bytes())
                at = data.rindex(b"PK\x05\x06") + 16
                start = int.from_bytes(data[at:at + 4], "little")
                pairs = b"".join((4 + 5).to_bytes(8, "little") + kind.to_bytes(4, "little") + b"firma" for kind in kinds)
                size = (len(pairs) + 24).to_bytes(8, "little")
                block = size + pairs + size + b"APK Sig Block 42"
                data[start:start] = block
                at += len(block)
                data[at:at + 4] = (start + len(block)).to_bytes(4, "little")
                apk.write_bytes(data)
            publisher.validate_apk_is_signed(apk)

    def test_v1_or_newer_signatures_pass_and_none_does_not(self) -> None:
        self.check("v1.apk", "META-INF/MANIFEST.MF", "META-INF/CERT.RSA")
        self.check("v2.apk", kinds=(0x504B4453, 0x7109871A))
        self.check("v3.apk", kinds=(0xF05368C0,))
        for name, kinds in (("nuda.apk", ()), ("solo-metadati.apk", (0x504B4453,))):
            with self.subTest(name), self.assertRaisesRegex(publisher.SkillError, "not signed"):
                self.check(name, kinds=kinds)

    def test_remote_with_a_trailing_slash_is_read(self) -> None:
        for remote in ("https://github.com/Casual76/Fluidify", "https://github.com/Casual76/Fluidify.git", "https://github.com/Casual76/Fluidify/", "ssh://git@github.com/Casual76/Fluidify.git/"):
            self.assertEqual({"repoOwner": "Casual76", "repoName": "Fluidify"}, publisher.parse_github_remote(remote), remote)


class ProvenanceAndPreflightTests(unittest.TestCase):
    def test_clean_pushed_source_passes_preflight(self) -> None:
        responses = [
            CompletedProcess([], 0, "abc123\n", ""),
            CompletedProcess([], 0, "", ""),
            CompletedProcess([], 0, "origin/main\n", ""),
            CompletedProcess([], 0, "", ""),
        ]
        with patch.object(publisher, "run_command", side_effect=responses):
            preflight = publisher.inspect_source_preflight(Path("."))

        self.assertTrue(preflight["ready"])
        self.assertTrue(preflight["worktreeClean"])
        self.assertTrue(preflight["headIncludedInUpstream"])
        self.assertEqual("abc123", preflight["commitSha"])

    def test_dirty_unpushed_source_is_reported_and_blocks_live_publish(self) -> None:
        responses = [
            CompletedProcess([], 0, "abc123\n", ""),
            CompletedProcess([], 0, " M app/file.kt\n", ""),
            CompletedProcess([], 0, "origin/main\n", ""),
            CompletedProcess([], 1, "", ""),
            CompletedProcess([], 0, "", ""),
        ]
        with patch.object(publisher, "run_command", side_effect=responses):
            preflight = publisher.inspect_source_preflight(Path("."))

        self.assertFalse(preflight["ready"])
        self.assertIn("source worktree is not clean", preflight["issues"])
        self.assertIn("source HEAD is not included in its upstream", preflight["issues"])
        with self.assertRaises(publisher.SkillError):
            publisher.require_source_publish_preflight(preflight)

    def test_a_commit_on_origin_is_enough_even_without_an_upstream(self) -> None:
        def git(folder: Path, *words: str) -> str:
            return subprocess.run(["git", "-C", str(folder), "-c", "user.name=t", "-c", "user.email=t@t", *words], check=True, capture_output=True, text=True).stdout.strip()

        with tempfile.TemporaryDirectory() as name:
            origin, folder = Path(name, "origin.git"), Path(name, "app")
            subprocess.run(["git", "init", "-q", "--bare", "-b", "main", str(origin)], check=True)
            subprocess.run(["git", "clone", "-q", str(origin), str(folder)], check=True, capture_output=True)
            git(folder, "commit", "-q", "--allow-empty", "-m", "uno")
            git(folder, "push", "-q", "origin", "HEAD:main")
            git(folder, "commit", "-q", "--allow-empty", "-m", "due")
            git(folder, "checkout", "-q", "--detach")
            self.assertEqual(["source branch has no upstream"], publisher.inspect_source_preflight(folder)["issues"])
            git(folder, "push", "-q", "origin", "HEAD:main")
            preflight = publisher.inspect_source_preflight(folder)
            self.assertEqual((True, "origin/main"), (preflight["ready"], preflight["upstream"]))
            (folder / "nuovo.txt").write_text("x")
            self.assertEqual(["source worktree is not clean"], publisher.inspect_source_preflight(folder)["issues"])

    def test_release_body_records_source_repository_and_sha(self) -> None:
        body = publisher.build_release_body(
            changelog="Fluid Glass",
            source_repository={"repoOwner": "Casual76", "repoName": "Pampa-store-src"},
            source_commit_sha="abc123",
        )

        self.assertIn("Fluid Glass", body)
        self.assertIn("Source: Casual76/Pampa-store-src@abc123", body)


class ReleaseTargetTests(unittest.TestCase):
    def test_source_release_targets_the_exact_source_sha(self) -> None:
        repository = {"repoOwner": "Casual76", "repoName": "Fluidify"}
        with patch.object(publisher, "get_repository_default_branch") as get_default_branch:
            target = publisher.resolve_release_target_commitish(
                source_repository=repository,
                release_repository=repository,
                source_commit_sha="abc123",
                token="token",
            )

        self.assertEqual("abc123", target)
        get_default_branch.assert_not_called()

    def test_distribution_release_targets_its_default_branch(self) -> None:
        with patch.object(publisher, "get_repository_default_branch", return_value="main") as get_default_branch:
            target = publisher.resolve_release_target_commitish(
                source_repository={"repoOwner": "Casual76", "repoName": "Pampa-store-src"},
                release_repository={"repoOwner": "Casual76", "repoName": "Pampa-store"},
                source_commit_sha="abc123",
                token="token",
            )

        self.assertEqual("main", target)
        get_default_branch.assert_called_once_with(owner="Casual76", repo="Pampa-store", token="token")

    def test_create_release_sends_target_commitish(self) -> None:
        with patch.object(publisher, "github_request", return_value={}) as request:
            publisher.create_release(
                owner="Casual76",
                repo="Pampa-store",
                token="token",
                tag="stable-pampa-store-v1.5.0",
                name="Pampa Store 1.5.0",
                body="Release body",
                prerelease=False,
                target_commitish="main",
            )

        self.assertEqual("main", request.call_args.kwargs["payload"]["target_commitish"])


class McpPublishSchemaTests(unittest.TestCase):
    def test_schema_exposes_dry_run_with_additional_properties_disabled(self) -> None:
        schema = publisher.PUBLISH_TOOL_INPUT_SCHEMA

        self.assertFalse(schema["additionalProperties"])
        for flag in ("dryRun", "publish"):
            self.assertIn("boolean", schema["properties"][flag]["type"])
            self.assertNotIn("default", schema["properties"][flag])
        self.assertEqual(set(schema["properties"]), {
            "channel", "dryRun", "publish", "repoRoot", "module", "repoOwner", "repoName", "version",
            "appId", "appName", "packageName", "description", "developer", "category", "changelog",
            "changelogFile", "manifestPath", "storeOwner", "storeRepo", "storeManifestPath", "releaseOwner",
            "releaseRepo", "apkPath", "expectedSha256", "wearApk", "buildTools", "task", "skipBuild", "force",
        })

    def test_errore_di_battitura_wear_non_pubblica_e_parametri_ignoti_segnalati(self):
        with self.assertRaisesRegex(publisher.SkillError, "wearApk"):
            publisher.build_publish_namespace({"channel": "stable", "wearAPK": "wear.apk"})
        with self.assertWarnsRegex(UserWarning, "altro"):
            publisher.build_publish_namespace({"channel": "stable", "altro": 1})

    def test_descrizioni_cli_e_mcp_dichiarano_i_due_predefiniti(self):
        import io
        import json
        import subprocess
        from contextlib import redirect_stdout
        request = b'{"jsonrpc":"2.0","method":"tools/list","id":1}'
        frame = f"Content-Length: {len(request)}\r\n\r\n".encode() + request
        response = subprocess.run([sys.executable, str(Path(publisher.__file__).with_name("server.py"))],
                                  input=frame, capture_output=True, check=True, timeout=10)
        tools = json.loads(response.stdout.split(b"\r\n\r\n", 1)[1])["result"]["tools"]
        desc = next(t["description"] for t in tools if t["name"] == "publish_pampa_store_android_release")
        self.assertRegex(desc, "telefono.*pubblica.*dryRun.*wearApk.*simula.*publish")
        with redirect_stdout(io.StringIO()) as out, self.assertRaises(SystemExit) as status:
            publisher.build_parser().parse_args(["publish", "--help"])
        self.assertEqual(0, status.exception.code)
        self.assertRegex(" ".join(out.getvalue().split()), "telefono.*pubblica.*--dry-run.*--wear-apk.*simula.*--publish")

    def test_publish_handler_propagates_dry_run(self) -> None:
        with patch.object(
            publisher,
            "publish",
            side_effect=lambda args: {"dryRun": args.dry_run},
        ):
            result = publisher.publish_from_params({"channel": "stable", "dryRun": True})

        self.assertTrue(result["dryRun"])


class VersionInfoTests(unittest.TestCase):
    """The manifest entry always carries the size and SHA-256 of the uploaded APK (in-app updaters verify them)."""

    SHA = "ab" * 32

    def build(self, **overrides):
        values = {
            "version": "1.0.0",
            "changelog": "x",
            "release_tag": "beta-app-v1.0.0",
            "asset_name": "app-1.0.0.apk",
            "size_bytes": 1234,
            "sha256": self.SHA,
        }
        values.update(overrides)
        return publisher.build_version_info(**values)

    def test_entry_carries_size_and_sha256(self) -> None:
        info = self.build()
        self.assertEqual(1234, info["sizeBytes"])
        self.assertEqual(self.SHA, info["sha256"])

    def test_missing_or_malformed_sha256_is_refused(self) -> None:
        for bad in ("", "abc", "AB" * 32, "zz" * 32):
            with self.assertRaises(publisher.SkillError):
                self.build(sha256=bad)

    def test_missing_size_is_refused(self) -> None:
        with self.assertRaises(publisher.SkillError):
            self.build(size_bytes=0)

    def test_upload_reads_the_inspected_bytes_or_refuses(self) -> None:
        import hashlib
        import tempfile

        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / "app.apk"
            apk.write_bytes(b"first build")
            stats = {"sizeBytes": apk.stat().st_size, "sha256": hashlib.sha256(b"first build").hexdigest()}
            self.assertEqual(b"first build", publisher.read_inspected_apk(apk, stats))
            apk.write_bytes(b"other build")  # same size, different bytes
            with self.assertRaises(publisher.SkillError):
                publisher.read_inspected_apk(apk, stats)


if __name__ == "__main__":
    unittest.main()
