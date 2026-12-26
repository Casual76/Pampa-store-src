#!/usr/bin/env python3
"""Build and publish Android APK releases to GitHub and Pampa Store."""

from __future__ import annotations

import argparse
import base64
import hashlib
import http.client
import io
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import warnings
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import android_apk
import wear_manifest
from android_apk import SkillError, sha256_file

DEFAULT_STORE_OWNER = "Casual76"
DEFAULT_STORE_REPO = "Pampa-store"
DEFAULT_MANIFEST_PATH = "manifest.json"
NETWORK_TIMEOUT_SECONDS = 120
USER_AGENT = "PampaStorePublisherMCP/1.0"

PUBLISH_TOOL_INPUT_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "channel": {"type": "string", "enum": ["stable", "beta"]},
        "dryRun": {
            "type": ["boolean", "number", "string"],
            "description": "Usare true per simulare. Senza flag il solo telefono pubblica e con wearApk si simula.",
        },
        "publish": {
            "type": ["boolean", "number", "string"],
            "description": "Con wearApk serve true per pubblicare. Il solo telefono pubblica anche senza flag.",
        },
        **{key: {"type": "string"} for key in (
            "repoRoot", "module", "repoOwner", "repoName", "version", "appId", "appName", "packageName",
            "description", "developer", "category", "changelogFile", "manifestPath", "storeOwner",
            "storeRepo", "storeManifestPath", "task",
        )},
        "skipBuild": {"type": "boolean"},
        "force": {"type": "boolean", "description": "Salta solo il confronto di versione del telefono."},
        "apkPath": {"type": "string", "description": "APK firmato del telefono, obbligatorio con wearApk."},
        "wearApk": {"type": "string", "description": "APK firmato dell'orologio. Vuoto equivale a omesso e attiva il flusso del solo telefono."},
        "buildTools": {"type": "string", "description": "Con wearApk, cartella build-tools/<versione> nell'SDK del server."},
        "changelog": {"type": "string"},
        "expectedSha256": {"type": "string", "description": "SHA-256 atteso dell'APK del telefono: se è un altro file non si pubblica."},
        "releaseOwner": {"type": "string", "description": "Release asset owner override."},
        "releaseRepo": {"type": "string", "description": "Release asset repository override."},
    },
    "required": ["channel"],
    "additionalProperties": False,
}


# Fuori dal catalogo dal 25/12/2026. Repository e release restano; chi ha già l'app la tiene.
RETIRED_APPS = frozenset({
    "codex",
    "galleria",
    "keyvoice",
    "pampa-invaders",
    "pampa-skylines",
    "pampa-star-shooter",
    "pampa-widgets",
    "universal-converter",
})


class GitHubHttpError(SkillError):
    """GitHub REST API error with status code."""

    def __init__(self, status: int, url: str, preview: str) -> None:
        self.status = status
        self.url = url
        self.preview = preview
        message = f"GitHub API error {status} on {url}"
        if preview:
            message = f"{message}: {preview}"
        super().__init__(message)


def use_utf8(*streams: Any) -> None:
    """La console di Windows ha un'altra codifica: una nota con «CO₂» farebbe cadere la stampa."""
    for stream in streams:
        try:
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
        except (AttributeError, ValueError, OSError):
            pass


def print_result(result: dict[str, Any]) -> None:
    """La pubblicazione è già fatta: una stampa che non riesce non deve farla sembrare fallita, o qualcuno la rilancia."""
    try:
        print(json.dumps(result, indent=2, ensure_ascii=False), flush=True)
    except (UnicodeError, ValueError, OSError):
        # All'uscita Python svuota di nuovo stdout, e un altro errore lì cambierebbe il codice.
        sys.stdout = open(os.devnull, "w", encoding="utf-8")
        try:
            print("Operazione riuscita, ma il risultato non si può stampare.", file=sys.stderr, flush=True)
        except (UnicodeError, ValueError, OSError):
            sys.stderr = sys.stdout


def main() -> int:
    use_utf8(sys.stdout, sys.stderr)
    parser = build_parser()
    args = parser.parse_args()

    try:
        if args.command == "probe":
            result = probe(args)
        elif args.command == "publish":
            result = publish(args)
        else:
            raise SkillError("Unknown command.")
    except (SkillError, OSError) as error:
        print(str(error), file=sys.stderr)
        return 1

    print_result(result)
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Build Android APKs, publish GitHub releases, and sync Pampa Store manifests."
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    probe_parser = subparsers.add_parser("probe", help="Inspect the repository and print detected metadata.")
    add_common_arguments(probe_parser)
    probe_parser.add_argument("--repo-owner", default="", help="Override the GitHub repository owner.")
    probe_parser.add_argument("--repo-name", default="", help="Override the GitHub repository name.")

    modes = ("Il solo telefono pubblica senza flag. Usare --dry-run per simulare. "
             "Con --wear-apk si simula salvo --publish esplicito.")
    publish_parser = subparsers.add_parser("publish", help=modes, description=modes)
    add_common_arguments(publish_parser)
    publish_parser.add_argument("--channel", choices=("stable", "beta"), required=True)
    publish_parser.add_argument("--repo-owner", default="", help="Override the GitHub repository owner.")
    publish_parser.add_argument("--repo-name", default="", help="Override the GitHub repository name.")
    publish_parser.add_argument("--version", default="", help="Explicit app version.")
    publish_parser.add_argument("--app-id", default="", help="Stable slug used in tags and asset names.")
    publish_parser.add_argument("--app-name", default="", help="Human-facing app name for release titles.")
    # Prima di --publish, --p era un'abbreviazione univoca di --package-name.
    publish_parser.add_argument("--package-name", "--p", default="", help="Android package/application id.")
    publish_parser.add_argument("--description", default="", help="App description for manifest bootstrap.")
    publish_parser.add_argument("--developer", default="", help="Developer label for the app manifest.")
    publish_parser.add_argument("--category", default="", help="Category label for the app manifest.")
    publish_parser.add_argument("--changelog", default="", help="Inline changelog for the release.")
    publish_parser.add_argument("--changelog-file", default="", help="Path to a text file with the changelog.")
    publish_parser.add_argument("--manifest-path", default=DEFAULT_MANIFEST_PATH, help="Manifest path inside the app repository.")
    publish_parser.add_argument("--store-owner", default="", help="Override the central Pampa Store owner.")
    publish_parser.add_argument("--store-repo", default="", help="Override the central Pampa Store repo.")
    publish_parser.add_argument("--store-manifest-path", default=DEFAULT_MANIFEST_PATH, help="Manifest path in the store repository.")
    publish_parser.add_argument(
        "--release-owner",
        default="",
        help="Override the GitHub owner used only for the release tag and APK asset.",
    )
    publish_parser.add_argument(
        "--release-repo",
        default="",
        help="Override the GitHub repository used only for the release tag and APK asset.",
    )
    publish_parser.add_argument("--apk-path", default="", help="Use an existing APK instead of discovering one.")
    publish_parser.add_argument("--expected-sha256", default="", help="SHA-256 atteso dell'APK: se è un altro file non si pubblica.")
    publish_parser.add_argument("--wear-apk", default="", help="APK per orologio da affiancare a --apk-path. Vuoto equivale a omesso.")
    publish_parser.add_argument("--build-tools", default="", help="Solo con --wear-apk, cartella della versione dei Build Tools.")
    publish_parser.add_argument("--task", default="", help="Explicit Gradle release task.")
    publish_parser.add_argument("--skip-build", action="store_true", help="Skip the Gradle build step.")
    publish_parser.add_argument("--force", action="store_true", help="Salta solo il confronto di versione del telefono.")
    mode = publish_parser.add_mutually_exclusive_group()
    mode.add_argument("--dry-run", dest="dry_run", action="store_true", help="Simula senza scritture.")
    mode.add_argument("--publish", dest="dry_run", action="store_false", help="Crea la release e scrive i manifest.")
    # Senza flag: simulazione solo con --wear-apk; il solo telefono pubblica come prima.
    publish_parser.set_defaults(dry_run=None)
    return parser


def add_common_arguments(parser: argparse.ArgumentParser) -> None:
    parser.add_argument(
        "--repo-root",
        default=".",
        help="Repository root to inspect. Default: current working directory.",
    )
    parser.add_argument(
        "--module",
        default="",
        help="Hint for the Android application module name or path.",
    )


def default_repo_root() -> Path:
    env_repo_root = os.getenv("PAMPA_STORE_REPO_ROOT", "").strip()
    if env_repo_root:
        return Path(env_repo_root).expanduser().resolve()
    resolved = Path(__file__).resolve()
    try:
        return resolved.parents[3]
    except IndexError:
        return Path.cwd()


def probe_from_params(params: dict[str, Any] | None) -> dict[str, Any]:
    return probe(build_probe_namespace(params))


def publish_from_params(params: dict[str, Any] | None) -> dict[str, Any]:
    return publish(build_publish_namespace(params))


def build_probe_namespace(params: dict[str, Any] | None) -> argparse.Namespace:
    source = params or {}
    repo_root = coerce_string(source.get("repoRoot")) or str(default_repo_root())
    return argparse.Namespace(
        command="probe",
        repo_root=repo_root,
        module=coerce_string(source.get("module")),
        repo_owner=coerce_string(source.get("repoOwner")),
        repo_name=coerce_string(source.get("repoName")),
    )


def build_publish_namespace(params: dict[str, Any] | None) -> argparse.Namespace:
    source = params or {}
    channel = coerce_string(source.get("channel"))
    if not channel:
        raise SkillError("Missing required field 'channel'.")
    if channel not in {"stable", "beta"}:
        raise SkillError("Field 'channel' must be either 'stable' or 'beta'.")

    unknown = source.keys() - PUBLISH_TOOL_INPUT_SCHEMA["properties"].keys()
    if any(key.lower().startswith("wear") for key in unknown):
        raise SkillError("Parametro per orologio sconosciuto. Usare wearApk per indicare il percorso.")
    if unknown:
        warnings.warn(f"Parametri MCP ignorati: {', '.join(sorted(unknown))}", stacklevel=2)

    wear_apk = coerce_string(source.get("wearApk"))
    live = coerce_bool(source["publish"]) if source.get("publish") is not None else None
    dry = coerce_bool(source["dryRun"]) if source.get("dryRun") is not None else None
    if live is not None and dry is not None and live == dry:
        raise SkillError("Flag incoerenti. Per pubblicare impostare publish a true e omettere dryRun.")
    dry_run = dry if dry is not None else (None if live is None else not live)
    if wear_apk and dry_run is False and live is not True:
        raise SkillError("Con wearApk la pubblicazione richiede publish: true esplicito.")

    repo_root = coerce_string(source.get("repoRoot")) or str(default_repo_root())
    return argparse.Namespace(
        command="publish",
        repo_root=repo_root,
        module=coerce_string(source.get("module")),
        channel=channel,
        repo_owner=coerce_string(source.get("repoOwner")),
        repo_name=coerce_string(source.get("repoName")),
        version=coerce_string(source.get("version")),
        app_id=coerce_string(source.get("appId")),
        app_name=coerce_string(source.get("appName")),
        package_name=coerce_string(source.get("packageName")),
        description=coerce_string(source.get("description")),
        developer=coerce_string(source.get("developer")),
        category=coerce_string(source.get("category")),
        changelog=coerce_string(source.get("changelog")),
        changelog_file=coerce_string(source.get("changelogFile")),
        manifest_path=coerce_string(source.get("manifestPath")) or DEFAULT_MANIFEST_PATH,
        store_owner=coerce_string(source.get("storeOwner")),
        store_repo=coerce_string(source.get("storeRepo")),
        store_manifest_path=coerce_string(source.get("storeManifestPath")) or DEFAULT_MANIFEST_PATH,
        release_owner=coerce_string(source.get("releaseOwner")),
        release_repo=coerce_string(source.get("releaseRepo")),
        apk_path=coerce_string(source.get("apkPath")),
        expected_sha256=coerce_string(source.get("expectedSha256")),
        wear_apk=wear_apk,
        from_mcp=True,
        build_tools=coerce_string(source.get("buildTools")),
        task=coerce_string(source.get("task")),
        skip_build=coerce_bool(source.get("skipBuild")),
        force=coerce_bool(source.get("force")),
        dry_run=dry_run,
    )


def coerce_string(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, str):
        return value.strip()
    return str(value).strip()


def coerce_bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return bool(value)
    if isinstance(value, str):
        normalized = value.strip().lower()
        if normalized in {"1", "true", "yes", "on"}:
            return True
        if normalized in {"0", "false", "no", "off", ""}:
            return False
    return False


def probe(args: argparse.Namespace) -> dict[str, Any]:
    repo_root = Path(args.repo_root).resolve()
    ensure_repo_root(repo_root)
    remote = resolve_repository(args.repo_owner, args.repo_name, repo_root)
    project_name = discover_project_name(repo_root)
    modules = discover_android_modules(repo_root)
    selected_module = choose_module(modules, args.module)
    apk_candidates = find_release_apks(repo_root, selected_module["module_dir"] if selected_module else None)
    token = resolve_token(required=False)

    return {
        "repoRoot": str(repo_root),
        "projectName": project_name,
        "repository": remote,
        "tokenPresent": bool(token),
        "gradleWrapper": str(find_gradle_wrapper(repo_root)) if has_gradle_wrapper(repo_root) else "",
        "selectedModule": serialize_module(selected_module),
        "modules": [serialize_module(module) for module in modules],
        "apkCandidates": [serialize_apk(path) for path in apk_candidates[:5]],
        "notes": build_probe_notes(remote, selected_module, token, apk_candidates),
    }


def resolve_dry_run(args: argparse.Namespace) -> bool:
    """Senza scelta esplicita: simulazione con l'APK dell'orologio, pubblicazione per il solo telefono."""
    if args.dry_run is None:
        return bool(coerce_string(getattr(args, "wear_apk", "")))
    return bool(args.dry_run)


def publish(args: argparse.Namespace) -> dict[str, Any]:
    args.dry_run = resolve_dry_run(args)
    wear_apk = coerce_string(getattr(args, "wear_apk", ""))
    wear_path = Path(wear_apk).expanduser().resolve() if wear_apk else None
    if wear_path and not args.apk_path.strip():
        raise SkillError("Con --wear-apk serve anche l'APK firmato del telefono (--apk-path / apkPath).")
    repo_root = Path(args.repo_root).resolve()
    ensure_repo_root(repo_root)
    token = resolve_token(required=not args.dry_run)
    repository = resolve_repository(args.repo_owner, args.repo_name, repo_root)
    if not repository["repoOwner"] or not repository["repoName"]:
        raise SkillError(
            "Unable to determine the GitHub repository. Configure origin or pass --repo-owner and --repo-name."
        )
    source_preflight = inspect_source_preflight(repo_root)
    if not args.dry_run:
        require_source_publish_preflight(source_preflight)

    modules = discover_android_modules(repo_root)
    selected_module = choose_module(modules, args.module)
    if not selected_module and not args.apk_path:
        raise SkillError("No Android application module found. Pass --apk-path for an already-built APK.")

    app_manifest_path = args.manifest_path.strip() or DEFAULT_MANIFEST_PATH
    app_manifest, app_manifest_sha = load_app_manifest(
        repository["repoOwner"],
        repository["repoName"],
        app_manifest_path,
        token,
        allow_missing=not wear_path,
    )

    app_id = resolve_app_id(args, repository, app_manifest)
    refuse_retired(app_id)
    app_name = resolve_app_name(args, repository, repo_root, app_manifest, selected_module)
    package_name = resolve_package_name(args, app_manifest, selected_module)
    channel = args.channel
    if wear_path:
        if not app_manifest or not package_name or package_name != app_manifest_get(app_manifest, "packageName"):
            raise SkillError("Serve il manifest esistente con app.packageName invariato.")
        if app_id != app_manifest_get(app_manifest, "id") or (
            (app_id == "pampa-store") != (package_name == android_apk.STORE_PACKAGE)
        ):
            raise SkillError("app.id incoerente con il manifest o con il pacchetto dello Store.")
        wear_manifest.check_repository(package_name, app_manifest["app"].get("repository"))
        tools = android_apk.build_tools_dir(
            getattr(args, "build_tools", ""), from_mcp=getattr(args, "from_mcp", False),
        )
        apk_path = resolve_apk_path(args, repo_root, selected_module)
        apk_stats = android_apk.inspect_apk(apk_path, tools)
        version = apk_stats["versionName"]
        version_code = apk_stats.get("versionCode")
        if args.version and args.version != version:
            raise SkillError(f"versionName del telefono ({version}) diverso da --version.")
    else:
        version = resolve_version(args, app_manifest, selected_module)
    release_tag = f"{channel}-{app_id}-v{version}"
    if wear_path and app_manifest_get(app_manifest, channel, "releaseTag") == release_tag:
        raise SkillError(
            f"Il manifest dell'app indica già il tag {release_tag}. Recupero dopo un'interruzione: "
            "verificare gli SHA-256 di entrambi gli APK nella release e completare solo le modifiche "
            "eventualmente mancanti nell'indice Store. Non ripubblicare lo stesso tag."
        )
    # La stessa versione è già nel manifest: può essere un secondo lancio dopo un'interruzione. Lo dice l'APK, più sotto.
    again = (
        not wear_path and bool(args.apk_path.strip())
        and app_manifest_get(app_manifest, channel, "releaseTag") == release_tag
        and app_manifest_get(app_manifest, channel, "version") == version
    )
    if not args.force and not again:
        ensure_version_is_newer(app_manifest, channel, version)
    changelog = resolve_changelog(args, version)
    description = resolve_description(args, app_manifest, app_name)
    developer = resolve_field(args.developer, app_manifest_get(app_manifest, "developer"), "Pampa")
    category = resolve_field(args.category, app_manifest_get(app_manifest, "category"), "General")

    if not wear_path:
        # Come in 1296869, risolvere anche il changelog prima dell'eventuale build.
        apk_path = resolve_apk_path(args, repo_root, selected_module)
        apk_stats = inspect_apk(apk_path)
        version_code = android_apk.phone_version_code(
            apk_path, getattr(args, "build_tools", ""), from_mcp=getattr(args, "from_mcp", False),
        )
    # Una stabile prende anche il posto della beta: il codice non deve scendere per nessuno dei due canali.
    published = (app_manifest or {}).get("app") or {}
    codes = [(published.get(name) or {}).get("versionCode") for name in ({channel, "beta"} if channel == "stable" else {channel})]
    previous_code = max((code for code in codes if isinstance(code, int)), default=None)
    if version_code is not None and previous_code is not None and version_code < previous_code:
        raise SkillError(f"versionCode {version_code} è più basso di quello pubblicato ({previous_code}): Android non lo installerebbe.")
    check_expected_sha256(getattr(args, "expected_sha256", ""), apk_path, apk_stats)
    in_manifest = again and app_manifest["app"][channel].get("sha256") == apk_stats["sha256"]
    if again and not in_manifest:
        raise SkillError(f"{app_name} {version} è già nel manifest con un altro APK. Serve una versione nuova.")
    asset_name = f"{app_id}-{version}.apk"
    release_name = f"{app_name} {version}" if channel == "stable" else f"{app_name} Beta {version}"

    store_owner = args.store_owner.strip() or os.getenv("PAMPA_REPO_OWNER", "").strip() or DEFAULT_STORE_OWNER
    store_repo = args.store_repo.strip() or os.getenv("PAMPA_REPO_NAME", "").strip() or DEFAULT_STORE_REPO
    store_manifest_path = args.store_manifest_path.strip() or DEFAULT_MANIFEST_PATH
    release_repository = resolve_release_repository(
        source_repository=repository,
        store_owner=store_owner,
        store_repo=store_repo,
        app_id=app_id,
        package_name=package_name,
        release_owner=args.release_owner.strip() or os.getenv("PAMPA_RELEASE_OWNER", "").strip(),
        release_repo=args.release_repo.strip() or os.getenv("PAMPA_RELEASE_REPO", "").strip(),
    )
    if wear_path:
        wear_manifest.check_repository(package_name, release_repository)
        wear_manifest.check_repository(android_apk.STORE_PACKAGE, {"repoOwner": store_owner, "repoName": store_repo})
    else:
        protect_wear_repository((app_manifest or {}).get("app"), release_repository)
    release_target_commitish = resolve_release_target_commitish(
        source_repository=repository,
        release_repository=release_repository,
        source_commit_sha=source_preflight["commitSha"],
        token=token,
    )
    release_body = build_release_body(
        changelog=changelog,
        source_repository=repository,
        source_commit_sha=source_preflight["commitSha"],
    )

    store_manifest, store_manifest_sha = load_store_manifest(
        store_owner,
        store_repo,
        store_manifest_path,
        token,
        allow_missing=not wear_path,
    )

    if not wear_path and app_id == "pampa-store":
        protect_wear_repository((store_manifest or {}).get("storeReleases"), release_repository)

    version_info = build_version_info(
        version=version,
        changelog=changelog,
        release_tag=release_tag,
        asset_name=asset_name,
        size_bytes=apk_stats["sizeBytes"],
        sha256=apk_stats["sha256"],
        version_code=version_code,
    )
    if in_manifest:
        version_info = deep_copy(app_manifest["app"][channel])
    # Which branch the store should read the app manifest from.
    #
    # It used to be written as the empty string, always. The store app reads that
    # as "main" — `ref.ifBlank { "main" }` in its own Models.kt — so an app whose
    # default branch is anything else has its manifest fetched from a branch that
    # does not exist, and appears in the store as HTTP 404. Fluidify is on
    # master, which is how this was found.
    source_ref = get_repository_default_branch(
        owner=repository["repoOwner"],
        repo=repository["repoName"],
        token=token,
    )

    updated_app_manifest = deep_copy(app_manifest) if in_manifest else upsert_app_manifest(
        existing_manifest=app_manifest,
        repo_owner=repository["repoOwner"],
        repo_name=repository["repoName"],
        manifest_path=app_manifest_path,
        app_id=app_id,
        app_name=app_name,
        description=description,
        package_name=package_name,
        developer=developer,
        category=category,
        channel=channel,
        version_info=version_info,
        release_owner=release_repository["repoOwner"],
        release_repo=release_repository["repoName"],
        ref=source_ref,
    )
    updated_store_manifest = upsert_store_manifest(
        existing_manifest=store_manifest,
        store_owner=store_owner,
        store_repo=store_repo,
        app_id=app_id,
        repo_owner=repository["repoOwner"],
        repo_name=repository["repoName"],
        manifest_path=app_manifest_path,
        channel=channel,
        version_info=version_info,
        ref=source_ref,
        release_owner=release_repository["repoOwner"],
        release_repo=release_repository["repoName"],
    )

    wear_asset = None
    if wear_path:
        if app_id == "pampa-store":
            previous = (store_manifest or {}).get("storeReleases") or {}
            if "repository" in previous:
                wear_manifest.check_repository(package_name, previous["repository"])
            destination = updated_store_manifest["storeReleases"]
        else:
            destination = updated_app_manifest["app"]
        wear_stats = android_apk.inspect_apk(wear_path, tools, wear=True)
        wear_version = wear_manifest.add_release(
            destination, package_name, channel, apk_stats, wear_stats, version_info, app_id,
        )
        wear_asset = {"path": str(wear_path), "assetName": wear_version["apkAsset"], **wear_stats}
        check_watch_package_unique(updated_store_manifest, app_id, package_name, token)
        checks = [
            "Telefono: ZIP, firma verificata con apksigner, dimensione e SHA-256.",
            "Telefono: assenti feature watch, WEAR_APK e wearable.standalone, anche se false.",
            "WatchTrust: pacchetto unico nel catalogo, repository e firmatari attuali di entrambi gli APK.",
            "Orologio: feature watch e WEAR_APK=true in application, APK unico senza split.",
            "Orologio: firma verificata, SHA-256, 1 byte–100 MiB, minSdk ≥ 33 e targetSdk ≥ 35.",
            "Orologio: ABI ammesse, almeno una a 64 bit e allineamento a 16 KB se ci sono librerie native.",
            "Canali e storico: versionCode crescente per il canale, un solo SHA-256 per codice.",
            "Stesso releaseTag del telefono, tag libero e nessuna sostituzione di asset.",
        ]

    existing_release = find_release(
        owner=release_repository["repoOwner"], repo=release_repository["repoName"], tag=release_tag, token=token,
    ) if wear_path or not args.dry_run else None
    if existing_release is not None and wear_path:
        raise SkillError(f"Il tag {release_tag} esiste già. " + recovery_notes(release_repository, release_tag))
    if in_manifest and existing_release is None and not args.dry_run:
        raise SkillError(f"{release_tag} è nel manifest ma la sua release non c'è: va guardato a mano, non ho scritto niente.")
    asset_there = existing_release is not None and check_resumable(existing_release, release_target_commitish, asset_name, apk_stats)

    summary: dict[str, Any] = {
        "mode": "dry-run" if args.dry_run else "publish",
        "repoRoot": str(repo_root),
        "repository": repository,
        "releaseRepository": release_repository,
        "sourceProvenance": {
            "repoOwner": repository["repoOwner"],
            "repoName": repository["repoName"],
            "commitSha": source_preflight["commitSha"],
        },
        "sourcePreflight": source_preflight,
        "releasePlan": {
            "targetCommitish": release_target_commitish,
            "body": release_body,
        },
        "channel": channel,
        "appId": app_id,
        "appName": app_name,
        "packageName": package_name,
        "version": version,
        "releaseTag": release_tag,
        "releaseName": release_name,
        "appManifestPath": app_manifest_path,
        "storeRepository": {
            "repoOwner": store_owner,
            "repoName": store_repo,
            "manifestPath": store_manifest_path,
        },
        "apk": {
            "path": str(apk_path),
            "assetName": asset_name,
            **apk_stats,
        },
        "selectedModule": serialize_module(selected_module),
        "appManifestPreview": updated_app_manifest,
        "storeEntryPreview": find_store_entry(updated_store_manifest, app_id),
        "storeReleasePreview": (
            deep_copy(updated_store_manifest.get("storeReleases") or {})
            if app_id == "pampa-store"
            else None
        ),
    }

    if wear_path:
        summary.update(checks=checks, wearApk=wear_asset, storeManifestPreview=updated_store_manifest)

    if args.dry_run:
        if wear_path:
            dry_run_notes = [
                "Simulazione completata senza scritture su GitHub.",
                "Per pubblicare usare --publish o il parametro MCP publish impostato a true.",
                recovery_notes(release_repository, release_tag),
            ]
        else:
            dry_run_notes = [
                "Dry-run completed. No GitHub release or manifest update was pushed.",
                "Review the previews, then rerun without dryRun.",
            ]
            if not token:
                dry_run_notes.append("No GitHub token was available, so remote manifests were not fetched during the dry-run.")
        if not source_preflight["ready"]:
            dry_run_notes.append(
                "Live publish preflight is not ready: " + "; ".join(source_preflight["issues"])
            )
        summary["notes"] = dry_run_notes
        return summary

    # Verifica di nuovo entrambi i file prima della prima scrittura.
    assets = [(asset_name, read_inspected_apk(apk_path, apk_stats))]
    if wear_asset and wear_path:
        assets.append((wear_asset["assetName"], read_inspected_apk(wear_path, wear_asset)))

    stage = "creazione della release"
    already: list[str] = []
    try:
        if existing_release is not None:
            already.append("release")
            release_payload = existing_release
            drop_unfinished_asset(release_repository, existing_release, asset_name, token)
        else:
            release_payload = create_release(
                owner=release_repository["repoOwner"],
                repo=release_repository["repoName"],
                token=token,
                tag=release_tag,
                name=release_name,
                body=release_body,
                prerelease=(channel == "beta"),
                target_commitish=release_target_commitish,
            )

        if asset_there:
            already.append("APK")
            assets = []
        for name, payload in assets:
            stage = f"caricamento di {name}"
            upload_asset(
                upload_url=release_payload["upload_url"],
                token=token,
                asset_name=name,
                content_type="application/vnd.android.package-archive",
                payload=payload,
            )

        stage = "aggiornamento del manifest app"
        if in_manifest:
            already.append("manifest dell'app")
        else:
            upsert_remote_file(
                owner=repository["repoOwner"],
                repo=repository["repoName"],
                manifest_path=app_manifest_path,
                token=token,
                content=updated_app_manifest,
                existing_sha=app_manifest_sha,
                create_message=f"Inizializza manifest app {app_id}",
                update_message=f"Aggiorna manifest app {app_id}",
            )
        stage = "aggiornamento dell’indice Store"
        if updated_store_manifest == store_manifest:
            # Niente da cambiare, niente commit: l'indice resta quello che gli Store hanno già letto.
            if in_manifest:
                already.append("indice dello Store")
        else:
            upsert_remote_file(
                owner=store_owner,
                repo=store_repo,
                manifest_path=store_manifest_path,
                token=token,
                content=updated_store_manifest,
                existing_sha=store_manifest_sha,
                create_message="Inizializza indice store",
                update_message="Aggiorna indice store",
            )
    except (SkillError, OSError, http.client.HTTPException, KeyError) as exc:
        if not wear_path:
            raise
        raise SkillError(
            f"Release interrotta durante {stage}: {exc}. " + recovery_notes(release_repository, release_tag)
        ) from exc

    summary["release"] = {
        "id": release_payload.get("id"),
        "htmlUrl": release_payload.get("html_url", ""),
        "uploadUrl": release_payload.get("upload_url", ""),
        "prerelease": bool(release_payload.get("prerelease")),
    }
    summary["notes"] = [
        "Release pushed to GitHub.",
        "App manifest and store index updated.",
    ]
    if already:
        summary["alreadyPublished"] = already
        summary["notes"] = [
            "Secondo lancio: era già a posto " + ", ".join(already) + ".",
            "Non c'era niente da fare." if len(already) == 4 else "Ho completato il resto.",
        ]
    return summary


def check_expected_sha256(expected: str, apk_path: Path, apk_stats: dict[str, Any]) -> None:
    """La lista delle impronte la tiene chi coordina l'uscita: si ricalcola qui, sul file che sta per partire."""
    wanted = coerce_string(expected).lower()
    if not wanted:
        return
    if not re.fullmatch(r"[0-9a-f]{64}", wanted):
        raise SkillError("L'impronta attesa non è uno SHA-256: servono 64 cifre esadecimali.")
    if wanted != apk_stats["sha256"]:
        raise SkillError(f"'{apk_path}' non è l'APK atteso: SHA-256 {apk_stats['sha256']}, atteso {wanted}. Non ho pubblicato niente.")


def check_resumable(release: dict[str, Any], commitish: str, asset_name: str, apk_stats: dict[str, Any]) -> bool:
    """Una release che c'è già si riprende solo se è questa: stesso commit, e l'APK che manca o è lo stesso file. Vero se c'è già."""
    tag = release.get("tag_name", "")
    if release.get("target_commitish") != commitish:
        raise SkillError(f"Release tag '{tag}' already exists: punta al commit {release.get('target_commitish')}, non a {commitish}.")
    asset = next((a for a in release.get("assets") or [] if a.get("name") == asset_name), None)
    if asset is None or asset.get("state") != "uploaded":
        return False
    if asset.get("size") != apk_stats["sizeBytes"] or asset.get("digest") != f"sha256:{apk_stats['sha256']}":
        raise SkillError(f"Release tag '{tag}' already exists: il suo {asset_name} non è questo APK, o GitHub non ne dice l'impronta.")
    return True


def drop_unfinished_asset(repository: dict[str, str], release: dict[str, Any], asset_name: str, token: str) -> None:
    """Un caricamento interrotto lascia un file a metà che occupa il nome."""
    for asset in release.get("assets") or []:
        if asset.get("name") == asset_name and asset.get("state") != "uploaded":
            url = f"https://api.github.com/repos/{repository['repoOwner']}/{repository['repoName']}/releases/assets/{asset['id']}"
            github_request("DELETE", url, token=token)


def recovery_notes(repository: dict[str, str], tag: str) -> str:
    repo = f"{repository['repoOwner']}/{repository['repoName']}"
    return (
        f"Recupero in caso di interruzione: controllare la release con gh release view {tag} --repo {repo}. "
        "Verificare entrambi gli APK, i loro SHA-256 e i due manifest. Se manca un asset, completare "
        "la release con il file originale. Aggiornare solo i manifest rimasti indietro dopo la verifica. "
        "Il publisher non sostituisce asset e non riprende un tag esistente."
    )


def protect_wear_repository(previous: dict[str, Any] | None, repository: dict[str, str]) -> None:
    """Il solo telefono deve conservare l'origine degli asset Wear e lasciare intatto lo storico."""
    if not previous or previous.get("wear") is None:
        return
    before = previous.get("repository")
    if not isinstance(before, dict) or any(before.get(k) != repository[k] for k in ("repoOwner", "repoName")):
        raise SkillError("Impossibile cambiare repository con una sezione wear già pubblicata. "
                         "Mantenere releaseOwner e releaseRepo degli APK esistenti.")


def check_watch_package_unique(index: dict[str, Any], app_id: str, package: str, token: str | None) -> None:
    """Come checkWatchPackages, contare anche le app del solo telefono."""
    found = False
    for entry in index["apps"]:
        if entry["id"] == app_id:
            if found:
                raise SkillError(f"Voce duplicata nell'indice: {app_id}.")
            found = True
            continue
        manifest, _ = load_app_manifest(
            entry["repoOwner"], entry["repoName"], entry["manifestPath"], token,
            allow_missing=False, ref="" if is_frozen(entry["ref"]) else entry["ref"] or "main",
        )
        other = app_manifest_get(manifest, "packageName")
        if not other:
            raise SkillError(f"packageName mancante nel manifest di {entry['id']}.")
        if other == package:
            raise SkillError(f"Pacchetto duplicato nel catalogo: {package} è già in {entry['id']}.")


def ensure_repo_root(repo_root: Path) -> None:
    if not repo_root.exists():
        raise SkillError(f"Repository root does not exist: {repo_root}")


def build_probe_notes(
    remote: dict[str, str],
    selected_module: dict[str, Any] | None,
    token: str | None,
    apk_candidates: list[Path],
) -> list[str]:
    notes: list[str] = []
    if not remote["repoOwner"] or not remote["repoName"]:
        notes.append("GitHub repository not detected from origin. Pass repoOwner and repoName if needed.")
    if not selected_module:
        notes.append("No Android application module detected.")
    if not token:
        notes.append("No GitHub token found in PAMPA_GH_TOKEN, GITHUB_TOKEN, or GH_TOKEN.")
    if not apk_candidates:
        notes.append("No release APK found yet. Build a release or run publish without skipBuild.")
    return notes


def resolve_token(required: bool) -> str | None:
    for env_name in ("PAMPA_GH_TOKEN", "GITHUB_TOKEN", "GH_TOKEN"):
        value = os.getenv(env_name, "").strip()
        if value:
            return value
    if required:
        raise SkillError("Missing GitHub token. Set PAMPA_GH_TOKEN, GITHUB_TOKEN, or GH_TOKEN.")
    return None


def resolve_repository(repo_owner: str, repo_name: str, repo_root: Path) -> dict[str, str]:
    if repo_owner.strip() and repo_name.strip():
        return {
            "repoOwner": repo_owner.strip(),
            "repoName": repo_name.strip(),
        }

    remote_url = discover_git_remote(repo_root)
    if not remote_url:
        return {"repoOwner": repo_owner.strip(), "repoName": repo_name.strip()}

    parsed = parse_github_remote(remote_url)
    return {
        "repoOwner": repo_owner.strip() or parsed.get("repoOwner", ""),
        "repoName": repo_name.strip() or parsed.get("repoName", ""),
    }


def resolve_release_repository(
    source_repository: dict[str, str],
    store_owner: str,
    store_repo: str,
    app_id: str,
    package_name: str,
    release_owner: str = "",
    release_repo: str = "",
) -> dict[str, str]:
    is_pampa_store = app_id == "pampa-store" or package_name == "com.pampa.store"
    default_owner = store_owner if is_pampa_store else source_repository["repoOwner"]
    default_repo = store_repo if is_pampa_store else source_repository["repoName"]
    return {
        "repoOwner": release_owner.strip() or default_owner,
        "repoName": release_repo.strip() or default_repo,
    }


def repositories_match(left: dict[str, str], right: dict[str, str]) -> bool:
    return (
        left.get("repoOwner", "").strip().casefold() == right.get("repoOwner", "").strip().casefold()
        and left.get("repoName", "").strip().casefold() == right.get("repoName", "").strip().casefold()
    )


def resolve_release_target_commitish(
    source_repository: dict[str, str],
    release_repository: dict[str, str],
    source_commit_sha: str,
    token: str | None,
) -> str:
    if repositories_match(source_repository, release_repository):
        return source_commit_sha.strip()
    return get_repository_default_branch(
        owner=release_repository["repoOwner"],
        repo=release_repository["repoName"],
        token=token,
    )


def build_release_body(
    changelog: str,
    source_repository: dict[str, str],
    source_commit_sha: str,
) -> str:
    source_name = f"{source_repository['repoOwner']}/{source_repository['repoName']}"
    commit_sha = source_commit_sha.strip()
    provenance = f"Source: {source_name}@{commit_sha}" if commit_sha else f"Source: {source_name}@unavailable"
    return f"{changelog.strip()}\n\n---\n{provenance}"


def inspect_source_preflight(repo_root: Path) -> dict[str, Any]:
    commit_process = run_command(["git", "rev-parse", "HEAD"], cwd=repo_root, check=False)
    commit_sha = commit_process.stdout.strip() if commit_process.returncode == 0 else ""

    status_process = run_command(
        ["git", "status", "--porcelain", "--untracked-files=normal"],
        cwd=repo_root,
        check=False,
    )
    worktree_clean = status_process.returncode == 0 and not status_process.stdout.strip()

    upstream_process = run_command(
        ["git", "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{upstream}"],
        cwd=repo_root,
        check=False,
    )
    upstream = upstream_process.stdout.strip() if upstream_process.returncode == 0 else ""
    head_in_upstream = False
    if commit_sha and upstream:
        ancestor_process = run_command(
            ["git", "merge-base", "--is-ancestor", commit_sha, upstream],
            cwd=repo_root,
            check=False,
        )
        head_in_upstream = ancestor_process.returncode == 0
    if commit_sha and not head_in_upstream:
        # A release folder can sit on a detached commit, or on a branch of its own. What
        # matters is that origin already has the commit: a push of it says so here too.
        remote_process = run_command(
            ["git", "for-each-ref", "--count=1", f"--contains={commit_sha}", "--format=%(refname:short)", "refs/remotes/origin"],
            cwd=repo_root,
            check=False,
        )
        if remote_process.returncode == 0 and remote_process.stdout.strip():
            upstream, head_in_upstream = remote_process.stdout.strip(), True

    issues: list[str] = []
    if not commit_sha:
        issues.append("source HEAD is unavailable")
    if not worktree_clean:
        issues.append("source worktree is not clean")
    if not upstream:
        issues.append("source branch has no upstream")
    elif not head_in_upstream:
        issues.append("source HEAD is not included in its upstream")

    return {
        "ready": not issues,
        "commitSha": commit_sha,
        "worktreeClean": worktree_clean,
        "upstream": upstream,
        "headIncludedInUpstream": head_in_upstream,
        "issues": issues,
    }


def require_source_publish_preflight(preflight: dict[str, Any]) -> None:
    if preflight.get("ready"):
        return
    issues = "; ".join(str(issue) for issue in preflight.get("issues") or [])
    raise SkillError(
        "Source publish preflight failed: "
        f"{issues}. Commit all source changes and push HEAD to the configured upstream before publishing."
    )


def discover_git_remote(repo_root: Path) -> str:
    try:
        process = run_command(
            ["git", "remote", "get-url", "origin"],
            cwd=repo_root,
            check=False,
        )
    except SkillError:
        return ""
    return process.stdout.strip()


def parse_github_remote(remote_url: str) -> dict[str, str]:
    patterns = (
        r"github\.com[:/](?P<owner>[^/]+)/(?P<repo>[^/]+?)(?:\.git)?/?$",
        r"ssh://git@github\.com/(?P<owner>[^/]+)/(?P<repo>[^/]+?)(?:\.git)?/?$",
    )
    for pattern in patterns:
        match = re.search(pattern, remote_url)
        if match:
            return {
                "repoOwner": match.group("owner").strip(),
                "repoName": match.group("repo").strip(),
            }
    return {"repoOwner": "", "repoName": ""}


def discover_project_name(repo_root: Path) -> str:
    settings_files = (
        repo_root / "settings.gradle.kts",
        repo_root / "settings.gradle",
    )
    for path in settings_files:
        if not path.exists():
            continue
        content = path.read_text(encoding="utf-8", errors="ignore")
        match = re.search(r'rootProject\.name\s*=\s*"([^"]+)"', content)
        if match:
            return match.group(1).strip()
    return repo_root.name


def discover_android_modules(repo_root: Path) -> list[dict[str, Any]]:
    modules: list[dict[str, Any]] = []
    for gradle_file in iter_gradle_files(repo_root):
        content = gradle_file.read_text(encoding="utf-8", errors="ignore")
        if not is_android_application_gradle(content):
            continue
        module_dir = gradle_file.parent
        relative_path = module_dir.relative_to(repo_root)
        module_name = "." if str(relative_path) == "." else relative_path.as_posix()
        task = "assembleRelease" if module_name == "." else ":" + ":".join(relative_path.parts) + ":assembleRelease"
        modules.append(
            {
                "module_name": module_name,
                "module_dir": module_dir,
                "gradle_file": gradle_file,
                "release_task": task,
                "version": extract_gradle_value(content, "versionName"),
                "application_id": extract_gradle_value(content, "applicationId"),
                "namespace": extract_gradle_value(content, "namespace"),
            }
        )
    return sorted(modules, key=module_sort_key)


def iter_gradle_files(repo_root: Path) -> list[Path]:
    results: list[Path] = []
    for pattern in ("build.gradle", "build.gradle.kts"):
        for path in repo_root.rglob(pattern):
            if should_skip_path(path):
                continue
            results.append(path)
    return results


def should_skip_path(path: Path) -> bool:
    skip_names = {".git", ".gradle", "build", ".idea", ".kotlin", "node_modules"}
    return any(part in skip_names for part in path.parts)


def is_android_application_gradle(content: str) -> bool:
    patterns = (
        r'id\s*\(\s*["\']com\.android\.application["\']\s*\)(?!\s*apply\s+false)',
        r'id\s+["\']com\.android\.application["\'](?!\s*apply\s+false)',
        r'alias\s*\(\s*libs\.plugins\.androidApplication\s*\)(?!\s*apply\s+false)',
        r'alias\s*\(\s*libs\.plugins\.android\.application\s*\)(?!\s*apply\s+false)',
    )
    return any(re.search(pattern, content) for pattern in patterns)


def extract_gradle_value(content: str, key: str) -> str:
    patterns = (
        rf"{key}\s*=\s*\"([^\"]+)\"",
        rf"{key}\s*=\s*'([^']+)'",
        rf"{key}\s+\"([^\"]+)\"",
        rf"{key}\s+'([^']+)'",
    )
    for pattern in patterns:
        match = re.search(pattern, content)
        if match:
            return match.group(1).strip()
    return ""


def module_sort_key(module: dict[str, Any]) -> tuple[int, int, str]:
    name = module["module_name"]
    preferred = {
        "app": 0,
        "androidApp": 1,
        "mobile": 2,
        ".": 3,
    }
    score = preferred.get(name.split("/")[-1], 10)
    return (score, len(Path(name).parts), name)


def choose_module(modules: list[dict[str, Any]], module_hint: str) -> dict[str, Any] | None:
    if not modules:
        return None
    hint = module_hint.strip()
    if not hint:
        return modules[0]

    hint_normalized = hint.replace("\\", "/").strip("/")
    for module in modules:
        module_name = module["module_name"].strip("./")
        if module_name == hint_normalized or module_name.split("/")[-1] == hint_normalized:
            return module
    raise SkillError(f"Android module '{module_hint}' not found.")


def serialize_module(module: dict[str, Any] | None) -> dict[str, Any] | None:
    if module is None:
        return None
    return {
        "moduleName": module["module_name"],
        "moduleDir": str(module["module_dir"]),
        "gradleFile": str(module["gradle_file"]),
        "releaseTask": module["release_task"],
        "version": module["version"],
        "applicationId": module["application_id"],
        "namespace": module["namespace"],
    }


def serialize_apk(path: Path) -> dict[str, Any]:
    stat = path.stat()
    return {
        "path": str(path),
        "sizeBytes": stat.st_size,
        "modifiedAt": int(stat.st_mtime),
    }


def has_gradle_wrapper(repo_root: Path) -> bool:
    return (repo_root / "gradlew").exists() or (repo_root / "gradlew.bat").exists()


def find_gradle_wrapper(repo_root: Path) -> Path:
    if os.name == "nt" and (repo_root / "gradlew.bat").exists():
        return repo_root / "gradlew.bat"
    if (repo_root / "gradlew").exists():
        return repo_root / "gradlew"
    if (repo_root / "gradlew.bat").exists():
        return repo_root / "gradlew.bat"
    raise SkillError(f"Gradle wrapper not found in {repo_root}")


def resolve_app_id(
    args: argparse.Namespace,
    repository: dict[str, str],
    app_manifest: dict[str, Any] | None,
) -> str:
    if args.app_id.strip():
        return slugify(args.app_id)
    existing_id = app_manifest_get(app_manifest, "id")
    if existing_id:
        return slugify(existing_id)
    base = repository["repoName"] or "android-app"
    return slugify(base)


def resolve_app_name(
    args: argparse.Namespace,
    repository: dict[str, str],
    repo_root: Path,
    app_manifest: dict[str, Any] | None,
    module: dict[str, Any] | None,
) -> str:
    if args.app_name.strip():
        return args.app_name.strip()
    existing = app_manifest_get(app_manifest, "name")
    if existing:
        return existing
    project_name = discover_project_name(repo_root)
    if project_name and project_name != repo_root.name:
        return project_name
    if repository["repoName"]:
        return title_from_slug(repository["repoName"])
    if module:
        return title_from_slug(module["module_name"].split("/")[-1])
    return title_from_slug(repo_root.name)


def resolve_package_name(
    args: argparse.Namespace,
    app_manifest: dict[str, Any] | None,
    module: dict[str, Any] | None,
) -> str:
    if args.package_name.strip():
        return args.package_name.strip()
    existing = app_manifest_get(app_manifest, "packageName")
    if existing:
        return existing
    if module:
        return module["application_id"] or module["namespace"] or ""
    return ""


def resolve_version(
    args: argparse.Namespace,
    app_manifest: dict[str, Any] | None,
    module: dict[str, Any] | None,
) -> str:
    if args.version.strip():
        return args.version.strip()
    if module and module["version"]:
        return module["version"]
    fallback = ""
    if app_manifest:
        fallback = (
            app_manifest_get(app_manifest, "beta", "version")
            or app_manifest_get(app_manifest, "stable", "version")
        )
    if fallback:
        return fallback
    raise SkillError("Unable to detect version. Pass version explicitly.")


def ensure_version_is_newer(
    app_manifest: dict[str, Any] | None,
    channel: str,
    version: str,
) -> None:
    current_version = app_manifest_get(app_manifest, channel, "version")
    if not current_version:
        return
    comparison = compare_release_versions(version, current_version)
    if comparison <= 0:
        raise SkillError(
            f"Version '{version}' is not newer than the current {channel} version '{current_version}'."
        )


def compare_release_versions(left: str, right: str) -> int:
    left_core, left_weight, left_label, left_prerelease_number = parse_version_components(left)
    right_core, right_weight, right_label, right_prerelease_number = parse_version_components(right)

    core_comparison = compare_core_parts(left_core, right_core)
    if core_comparison != 0:
        return core_comparison
    if left_weight != right_weight:
        return 1 if left_weight > right_weight else -1
    if left_label != right_label:
        return 1 if left_label > right_label else -1
    if left_prerelease_number != right_prerelease_number:
        return 1 if left_prerelease_number > right_prerelease_number else -1

    if left != right:
        return 1 if left > right else -1
    return 0


def parse_version_components(version: str) -> tuple[list[int], int, str, int]:
    normalized = version.strip().lower()
    match = re.match(
        r"^(?P<core>\d+(?:\.\d+)*)(?:(?:[-._]?)(?P<label>[a-z]+)(?:[-._]?(?P<number>\d+))?)?$",
        normalized,
    )
    if not match:
        return ([0], 50, normalized, 0)

    core_parts = [int(part) for part in match.group("core").split(".")]
    label = match.group("label") or ""
    number = int(match.group("number") or 0)
    prerelease_weight = {
        "snapshot": 0,
        "dev": 0,
        "alpha": 10,
        "a": 10,
        "beta": 20,
        "b": 20,
        "rc": 30,
        "pre": 30,
        "preview": 30,
        "": 100,
    }.get(label, 50)
    return (core_parts, prerelease_weight, label, number)


def compare_core_parts(left: list[int], right: list[int]) -> int:
    max_length = max(len(left), len(right))
    for index in range(max_length):
        left_value = left[index] if index < len(left) else 0
        right_value = right[index] if index < len(right) else 0
        if left_value != right_value:
            return 1 if left_value > right_value else -1
    return 0


def resolve_description(
    args: argparse.Namespace,
    app_manifest: dict[str, Any] | None,
    app_name: str,
) -> str:
    if args.description.strip():
        return args.description.strip()
    existing = app_manifest_get(app_manifest, "description")
    if existing:
        return existing
    return f"{app_name} Android app"


def resolve_field(explicit: str, existing: str, fallback: str) -> str:
    return explicit.strip() or existing or fallback


def resolve_changelog(args: argparse.Namespace, version: str) -> str:
    if args.changelog_file.strip():
        changelog_path = Path(args.changelog_file).resolve()
        if not changelog_path.exists():
            raise SkillError(f"Changelog file not found: {changelog_path}")
        text = changelog_path.read_text(encoding="utf-8-sig", errors="ignore").strip()
        if text:
            return text
    if args.changelog.strip():
        return args.changelog.strip()
    return f"Release {version}"


def resolve_apk_path(
    args: argparse.Namespace,
    repo_root: Path,
    module: dict[str, Any] | None,
) -> Path:
    if args.apk_path.strip():
        path = Path(args.apk_path).expanduser().resolve()
        if not path.exists():
            raise SkillError(f"APK not found: {path}")
        return path

    if not args.skip_build:
        build_release(repo_root, module, args.task)

    candidates = find_release_apks(repo_root, module["module_dir"] if module else None)
    if not candidates:
        raise SkillError("No release APK found after build. Pass apkPath if the output lives elsewhere.")
    return candidates[0]


def build_release(repo_root: Path, module: dict[str, Any] | None, explicit_task: str) -> None:
    wrapper = find_gradle_wrapper(repo_root)
    task = explicit_task.strip() or (module["release_task"] if module else "assembleRelease")
    command = [str(wrapper), task, "--no-daemon"]
    if wrapper.suffix == ".bat":
        command = ["cmd.exe", "/c", str(wrapper), task, "--no-daemon"]
    process = run_command(command, cwd=repo_root, check=False)
    if process.returncode != 0:
        output = (process.stdout + "\n" + process.stderr).strip()
        raise SkillError(
            f"Gradle release build failed for task '{task}'.\n{truncate_text(output, limit=1200)}"
        )


def find_release_apks(repo_root: Path, module_dir: Path | None) -> list[Path]:
    candidates: list[Path] = []
    search_roots: list[Path] = []
    if module_dir is not None:
        search_roots.append(module_dir / "build" / "outputs" / "apk" / "release")
    search_roots.append(repo_root)

    seen: set[Path] = set()
    for root in search_roots:
        if not root.exists():
            continue
        for path in root.rglob("*.apk"):
            if path in seen:
                continue
            seen.add(path)
            if should_skip_path(path):
                continue
            if is_unwanted_apk(path):
                continue
            candidates.append(path)
    candidates.sort(key=lambda path: path.stat().st_mtime, reverse=True)
    return candidates


def is_unwanted_apk(path: Path) -> bool:
    lowered = path.as_posix().lower()
    bad_markers = ("unsigned", "unaligned", "androidtest", "test/")
    if any(marker in lowered for marker in bad_markers):
        return True
    return False


def inspect_apk(apk_path: Path) -> dict[str, Any]:
    """Solo telefono. Mantiene i controlli ZIP e META-INF di 1296869 senza dipendenze Android."""
    validate_apk_is_valid_zip(apk_path)
    validate_apk_is_signed(apk_path)

    return {
        "sizeBytes": apk_path.stat().st_size,
        "sha256": sha256_file(apk_path),
    }


def validate_apk_is_valid_zip(apk_path: Path) -> None:
    """Verifica l'integrità dello ZIP."""
    import zipfile
    try:
        with zipfile.ZipFile(apk_path, 'r') as zip_ref:
            bad_file = zip_ref.testzip()
            if bad_file is not None:
                raise SkillError(f"APK is corrupted: bad file in archive: {bad_file}")
    except zipfile.BadZipFile as e:
        raise SkillError(f"APK file is not a valid ZIP archive: {e}")
    except Exception as e:
        raise SkillError(f"Failed to validate APK file: {e}")


SIGNATURE_BLOCK_IDS = {0x7109871A, 0xF05368C0, 0x1B93AD61}  # v2, v3, v3.1


def has_signing_block(apk_path: Path, directory_start: int) -> bool:
    """La firma v2 e successive sta in un blocco subito prima dell'indice dello ZIP: coppie lunghezza, tipo, contenuto."""
    with apk_path.open("rb") as apk:
        apk.seek(max(directory_start - 24, 0))
        footer = apk.read(24)
        size = int.from_bytes(footer[:8], "little")
        if footer[8:] != b"APK Sig Block 42" or not 24 <= size <= directory_start - 8:
            return False
        position, end = directory_start - size, directory_start - 24
        while position + 12 <= end:
            apk.seek(position)
            length, kind = int.from_bytes(apk.read(8), "little"), int.from_bytes(apk.read(4), "little")
            if kind in SIGNATURE_BLOCK_IDS:
                return True
            if length < 4:
                return False
            position += 8 + length
    return False


def validate_apk_is_signed(apk_path: Path) -> None:
    """Verifica che una firma ci sia, v1 oppure v2 e successive, senza verifica crittografica."""
    import zipfile

    try:
        with zipfile.ZipFile(apk_path, 'r') as zip_ref:
            # Da minSdk 24 gli strumenti di Android firmano senza v1: in META-INF non c'è niente, ed è giusto così.
            if has_signing_block(apk_path, zip_ref.start_dir):
                return
            has_manifest = 'META-INF/MANIFEST.MF' in zip_ref.namelist()
            has_cert = any(
                name.startswith("META-INF/") and name.upper().endswith((".RSA", ".EC", ".DSA"))
                for name in zip_ref.namelist()
            )

            if not has_manifest:
                raise SkillError(
                    "APK is not signed: missing META-INF/MANIFEST.MF. "
                    "Build a signed release APK using 'assembleRelease' or 'bundleRelease'."
                )

            if not has_cert:
                raise SkillError(
                    "APK is not signed: missing signature certificate in META-INF. "
                    "The APK must be signed with a release keystore. "
                    "Ensure your keystore is configured in build.gradle."
                )
    except SkillError:
        raise
    except zipfile.BadZipFile:
        raise SkillError("APK file is not a valid ZIP archive (cannot check signature)")
    except Exception as e:
        raise SkillError(f"Failed to validate APK signature: {e}")


def read_inspected_apk(apk_path: Path, apk_stats: dict[str, Any]) -> bytes:
    payload = apk_path.read_bytes()
    if len(payload) != apk_stats["sizeBytes"] or hashlib.sha256(payload).hexdigest() != apk_stats["sha256"]:
        raise SkillError(
            f"APK '{apk_path}' changed between inspection and upload: refusing to publish "
            "a file whose size and SHA-256 are not the ones written to the manifest."
        )
    return payload


def build_version_info(
    version: str,
    changelog: str,
    release_tag: str,
    asset_name: str,
    size_bytes: int,
    sha256: str,
    version_code: int | None = None,
) -> dict[str, Any]:
    # Both are mandatory: in-app updaters (engine-update) verify the download against
    # them, and some apps refuse an entry that lacks either.
    if not isinstance(size_bytes, int) or size_bytes <= 0:
        raise SkillError("APK size is missing: cannot write a manifest entry without sizeBytes.")
    if not re.fullmatch(r"[0-9a-f]{64}", sha256 or ""):
        raise SkillError("APK SHA-256 is missing or malformed: cannot write a manifest entry without sha256.")
    return {
        "version": version,
        **({"versionCode": version_code} if version_code is not None else {}),
        "releaseDate": today_string(),
        "changelog": changelog,
        "releaseTag": release_tag,
        "apkAsset": asset_name,
        "sizeBytes": size_bytes,
        "sha256": sha256,
    }


def upsert_app_manifest(
    existing_manifest: dict[str, Any] | None,
    repo_owner: str,
    repo_name: str,
    manifest_path: str,
    app_id: str,
    app_name: str,
    description: str,
    package_name: str,
    developer: str,
    category: str,
    channel: str,
    version_info: dict[str, Any],
    release_owner: str | None = None,
    release_repo: str | None = None,
    ref: str = "",
) -> dict[str, Any]:
    manifest = deep_copy(existing_manifest) if existing_manifest else {"app": {}}
    app = manifest.setdefault("app", {})

    app["id"] = app_id
    app["name"] = app_name
    app["description"] = description
    app["packageName"] = package_name
    app["iconUrl"] = app.get("iconUrl", "")
    app["category"] = category
    app["developer"] = developer
    app["screenshots"] = list(app.get("screenshots") or [])
    app["repository"] = {
        "repoOwner": release_owner or repo_owner,
        "repoName": release_repo or repo_name,
        "manifestPath": manifest_path,
        "ref": ref.strip(),
    }

    previous_version = deep_copy(app.get("stable" if channel == "stable" else "beta"))
    history = list(app.get("history") or [])
    if previous_version and not history_contains(history, previous_version):
        history = [previous_version] + history

    if channel == "stable":
        app["stable"] = version_info
        app["beta"] = deep_copy(version_info)
    else:
        app["beta"] = version_info
        if "stable" in app and app["stable"] is None:
            app.pop("stable")

    app["history"] = history
    return manifest


def is_frozen(ref: str) -> bool:
    """Un commit al posto del ramo: gli Store prima della 2.0.0 restano a quella versione dell'app, gli altri leggono il ramo."""
    return re.fullmatch(r"[0-9a-f]{40}", ref) is not None


def refuse_retired(app_id: str) -> None:
    """Pubblicare un'app la rimette nell'indice: per quelle tolte apposta ci si ferma prima di scrivere qualunque cosa."""
    if app_id.strip().casefold() in RETIRED_APPS:
        raise SkillError(
            f"{app_id} è stata tolta dal catalogo per scelta e non ci torna da sola. Non ho pubblicato niente. "
            "Se deve tornare, va tolta da RETIRED_APPS in publisher.py."
        )


def upsert_store_manifest(
    existing_manifest: dict[str, Any] | None,
    store_owner: str,
    store_repo: str,
    app_id: str,
    repo_owner: str,
    repo_name: str,
    manifest_path: str,
    channel: str | None = None,
    version_info: dict[str, Any] | None = None,
    ref: str = "",
    release_owner: str | None = None,
    release_repo: str | None = None,
) -> dict[str, Any]:
    refuse_retired(app_id)
    store_manifest = normalize_store_manifest(existing_manifest, store_owner, store_repo)
    apps = list(store_manifest.get("apps") or [])
    new_entry = {
        "id": app_id,
        "repoOwner": repo_owner,
        "repoName": repo_name,
        "manifestPath": manifest_path,
        "ref": ref.strip(),
    }
    existing_index = next((index for index, item in enumerate(apps) if item.get("id", "").strip() == app_id), -1)
    if existing_index >= 0:
        # Pubblicare un'app non la scongela: lo decide chi cambia l'indice.
        previous = apps[existing_index]
        same_repository = all(previous[key].casefold() == new_entry[key].casefold() for key in ("repoOwner", "repoName"))
        if same_repository:
            # GitHub ignora le maiuscole: resta la grafia che c'è già, e un origin scritto in piccolo non scongela niente.
            new_entry.update(repoOwner=previous["repoOwner"], repoName=previous["repoName"])
        if is_frozen(previous["ref"]) and same_repository and previous["manifestPath"] == manifest_path:
            new_entry["ref"] = previous["ref"]
        apps[existing_index] = new_entry
    elif app_id != "pampa-store":
        apps.append(new_entry)
    store_manifest["apps"] = sorted(apps, key=lambda item: item.get("id", "").lower())
    store_releases = deep_copy(store_manifest.get("storeReleases") or {})
    if app_id == "pampa-store" and version_info:
        store_releases["repository"] = {
            "repoOwner": release_owner or store_owner,
            "repoName": release_repo or store_repo,
        }
        if channel == "stable":
            store_releases["stable"] = deep_copy(version_info)
            store_releases["beta"] = deep_copy(version_info)
        elif channel == "beta":
            store_releases["beta"] = deep_copy(version_info)
    store_manifest["storeReleases"] = store_releases
    return store_manifest


def normalize_store_manifest(
    manifest: dict[str, Any] | None,
    store_owner: str,
    store_repo: str,
) -> dict[str, Any]:
    if not manifest:
        return {"apps": [], "storeReleases": {}}

    manifest_copy = deep_copy(manifest)
    if "storeReleases" in manifest_copy:
        normalized_apps: list[dict[str, Any]] = []
        for raw_entry in manifest_copy.get("apps") or []:
            if "repoOwner" in raw_entry and "repoName" in raw_entry:
                normalized_apps.append(
                    {
                        "id": str(raw_entry.get("id", "")).strip(),
                        "repoOwner": str(raw_entry.get("repoOwner", "")).strip(),
                        "repoName": str(raw_entry.get("repoName", "")).strip(),
                        "manifestPath": str(raw_entry.get("manifestPath", DEFAULT_MANIFEST_PATH)).strip() or DEFAULT_MANIFEST_PATH,
                        "ref": str(raw_entry.get("ref", "")).strip(),
                    }
                )
                continue
            repository = raw_entry.get("repository") or {}
            normalized_apps.append(
                {
                    "id": str(raw_entry.get("id", "")).strip(),
                    "repoOwner": str(repository.get("repoOwner", store_owner)).strip() or store_owner,
                    "repoName": str(repository.get("repoName", store_repo)).strip() or store_repo,
                    "manifestPath": str(repository.get("manifestPath", DEFAULT_MANIFEST_PATH)).strip() or DEFAULT_MANIFEST_PATH,
                    "ref": str(repository.get("ref", "")).strip(),
                }
            )
        manifest_copy["apps"] = [entry for entry in normalized_apps if entry["id"] and entry["id"] != "pampa-store"]
        manifest_copy["storeReleases"] = deep_copy(manifest_copy.get("storeReleases") or {})
        return manifest_copy

    legacy_apps = []
    for raw_entry in manifest_copy.get("apps") or []:
        app_id = str(raw_entry.get("id", "")).strip()
        if not app_id or app_id == "pampa-store":
            continue
        repository = raw_entry.get("repository") or {}
        legacy_apps.append(
            {
                "id": app_id,
                "repoOwner": str(repository.get("repoOwner", store_owner)).strip() or store_owner,
                "repoName": str(repository.get("repoName", store_repo)).strip() or store_repo,
                "manifestPath": str(repository.get("manifestPath", DEFAULT_MANIFEST_PATH)).strip() or DEFAULT_MANIFEST_PATH,
                "ref": str(repository.get("ref", "")).strip(),
            }
        )
    return {
        "apps": legacy_apps,
        "storeReleases": {},
    }


def find_store_entry(store_manifest: dict[str, Any], app_id: str) -> dict[str, Any] | None:
    return next((entry for entry in store_manifest.get("apps") or [] if entry.get("id") == app_id), None)


def history_contains(history: list[dict[str, Any]], version_info: dict[str, Any]) -> bool:
    version = version_info.get("version", "")
    release_tag = version_info.get("releaseTag", "")
    for item in history:
        if item.get("releaseTag", "") == release_tag and release_tag:
            return True
        if item.get("version", "") == version and item.get("releaseDate", "") == version_info.get("releaseDate", ""):
            return True
    return False


def load_app_manifest(
    owner: str,
    repo: str,
    manifest_path: str,
    token: str | None,
    allow_missing: bool,
    ref: str = "",
) -> tuple[dict[str, Any] | None, str | None]:
    remote_file = get_remote_file(owner, repo, manifest_path, token, allow_missing=allow_missing, ref=ref)
    if remote_file is None:
        return None, None
    try:
        parsed = json.loads(remote_file["content"])
    except json.JSONDecodeError as error:
        raise SkillError(f"Invalid app manifest JSON in {owner}/{repo}:{manifest_path}: {error}") from error
    if "app" not in parsed:
        parsed = {"app": parsed}
    return parsed, remote_file["sha"]


def load_store_manifest(
    owner: str,
    repo: str,
    manifest_path: str,
    token: str | None,
    allow_missing: bool,
) -> tuple[dict[str, Any] | None, str | None]:
    remote_file = get_remote_file(owner, repo, manifest_path, token, allow_missing=allow_missing)
    if remote_file is None:
        return None, None
    try:
        parsed = json.loads(remote_file["content"])
    except json.JSONDecodeError as error:
        raise SkillError(f"Invalid store manifest JSON in {owner}/{repo}:{manifest_path}: {error}") from error
    return parsed, remote_file["sha"]


def get_remote_file(
    owner: str,
    repo: str,
    manifest_path: str,
    token: str | None,
    allow_missing: bool,
    ref: str = "",
) -> dict[str, str] | None:
    url = f"https://api.github.com/repos/{owner}/{repo}/contents/{urllib.parse.quote(manifest_path, safe='/')}"
    if ref.strip():
        url = f"{url}?ref={urllib.parse.quote(ref.strip())}"
    try:
        response = github_request("GET", url, token=token)
    except GitHubHttpError as error:
        if error.status == 404 and allow_missing:
            return None
        raise
    encoded_content = response.get("content", "")
    if not encoded_content:
        raise SkillError(f"GitHub returned empty content for {owner}/{repo}:{manifest_path}.")
    try:
        decoded = base64.b64decode(encoded_content, validate=False).decode("utf-8")
    except Exception as error:  # noqa: BLE001
        raise SkillError(f"Unable to decode GitHub file {owner}/{repo}:{manifest_path}: {error}") from error
    return {
        "sha": str(response.get("sha", "")),
        "content": decoded,
    }


def find_release(owner: str, repo: str, tag: str, token: str | None) -> dict[str, Any] | None:
    url = f"https://api.github.com/repos/{owner}/{repo}/releases/tags/{urllib.parse.quote(tag)}"
    try:
        return github_request("GET", url, token=token)
    except GitHubHttpError as error:
        if error.status == 404:
            return None
        raise


def create_release(
    owner: str,
    repo: str,
    token: str,
    tag: str,
    name: str,
    body: str,
    prerelease: bool,
    target_commitish: str,
) -> dict[str, Any]:
    url = f"https://api.github.com/repos/{owner}/{repo}/releases"
    payload = {
        "tag_name": tag,
        "name": name,
        "body": body,
        "prerelease": prerelease,
        "target_commitish": target_commitish,
    }
    return github_request("POST", url, token=token, payload=payload)


def get_repository_default_branch(owner: str, repo: str, token: str | None) -> str:
    url = f"https://api.github.com/repos/{owner}/{repo}"
    response = github_request("GET", url, token=token)
    default_branch = str(response.get("default_branch", "")).strip()
    if not default_branch:
        raise SkillError(f"GitHub did not report a default branch for {owner}/{repo}.")
    return default_branch


def upload_asset(
    upload_url: str,
    token: str,
    asset_name: str,
    content_type: str,
    payload: bytes,
) -> dict[str, Any]:
    clean_url = upload_url.replace("{?name,label}", "")
    separator = "&" if "?" in clean_url else "?"
    target_url = f"{clean_url}{separator}name={urllib.parse.quote(asset_name)}"
    headers = {"Content-Type": content_type}
    return github_request("POST", target_url, token=token, payload=payload, headers=headers, expect_json=True)


def upsert_remote_file(
    owner: str,
    repo: str,
    manifest_path: str,
    token: str,
    content: dict[str, Any],
    existing_sha: str | None,
    create_message: str,
    update_message: str,
) -> None:
    url = f"https://api.github.com/repos/{owner}/{repo}/contents/{urllib.parse.quote(manifest_path, safe='/')}"
    payload: dict[str, Any] = {
        "message": update_message if existing_sha else create_message,
        "content": base64.b64encode(
            json.dumps(content, indent=2, ensure_ascii=False).encode("utf-8")
        ).decode("ascii"),
    }
    if existing_sha:
        payload["sha"] = existing_sha
    github_request("PUT", url, token=token, payload=payload)


def github_request(
    method: str,
    url: str,
    token: str | None,
    payload: Any = None,
    headers: dict[str, str] | None = None,
    expect_json: bool = True,
) -> Any:
    request_headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": USER_AGENT,
        "X-GitHub-Api-Version": "2022-11-28",
    }
    if token:
        request_headers["Authorization"] = f"Bearer {token}"
    if headers:
        request_headers.update(headers)

    request_payload: bytes | None
    if payload is None:
        request_payload = None
    elif isinstance(payload, (dict, list)):
        request_payload = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        request_headers.setdefault("Content-Type", "application/json")
    elif isinstance(payload, str):
        request_payload = payload.encode("utf-8")
    else:
        request_payload = payload

    if request_payload is not None:
        # A pezzi: il limite di tempo vale per ogni pezzo. Tutto insieme varrebbe per il file intero, e una linea lenta non finirebbe mai.
        request_headers["Content-Length"] = str(len(request_payload))
    body_stream = None if request_payload is None else io.BytesIO(request_payload)
    request = urllib.request.Request(url, data=body_stream, method=method, headers=request_headers)
    try:
        with urllib.request.urlopen(request, timeout=NETWORK_TIMEOUT_SECONDS) as response:
            body = response.read()
    except urllib.error.HTTPError as error:
        preview = truncate_text(error.read().decode("utf-8", errors="replace"), limit=400)
        raise GitHubHttpError(error.code, url, preview) from None
    except (OSError, http.client.HTTPException) as error:
        raise SkillError(f"Network error while calling GitHub: {getattr(error, 'reason', None) or error!r}") from error

    if not body:
        return {} if expect_json else b""
    if expect_json:
        try:
            return json.loads(body.decode("utf-8"))
        except json.JSONDecodeError as error:
            raise SkillError(f"GitHub returned invalid JSON for {url}: {error}") from error
    return body


def app_manifest_get(manifest: dict[str, Any] | None, *path: str) -> str:
    if not manifest:
        return ""
    value: Any = manifest.get("app", {})
    for key in path:
        if not isinstance(value, dict):
            return ""
        value = value.get(key)
    if isinstance(value, str):
        return value.strip()
    return ""


def run_command(
    command: list[str],
    cwd: Path,
    check: bool,
) -> subprocess.CompletedProcess[str]:
    try:
        process = subprocess.run(
            command,
            cwd=str(cwd),
            text=True,
            encoding="utf-8",
            errors="replace",
            capture_output=True,
            check=False,
        )
    except OSError as error:
        raise SkillError(f"Unable to run command {' '.join(command)}: {error}") from error

    if check and process.returncode != 0:
        output = (process.stdout + "\n" + process.stderr).strip()
        raise SkillError(
            f"Command failed with exit code {process.returncode}: {' '.join(command)}\n{truncate_text(output, 1200)}"
        )
    return process


def slugify(value: str) -> str:
    normalized = re.sub(r"[^a-z0-9]+", "-", value.strip().lower())
    normalized = re.sub(r"-{2,}", "-", normalized).strip("-")
    return normalized or "android-app"


def title_from_slug(value: str) -> str:
    normalized = value.replace("_", " ").replace("-", " ").strip()
    normalized = re.sub(r"\s+", " ", normalized)
    return normalized.title() or "Android App"


def today_string() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%d")


def truncate_text(value: str, limit: int) -> str:
    text = value.strip()
    if len(text) <= limit:
        return text
    return text[: limit - 3].rstrip() + "..."


def deep_copy(value: Any) -> Any:
    return json.loads(json.dumps(value))


if __name__ == "__main__":
    raise SystemExit(main())
