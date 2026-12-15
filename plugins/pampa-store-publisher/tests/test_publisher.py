import sys
import unittest
from pathlib import Path
from subprocess import CompletedProcess
from unittest.mock import patch


sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mcp"))

import publisher


class StoreManifestTests(unittest.TestCase):
    def setUp(self) -> None:
        self.existing = {
            "apps": [
                {
                    "id": "keyvoice",
                    "repoOwner": "Casual76",
                    "repoName": "KeyVoice",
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
            source_repository={"repoOwner": "Casual76", "repoName": "KeyVoice"},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="keyvoice",
            package_name="com.casual.keyvoice",
        )

        self.assertEqual({"repoOwner": "Casual76", "repoName": "KeyVoice"}, resolved)

    def test_any_app_can_override_its_distribution_repository(self) -> None:
        resolved = publisher.resolve_release_repository(
            source_repository={"repoOwner": "Casual76", "repoName": "KeyVoice"},
            store_owner="Casual76",
            store_repo="Pampa-store",
            app_id="keyvoice",
            package_name="com.casual.keyvoice",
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
            "releaseTag": "stable-keyvoice-v2.0.0",
            "apkAsset": "keyvoice-2.0.0.apk",
        }
        app_manifest = publisher.upsert_app_manifest(
            existing_manifest=None,
            repo_owner="Casual76",
            repo_name="KeyVoice",
            manifest_path="manifest.json",
            app_id="keyvoice",
            app_name="KeyVoice",
            description="Voice app",
            package_name="com.casual.keyvoice",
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
            app_id="keyvoice",
            repo_owner="Casual76",
            repo_name="KeyVoice",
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
            "stable-keyvoice-v2.0.0/keyvoice-2.0.0.apk",
            asset_url,
        )
        self.assertEqual("KeyVoice", store_manifest["apps"][0]["repoName"])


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
        ]
        with patch.object(publisher, "run_command", side_effect=responses):
            preflight = publisher.inspect_source_preflight(Path("."))

        self.assertFalse(preflight["ready"])
        self.assertIn("source worktree is not clean", preflight["issues"])
        self.assertIn("source HEAD is not included in its upstream", preflight["issues"])
        with self.assertRaises(publisher.SkillError):
            publisher.require_source_publish_preflight(preflight)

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
        repository = {"repoOwner": "Casual76", "repoName": "KeyVoice"}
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
            "releaseRepo", "apkPath", "wearApk", "buildTools", "task", "skipBuild", "force",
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
