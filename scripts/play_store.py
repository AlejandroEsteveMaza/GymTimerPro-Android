#!/usr/bin/env python3
"""RepBuzz listing-only pipeline. Local preparation never authenticates."""
import argparse
import hashlib
import json
import os
import re
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

PACKAGE = "com.alejandroestevemaza.gymtimerpro"
ACCOUNT = "repbuzz-play-automation@repbuzz-play-automation.iam.gserviceaccount.com"
BASE = "https://androidpublisher.googleapis.com/androidpublisher/v3"
LOCALES = dict(zip(
    ["en", "es", "de", "fr", "it", "pt-BR", "pt-PT", "nl", "sv", "da",
     "nb", "ja", "ko", "zh-Hans", "hi"],
    ["en-US", "es-ES", "de-DE", "fr-FR", "it-IT", "pt-BR", "pt-PT",
     "nl-NL", "sv-SE", "da-DK", "no-NO", "ja-JP", "ko-KR", "zh-CN", "hi-IN"]))
SCENES = ["02_Timer", "11_RoutinesCatalog", "20_ProgressMonth",
          "12_RoutineEditor", "05_TrainingCompleted"]
TEXT_LIMITS = {"title": 30, "shortDescription": 80, "fullDescription": 4000}
OTHER_IMAGES = ["icon", "featureGraphic", "sevenInchScreenshots",
                "tenInchScreenshots", "tvScreenshots", "tvBanner", "wearScreenshots"]


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


def save(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    with os.fdopen(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600),
                   "w", encoding="utf-8") as stream:
        json.dump(value, stream, ensure_ascii=False, indent=2)
        stream.write("\n")
    os.replace(temporary, path)


def validate_text(text):
    if set(text) != set(TEXT_LIMITS):
        raise ValueError("Only title, shortDescription and fullDescription are writable")
    for key, limit in TEXT_LIMITS.items():
        value = text.get(key)
        if (not isinstance(value, str) or not value.strip()
                or len(value.encode("utf-16-le")) // 2 > limit):
            raise ValueError(f"Invalid {key}: must contain 1..{limit} characters")
    if re.search(r"Apple|App Store|iPhone|iPad|iCloud|HealthKit|WatchOS",
                 " ".join(text.values()), re.I):
        raise ValueError("Apple-specific metadata requires explicit adaptation")


def ios_texts(ios):
    source = Path(ios) / "scripts/app_store_connect/app_metadata_texts.gymtimerpro.json"
    metadata = read(source)["localizations"]
    aliases = {"en": "en-US", "es": "es-ES", "de": "de-DE", "fr": "fr-FR",
               "nl": "nl-NL", "nb": "no"}
    eula = "Terms of Use (EULA): https://www.apple.com/legal/internet-services/itunes/dev/stdeula/\n"
    privacy = "Privacy Policy: https://alejandroestevemaza.github.io/GymTimerPro-privacy/"
    result = {}
    for locale, play_locale in LOCALES.items():
        original = metadata[aliases.get(locale, locale)]
        description = original["description"]
        if not description.endswith("\n\n" + eula + privacy) or description.count(eula) != 1:
            raise ValueError(f"{locale}: unexpected legal footer; inspect instead of truncating")
        text = {"title": original["name"], "shortDescription": original["subtitle"],
                "fullDescription": description.replace(eula, "")}
        validate_text(text)
        result[play_locale] = text
    return result


def image_info(path):
    try:
        # -regard-warnings and null: force full decode, not just PNG headers.
        result = subprocess.run(
            ["magick", "-regard-warnings", str(path), "-format",
             "%w %h %[opaque] %[colorspace]", "info:"],
            check=True, capture_output=True, text=True)
        width, height, opaque, colorspace = result.stdout.split()
        return int(width), int(height), opaque.lower() == "true", colorspace
    except (subprocess.CalledProcessError, ValueError) as error:
        raise ValueError(f"Cannot decode image: {Path(path).name}") from error


def validate_local(root):
    root = Path(root)
    manifest = read(root / "manifest.json")
    if set(manifest.get("locales", {})) != set(LOCALES.values()):
        raise ValueError("Expected exactly 15 Play locales")
    for locale, item in manifest["locales"].items():
        validate_text(item["text"])
        if [image["scene"] for image in item["images"]] != SCENES:
            raise ValueError(f"{locale}: expected five ordered scenes")
        for image in item["images"]:
            path = (root / image["path"]).resolve()
            if not path.is_relative_to(root.resolve()):
                raise ValueError("Image escapes prepared directory")
            if digest(path) != image["sha256"]:
                raise ValueError(f"{locale}: prepared image hash changed")
            if image_info(path) != (1080, 1920, True, "sRGB"):
                raise ValueError(f"{locale}: expected opaque sRGB 1080x1920")
    return manifest


def prepare(ios, root, metadata=None):
    ios, root = Path(ios).resolve(), Path(root).resolve()
    if root.exists() or root.is_relative_to(ios):
        raise ValueError("Use a new output directory outside the iOS repository")
    batch_root = ios / "fastlane/frameit/results/repbuzz-remaining-20261114T145150Z"
    spanish = ios / "fastlane/frameit/results/repbuzz-es"
    batch = read(batch_root / "batch-manifest.json")
    if batch["status"] != "validated" or len(batch["images"]) != 75:
        raise ValueError("Expected validated 75-image source batch")
    approved = batch["approved_spanish"]
    if digest(spanish / "manifest.json") != approved["manifest_sha256"]:
        raise ValueError("Approved Spanish manifest changed")
    if batch["screen_ids"] != SCENES or set(batch["locales"]) != set(LOCALES):
        raise ValueError("Source matrix mismatch")
    entries = {}
    for image in batch["images"]:
        key = image["locale"], image["screen_id"]
        if key in entries or key[0] not in LOCALES or key[1] not in SCENES:
            raise ValueError("Duplicate or unknown source scene")
        path = ((spanish / Path(image["path"]).name) if key[0] == "es"
                else batch_root / image["path"]).resolve()
        if not path.is_relative_to((spanish if key[0] == "es" else batch_root).resolve()):
            raise ValueError("Source path escapes approved directory")
        if digest(path) != image["sha256"] or image_info(path)[:2] != (1290, 2796):
            raise ValueError(f"Source integrity failure: {key}")
        entries[key] = path
    texts = read(metadata) if metadata else ios_texts(ios)
    if set(texts) != set(LOCALES.values()):
        raise ValueError("Metadata locale matrix mismatch")
    for text in texts.values():
        validate_text(text)
    manifest = {"source_manifest_sha256": digest(batch_root / "batch-manifest.json"),
                "metadata_source_sha256": digest(metadata or ios /
                    "scripts/app_store_connect/app_metadata_texts.gymtimerpro.json"),
                "locales": {}}
    # All source files and metadata are checked before producing any output.
    for locale, play_locale in LOCALES.items():
        images = []
        for index, scene in enumerate(SCENES, 1):
            source = entries[locale, scene]
            target = root / play_locale / f"{index:02d}_{scene}.png"
            target.parent.mkdir(parents=True, exist_ok=True)
            subprocess.run(
                ["magick", str(source), "-resize", "1080x1920",
                 "-background", "#071638", "-gravity", "center", "-extent",
                 "1080x1920", "-alpha", "remove", "-alpha", "off",
                 "-colorspace", "sRGB", "-depth", "8", f"PNG24:{target}"],
                check=True, capture_output=True)
            if digest(source) != next(i["sha256"] for i in batch["images"]
                                      if (i["locale"], i["screen_id"]) == (locale, scene)):
                raise ValueError("Source changed during conversion")
            images.append({"scene": scene, "path": str(target.relative_to(root)),
                           "sha256": digest(target), "source_sha256": digest(source)})
        manifest["locales"][play_locale] = {"text": texts[play_locale], "images": images}
    save(root / "manifest.json", manifest)
    validate_local(root)


class PlayAPI:
    def __init__(self, state_path):
        self.state_path = Path(state_path)
        self._token = None
        self._expires = 0

    def token(self):
        if time.monotonic() >= self._expires:
            try:
                result = subprocess.run(
                    ["gcloud", "auth", "print-access-token",
                     "--quiet"],
                    capture_output=True, text=True, check=True)
                # IAM returns an androidpublisher-scoped token. A generic
                # cloud-platform token alone does not authorize Publishing API.
                request = urllib.request.Request(
                    "https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/"
                    + ACCOUNT + ":generateAccessToken",
                    data=json.dumps({"scope": [
                        "https://www.googleapis.com/auth/androidpublisher"],
                        "lifetime": "3600s"}).encode(),
                    headers={"Authorization": "Bearer " + result.stdout.strip(),
                             "Content-Type": "application/json"}, method="POST")
                with urllib.request.urlopen(request, timeout=60) as response:
                    self._token = json.load(response)["accessToken"]
            except subprocess.CalledProcessError:
                raise RuntimeError("Temporary IAM authentication failed; no credentials logged") from None
            except (urllib.error.URLError, TimeoutError, KeyError, ValueError):
                raise RuntimeError("IAM temporary-token request failed; no credentials logged") from None
            if not self._token or any(c.isspace() for c in self._token):
                raise RuntimeError("Temporary IAM authentication returned an invalid token")
            self._expires = time.monotonic() + 2400
        return self._token

    def call(self, method, edit="", resource="", body=None, image=None):
        # Explicit write allowlist: impossible to mutate tracks/binaries/details.
        text_path = r"listings/(" + "|".join(LOCALES.values()) + ")"
        allowed = (
            method == "GET" and re.fullmatch(r"[\w/-]*", resource) is not None
            or method == "POST" and not resource
            or method in {"PUT", "PATCH"} and re.fullmatch(text_path, resource)
            or method in {"POST", "DELETE"} and
            re.fullmatch(text_path + r"/phoneScreenshots", resource)
            or method == "POST" and resource in {":validate", ":commit"})
        if not allowed or (edit and not re.fullmatch(r"[A-Za-z0-9_-]+", edit)):
            raise ValueError("API operation outside listing-only scope")
        suffix = f"/{edit}" if edit else ""
        suffix += resource if resource.startswith(":") else (f"/{resource}" if resource else "")
        url = f"{BASE}/applications/{PACKAGE}/edits{suffix}"
        if resource == ":commit":
            url += "?changesInReviewBehavior=ERROR_IF_IN_REVIEW"
        if image is not None:
            url = url.replace(BASE, "https://androidpublisher.googleapis.com/upload/androidpublisher/v3")
            url += "?uploadType=media"
        data = Path(image).read_bytes() if image is not None else (
            json.dumps(body).encode() if body is not None else None)
        request = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": f"Bearer {self.token()}",
            "Content-Type": "image/png" if image is not None else "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=120) as response:
                return json.loads(response.read() or b"{}")
        except urllib.error.HTTPError as error:
            # Never emit response bodies or URLs that might contain credentials.
            payload = json.loads(error.read() or b"{}").get("error", {})
            reason = payload.get("status", "API_ERROR")
            message = re.sub(r"ya29\.[\w.-]+", "[redacted]", payload.get("message", ""))
            raise RuntimeError(f"Play HTTP {error.code} {reason}: {message[:600]}") from None
        except (urllib.error.URLError, TimeoutError):
            raise RuntimeError("Remote outcome unknown; inspect retained edit, do not retry writes") from None


def remote_snapshot(api, edit):
    listings = api.call("GET", edit, "listings").get("listings", [])
    return {"listings": {i["language"]: i for i in listings},
            "details": api.call("GET", edit, "details"),
            "tracks": api.call("GET", edit, "tracks"),
            "apks": api.call("GET", edit, "apks"),
            "bundles": api.call("GET", edit, "bundles"),
            "images": {i["language"]: {
                kind: api.call("GET", edit, f"listings/{i['language']}/{kind}").get("images", [])
                for kind in ["phoneScreenshots"] + OTHER_IMAGES} for i in listings}}


def preflight(root, state_path, exclusive):
    manifest = validate_local(root)
    if Path(state_path).exists():
        raise ValueError("Existing transaction state: resume it; never create a second edit")
    if not exclusive:
        raise ValueError("Confirm exclusive Console/API use and no prior service-account edit")
    api = PlayAPI(state_path)
    # Authenticate first; avoid creating state on an authentication failure.
    api.token()
    state = {"status": "creating", "package": PACKAGE,
             "manifest": fingerprint(manifest), "started_at": time.time()}
    save(state_path, state)
    result = api.call("POST", body={})
    state.update(edit=result["id"], expiry=result.get("expiryTimeSeconds"), status="preflight")
    save(state_path, state)
    baseline = remote_snapshot(api, state["edit"])
    if baseline["details"].get("defaultLanguage") != "en-US":
        raise ValueError("Default language is not en-US; no changes made")
    if set(baseline["listings"]) - set(LOCALES.values()):
        raise ValueError("Unexpected remote locales require explicit reconciliation")
    state.update(baseline=baseline, status="ready")
    save(state_path, state)


def transaction(root, state_path, expected):
    state = read(state_path)
    if state.get("package") != PACKAGE or state.get("status") not in expected:
        raise ValueError("Transaction state or local batch changed; refusing operation")
    manifest = validate_local(root)
    if state.get("manifest") != fingerprint(manifest):
        raise ValueError("Transaction state or local batch changed; refusing operation")
    return manifest, state, PlayAPI(state_path)


def verify_remote(root, state, api):
    manifest = validate_local(root)
    edit = state["edit"]
    current = remote_snapshot(api, edit)
    baseline = state["baseline"]
    for key in ["details", "tracks", "apks", "bundles"]:
        if current[key] != baseline[key]:
            raise ValueError(f"Unrelated remote state changed: {key}")
    if set(current["listings"]) != set(LOCALES.values()):
        raise ValueError("Remote locale matrix incomplete")
    for locale, item in manifest["locales"].items():
        actual = current["listings"][locale]
        if any(actual.get(k) != v for k, v in item["text"].items()):
            raise ValueError(f"{locale}: remote metadata mismatch")
        previous = baseline["listings"].get(locale, {})
        if {k: v for k, v in actual.items() if k not in TEXT_LIMITS} != {
                **{k: v for k, v in previous.items() if k not in TEXT_LIMITS},
                "language": locale}:
            raise ValueError(f"{locale}: unrelated listing fields changed")
        for kind in OTHER_IMAGES:
            if current["images"][locale][kind] != baseline["images"].get(locale, {}).get(kind, []):
                raise ValueError(f"{locale}: unrelated graphics changed: {kind}")
        images = current["images"][locale]["phoneScreenshots"]
        if [i.get("sha256") for i in images] != [i["sha256"] for i in item["images"]]:
            raise ValueError(f"{locale}: remote image hash/order mismatch")
    api.call("POST", edit, ":validate")


def stage(root, state_path):
    manifest, state, api = transaction(root, state_path, {"ready"})
    if remote_snapshot(api, state["edit"]) != state["baseline"]:
        raise ValueError("Remote preflight changed; refusing upload")
    state["status"] = "staging"
    save(state_path, state)  # Any uncertain failure blocks blind retry.
    for locale, item in manifest["locales"].items():
        existing = state["baseline"]["listings"].get(locale, {})
        if any(existing.get(k) != v for k, v in item["text"].items()):
            api.call("PATCH" if existing else "PUT", state["edit"],
                     f"listings/{locale}", item["text"])
        old = state["baseline"]["images"].get(locale, {}).get("phoneScreenshots", [])
        if [i.get("sha256") for i in old] == [i["sha256"] for i in item["images"]]:
            continue
        api.call("DELETE", state["edit"], f"listings/{locale}/phoneScreenshots")
        for image in item["images"]:
            api.call("POST", state["edit"], f"listings/{locale}/phoneScreenshots",
                     image=Path(root) / image["path"])
    verify_remote(root, state, api)
    state["status"] = "validated"
    save(state_path, state)


def commit(root, state_path, *, console_clear=False, managed_publishing=False):
    if not console_clear or not managed_publishing:
        raise ValueError("Console conflict clearance and managed publishing confirmation required")
    _, state, api = transaction(root, state_path, {"validated"})
    verify_remote(root, state, api)
    state["status"] = "committing"
    save(state_path, state)
    result = api.call("POST", state["edit"], ":commit")
    if result.get("id") != state["edit"]:
        raise RuntimeError("Commit outcome unknown; no automatic retry")
    state.update(status="committed", committed_at=time.time())
    save(state_path, state)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "check", "preflight", "stage", "verify", "commit"])
    parser.add_argument("--output", type=Path, required=True, help="Prepared batch directory")
    parser.add_argument("--ios-root", type=Path, help="Existing iOS checkout, read-only")
    parser.add_argument("--metadata", type=Path, help="Adapted Play metadata JSON")
    parser.add_argument("--state", type=Path, help="Private, persistent transaction state")
    parser.add_argument("--exclusive-access-confirmed", action="store_true",
                        help="No prior service-account edit to preserve; no concurrent API/Console writes")
    parser.add_argument("--console-clear-confirmed", action="store_true",
                        help="Commit only: operator checked no unrelated pending or in-review changes")
    parser.add_argument("--managed-publishing-confirmed", action="store_true",
                        help="Commit only: operator confirmed managed publishing remains enabled")
    args = parser.parse_args()
    if args.action != "prepare" and (args.ios_root is not None or args.metadata is not None):
        parser.error("--ios-root and --metadata are only valid for prepare")
    if args.action in {"prepare", "check"} and args.state is not None:
        parser.error("--state is only valid for remote actions")
    if args.action != "preflight" and args.exclusive_access_confirmed:
        parser.error("--exclusive-access-confirmed is only valid for preflight")
    if args.action != "commit" and (
            args.console_clear_confirmed or args.managed_publishing_confirmed):
        parser.error("Console clearance and managed publishing options are only valid for commit")
    if args.action == "prepare":
        if not args.ios_root:
            parser.error("prepare requires --ios-root; --metadata optionally overrides adapted iOS text")
        prepare(args.ios_root, args.output, args.metadata)
    elif args.action == "check":
        validate_local(args.output)
    else:
        if not args.state:
            parser.error("remote actions require --state")
        if args.action == "preflight":
            preflight(args.output, args.state, args.exclusive_access_confirmed)
        elif args.action == "stage":
            stage(args.output, args.state)
        elif args.action == "commit":
            commit(args.output, args.state, console_clear=args.console_clear_confirmed,
                   managed_publishing=args.managed_publishing_confirmed)
        else:
            _, state, api = transaction(args.output, args.state, {"staging", "validated"})
            verify_remote(args.output, state, api)
            state["status"] = "validated"
            save(args.state, state)
    print(f"{args.action}: OK")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, KeyError, subprocess.CalledProcessError) as error:
        # subprocess errors stringify argv; never print them.
        print(str(error) if not isinstance(error, subprocess.CalledProcessError)
              else "Local image conversion failed", file=__import__("sys").stderr)
        raise SystemExit(1)
