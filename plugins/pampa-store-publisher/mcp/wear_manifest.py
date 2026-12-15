"""Contratto v1 dell'orologio, comune ad app.wear e storeReleases.wear."""

from __future__ import annotations

import re
from typing import Any

from android_apk import MAX_BYTES, OWNER, RELEASE_SIGNER, REPOSITORIES, SkillError, check_abis


def check_repository(package: str, repository: dict[str, Any]) -> None:
    if not isinstance(package, str) or package not in REPOSITORIES:
        raise SkillError(f"packageName non autorizzato da WatchTrust: {package}.")
    if (not isinstance(repository, dict) or repository.get("repoOwner") != OWNER
            or repository.get("repoName") != REPOSITORIES[package]):
        raise SkillError(f"WatchTrust richiede il repository {OWNER}/{REPOSITORIES[package]} per {package}.")


def _check_signers(signers: list[str]) -> None:
    if (not isinstance(signers, list) or len(signers) != 1
            or not isinstance(signers[0], str) or signers[0].lower() != RELEASE_SIGNER):
        raise SkillError("Insieme dei firmatari (signers) diverso da WatchTrust.published.")


def _check_release(release: dict[str, Any], seen: dict[int, str]) -> None:
    if not isinstance(release, dict):
        raise SkillError("La release wear deve essere un oggetto.")
    for key in ("version", "releaseDate", "releaseTag", "apkAsset", "sha256", "changelog"):
        text = release.get(key)
        if not isinstance(text, str) or (key != "changelog" and not text.strip()):
            raise SkillError(f"Campo wear.{key} assente o non valido.")
    for key in ("releaseTag", "apkAsset"):
        text = release[key]
        if ".." in text or not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]{0,254}", text):
            raise SkillError(f"Campo wear.{key} non sicuro per il download.")
    if not release["apkAsset"].endswith(".apk"):
        raise SkillError("wear.apkAsset deve terminare in .apk.")
    for key, low, high in (("versionCode", 1, 2**63 - 1), ("minSdk", 33, 2**31 - 1),
                           ("targetSdk", 35, 2**31 - 1), ("sizeBytes", 1, MAX_BYTES)):
        value = release.get(key)
        if type(value) is not int or not low <= value <= high:
            raise SkillError(f"wear.{key} deve essere un intero fra {low} e {high}.")
    check_abis(release.get("abis"))
    digest = release["sha256"].lower()
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise SkillError("SHA-256 dell'APK orologio non valido.")
    code = release["versionCode"]
    if seen.setdefault(code, digest) != digest:
        raise SkillError(f"Conflitto SHA-256 per versionCode {code} fra i canali wear o nello storico.")


def validate(container: dict[str, Any], package: str) -> dict[int, str]:
    """Valida anche lo storico prima di spostare il canale corrente."""
    info = container.get("wear")
    if info is None:
        return {}
    check_repository(package, container.get("repository"))
    if not isinstance(info, dict) or info.get("packageName") != package:
        raise SkillError("wear.packageName diverso dal pacchetto del telefono.")
    _check_signers(info.get("signers"))
    history = info.get("history", [])
    if not isinstance(history, list):
        raise SkillError("wear.history deve essere una lista.")
    seen = {}
    for channel in ("stable", "beta"):
        if info.get(channel) is not None:
            _check_release(info[channel], seen)
    for release in history:
        _check_release(release, seen)
    return seen


def add_release(
    container: dict[str, Any],
    package: str,
    channel: str,
    phone: dict[str, Any],
    watch: dict[str, Any],
    phone_release: dict[str, Any],
    app_id: str,
) -> dict[str, Any]:
    """Aggiorna solo la copia del manifest in preparazione. Nessun force per il polso."""
    check_repository(package, container.get("repository"))
    for name, apk in (("telefono", phone), ("orologio", watch)):
        if apk["packageName"] != package:
            raise SkillError(f"APK {name}: packageName {apk['packageName']} diverso da {package}.")
        _check_signers(apk["signers"])

    seen = validate(container, package)
    info = container.get("wear") or {}
    version = watch["versionName"]
    release = {
        "version": version,
        **{k: watch[k] for k in ("versionCode", "minSdk", "targetSdk", "abis", "sizeBytes", "sha256")},
        **{k: phone_release[k] for k in ("releaseTag", "changelog", "releaseDate")},
        "apkAsset": f"{app_id}-wear-{version}.apk",
    }
    _check_release(release, seen)
    if release["apkAsset"] == phone_release["apkAsset"]:
        raise SkillError("I due APK produrrebbero lo stesso nome di asset nella release.")
    # Il canale beta dello Store sceglie il codice più alto fra le due offerte.
    for source in (("stable", "beta") if channel == "beta" else ("stable",)):
        current = info.get(source)
        if current and release["versionCode"] <= current["versionCode"]:
            raise SkillError(f"versionCode wear non crescente per {channel} (già {current['versionCode']} in {source}).")

    history = list(info.get("history", []))
    previous = info.get(channel)
    if previous and previous not in history:
        history.insert(0, previous)
    container["wear"] = {
        **info, "packageName": watch["packageName"], "signers": watch["signers"],
        channel: release, "history": history,
    }
    return release
