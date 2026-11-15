"""Offline contracts. No Android capture tests or remote calls."""
import importlib.util
import json
import struct
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


def load_module():
    spec = importlib.util.spec_from_file_location(
        "play_store", Path(__file__).with_name("play_store.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class PreparationTests(unittest.TestCase):
    def test_locale_mapping_and_text_limits(self):
        m = load_module()
        self.assertEqual(15, len(set(m.LOCALES.values())))
        self.assertEqual("no-NO", m.LOCALES["nb"])
        self.assertEqual("zh-CN", m.LOCALES["zh-Hans"])
        good = dict(title="RepBuzz", shortDescription="Rest timer",
                    fullDescription="Track workouts.")
        m.validate_text(good)
        for key, limit in m.TEXT_LIMITS.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                m.validate_text({**good, key: "a" * (limit + 1)})
        with self.assertRaises(ValueError):
            m.validate_text({**good, "fullDescription": "Apple Watch support"})

    def test_order_hashes_and_complete_matrix(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            # A header alone must never pass full image decoding.
            p = root / "bad.png"
            p.write_bytes(b"\x89PNG\r\n\x1a\n" + b"\0" * 8 +
                          struct.pack(">II", 1080, 1920))
            with self.assertRaises((ValueError, RuntimeError)):
                m.image_info(p)
            manifest = {"locales": {}}
            (root / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                m.validate_local(root)


class TransactionTests(unittest.TestCase):
    def fixture(self, m, root):
        manifest = {"locales": {locale: {
            "text": {"title": "RepBuzz", "shortDescription": "Rest",
                     "fullDescription": "Train."},
            "images": [{"scene": scene, "path": f"{locale}/{scene}.png",
                        "sha256": f"{locale}-{scene}"} for scene in m.SCENES]}
            for locale in m.LOCALES.values()}}
        baseline = {"listings": {"en-US": {"language": "en-US", "title": "Old",
                                          "video": "https://example.org/video"}},
                    "details": {"defaultLanguage": "en-US"}, "tracks": {"tracks": []},
                    "apks": {}, "bundles": {}, "images": {"en-US": {
                        **{kind: [] for kind in m.OTHER_IMAGES},
                        "icon": [{"sha256": "preserved"}], "phoneScreenshots": []}}}
        state = {"package": m.PACKAGE, "edit": "123", "status": "ready",
                 "manifest": m.fingerprint(manifest), "baseline": baseline}
        state_path = root / "state.json"
        m.save(state_path, state)
        return manifest, baseline, state_path

    def test_all_75_upload_in_order_and_commit_uses_validated_state(self):
        m = load_module()
        import copy
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest, baseline, state_path = self.fixture(m, root)
            current = copy.deepcopy(baseline)
            writes = []

            def call(_self, method, edit="", resource="", body=None, image=None):
                writes.append((method, resource))
                if method == "GET":
                    if resource == "listings":
                        return {"listings": list(current["listings"].values())}
                    if resource in {"details", "tracks", "apks", "bundles"}:
                        return current[resource]
                    _, locale, kind = resource.split("/")
                    return {"images": current["images"][locale][kind]}
                if resource == ":commit":
                    return {"id": edit}
                if resource == ":validate":
                    return {}
                parts = resource.split("/")
                locale = parts[1]
                if len(parts) == 2:
                    current["listings"].setdefault(locale, {"language": locale}).update(body)
                    current["images"].setdefault(locale, {
                        kind: [] for kind in m.OTHER_IMAGES + ["phoneScreenshots"]})
                elif method == "DELETE":
                    current["images"][locale]["phoneScreenshots"] = []
                elif method == "POST":
                    scene = Path(image).stem
                    current["images"][locale]["phoneScreenshots"].append(
                        {"sha256": f"{locale}-{scene}"})
                return {}

            with patch.object(m, "validate_local", return_value=manifest), \
                    patch.object(m.PlayAPI, "call", new=call):
                m.stage(root, state_path)
                self.assertEqual("validated", m.read(state_path)["status"])
                self.assertEqual(75, sum(method == "POST" and
                                 resource.endswith("/phoneScreenshots")
                                 for method, resource in writes))
                self.assertEqual("https://example.org/video",
                                 current["listings"]["en-US"]["video"])
                m.commit(root, state_path, console_clear=True, managed_publishing=True)
                self.assertEqual("committed", m.read(state_path)["status"])
                self.assertEqual(1, writes.count(("POST", ":commit")))

    def test_commit_requires_console_clearance_and_managed_publishing(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            _, _, state_path = self.fixture(m, root)
            before = state_path.read_bytes()
            for flags in [{}, {"console_clear": True}, {"managed_publishing": True}]:
                with self.subTest(flags=flags), patch.object(m.PlayAPI, "call") as remote:
                    with self.assertRaisesRegex(ValueError, "Console.*managed publishing"):
                        m.commit(root, state_path, **flags)
                    remote.assert_not_called()
                    self.assertEqual(before, state_path.read_bytes())

    def test_preflight_requires_exclusivity_before_auth(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(m, "validate_local", return_value={}), \
                patch.object(m.PlayAPI, "token") as token:
            with self.assertRaisesRegex(ValueError, "exclusive"):
                m.preflight(Path(directory), Path(directory) / "state.json", False)
            token.assert_not_called()

    def test_uncertain_upload_cannot_blindly_retry_or_commit(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest, baseline, state_path = self.fixture(m, root)
            with patch.object(m, "validate_local", return_value=manifest), \
                    patch.object(m, "remote_snapshot", return_value=baseline), \
                    patch.object(m.PlayAPI, "call", side_effect=RuntimeError("unknown")):
                with self.assertRaises(RuntimeError):
                    m.stage(root, state_path)
                self.assertEqual("staging", m.read(state_path)["status"])
                with self.assertRaises(ValueError):
                    m.stage(root, state_path)
                with self.assertRaises(ValueError):
                    m.commit(root, state_path)

    def test_api_rejects_unrelated_writes_before_auth(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            api = m.PlayAPI(Path(directory) / "state.json")
            for path in ["tracks/production", "bundles", "details",
                         "listings/en-US/icon", "../subscriptions"]:
                with self.subTest(path=path), self.assertRaises(ValueError):
                    api.call("PUT", "123", path, {})

    def test_commit_blocks_without_verified_state_and_no_network(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            state = root / "state.json"
            state.write_text(json.dumps({"status": "staging", "edit": "123"}))
            with patch.object(m.PlayAPI, "call") as call:
                with self.assertRaises(ValueError):
                    m.commit(root, state)
                call.assert_not_called()

    def test_token_failure_is_redacted(self):
        m = load_module()
        with tempfile.TemporaryDirectory() as directory:
            api = m.PlayAPI(Path(directory) / "state.json")
            import subprocess
            failure = subprocess.CalledProcessError(1, [], stderr="SECRET")
            with patch.object(m.subprocess, "run", side_effect=failure):
                with self.assertRaisesRegex(RuntimeError, "authentication") as error:
                    api.token()
                self.assertNotIn("SECRET", str(error.exception))


if __name__ == "__main__":
    unittest.main()
