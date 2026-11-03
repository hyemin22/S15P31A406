import base64
from datetime import datetime
import hashlib
import importlib.util
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
import zipfile

MODULE = Path(__file__).resolve().parents[1] / "release.py"
spec = importlib.util.spec_from_file_location("launcher_release", MODULE)
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class FakeS3:
    def __init__(self):
        self.objects = {}
        self.puts = []
        self.fail_key = ""
        self.bodies = {}

    def call(self, operation, *args):
        options = dict(zip(args[::2], args[1::2]))
        key = options["--key"]
        if operation == "head-object":
            return self.objects.get(key, {})
        if operation == "get-object":
            Path(args[-1]).write_bytes(self.bodies[key])
            return {}
        if options.get("--if-none-match") != "*" or "--acl" in options:
            raise AssertionError("Publication must be conditional and keep the bucket private")
        if self.fail_key and key.endswith(self.fail_key):
            raise RuntimeError("upload unavailable")
        if key in self.objects:
            raise RuntimeError("already exists")
        data = Path(options["--body"]).read_bytes()
        checksum = base64.b64encode(hashlib.sha256(data).digest()).decode()
        if checksum != options["--checksum-sha256"]:
            raise AssertionError("Upload checksum differs from body")
        self.objects[key] = {"ChecksumSHA256": checksum, "ContentLength": len(data), "Metadata": {"sha256": release.sha256(data)}}
        self.bodies[key] = data
        self.puts.append(key)
        return {"ChecksumSHA256": checksum}


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="gscode-release-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.bundle = self.root / "source.zip"
        with zipfile.ZipFile(self.bundle, "w") as archive:
            archive.writestr("launcher.json", json.dumps({"version": "1.0.0"}))
            archive.writestr("plugins/gscode/plugin.json", json.dumps({"version": "0.5.11"}))
        self.exe = self.root / "GSCode-Setup-1.0.0.exe"
        binary = bytearray(128)
        binary[:2] = b"MZ"
        struct.pack_into("<I", binary, 0x3C, 64)
        binary[64:68] = b"PE\0\0"
        for frame in release.icon_frames(release.ICON.read_bytes()):
            binary.extend(frame)
        self.exe.write_bytes(binary)
        self.metadata = {"launcherVersion": "1.0.0", "pluginVersion": "0.5.11", "sourceSha256": release.sha256(self.bundle.read_bytes()), "sha256": release.sha256(binary), "portalUrl": "https://portal.example.test", "mcpUrl": "https://portal.example.test/mcp", "gitlabUrl": "https://git.example.test"}
        self.meta = self.root / "GSCode-Setup-1.0.0.json"
        self.save_metadata()

    def save_metadata(self):
        self.meta.write_text(json.dumps(self.metadata), encoding="utf-8")

    def verify(self):
        return release.verify(self.root, self.bundle, production=True)

    def test_matching_release_and_branding(self):
        metadata, files = self.verify()
        self.assertEqual(metadata["launcherVersion"], "1.0.0")
        self.assertEqual(len(files), 2)

    def test_damaged_or_different_build_is_rejected(self):
        for field in ("sha256", "sourceSha256", "launcherVersion", "pluginVersion"):
            with self.subTest(field=field):
                value = self.metadata[field]
                self.metadata[field] = "mismatch"
                self.save_metadata()
                with self.assertRaises(ValueError):
                    self.verify()
                self.metadata[field] = value

    def test_local_or_http_urls_cannot_be_published(self):
        for value in ("https://gscode.localhost:5173", "http://127.0.0.1:8080/mcp", "https://localhost/mcp", "https://user:secret@example.test/mcp", "https://portal.example.test/mcp?token=fixture"):
            with self.subTest(value=value):
                self.metadata["mcpUrl"] = value
                self.save_metadata()
                with self.assertRaises(ValueError):
                    self.verify()

    def test_missing_branding_or_invalid_exe_is_rejected(self):
        original = self.exe.read_bytes()
        for binary in (b"MZ" + bytes(126), original[:128]):
            self.exe.write_bytes(binary)
            self.metadata["sha256"] = release.sha256(binary)
            self.save_metadata()
            with self.assertRaises(ValueError):
                self.verify()

    def test_publish_is_idempotent_and_manifest_is_last(self):
        metadata, files = self.verify()
        client = FakeS3()
        result = release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        self.assertEqual(len(client.puts), 3)
        self.assertTrue(client.puts[-1].endswith("/release.json"))
        self.assertEqual(result["exeKey"], "launchers/production/1.0.0/" + metadata["sourceSha256"] + "/GSCode-Setup-1.0.0.exe")

    def test_different_existing_release_is_not_overwritten(self):
        metadata, files = self.verify()
        client = FakeS3()
        release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        files[self.exe.name] = (b"different-executable", "application/vnd.microsoft.portable-executable")
        with self.assertRaises(RuntimeError):
            release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        self.assertEqual(len(client.puts), 3)

    def test_retry_preserves_first_publication_timestamp(self):
        metadata, files = self.verify()
        client = FakeS3()
        with patch.object(release, "datetime") as clock:
            clock.fromisoformat.side_effect = datetime.fromisoformat
            clock.now.return_value = datetime.fromisoformat("2026-11-03T01:02:03+00:00")
            first = release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
            clock.now.return_value = datetime.fromisoformat("2026-11-04T04:05:06+00:00")
            retried = release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        self.assertEqual(first["publishedAt"], "2026-11-03T01:02:03Z")
        self.assertEqual(retried, first)
        self.assertEqual(json.loads(client.bodies[first["exeKey"].rsplit('/', 1)[0] + '/release.json']), first)
        self.assertEqual(len(client.puts), 3)
        with self.assertRaises(RuntimeError):
            release.publish("test-installers", "launchers/production", "b" * 40, metadata, files, client)

    def test_partial_failure_does_not_publish_commit_marker(self):
        metadata, files = self.verify()
        client = FakeS3()
        client.fail_key = ".json"
        with self.assertRaises(RuntimeError):
            release.publish("test-installers", "launchers/production", "a" * 40, metadata, files, client)
        self.assertFalse(any(key.endswith("/release.json") for key in client.objects))

    def test_gitlab_artifact_must_match_publish_commit_and_binaries(self):
        commit = "a" * 40
        env = {"CI_COMMIT_SHA": commit, "CI_PROJECT_ID": "1", "CI_PIPELINE_ID": "2", "CI_JOB_ID": "3"}
        release.record_build(self.root, self.metadata, env)
        release.verify_build_origin(self.root, self.metadata, commit)
        with self.assertRaises(ValueError):
            release.verify_build_origin(self.root, self.metadata, "b" * 40)
        with self.assertRaises(ValueError):
            release.verify_build_origin(self.root, self.metadata | {"sha256": "mismatch"}, commit)
        with self.assertRaises(ValueError):
            release.record_build(self.root, self.metadata, env | {"CI_JOB_ID": ""})

    def test_publish_guard_requires_protected_gitlab_master_and_matching_checkout(self):
        commit = "a" * 40
        valid = {"CI_COMMIT_BRANCH": "master", "CI_COMMIT_REF_PROTECTED": "true", "CI_PIPELINE_SOURCE": "parent_pipeline", "CI_COMMIT_SHA": commit}
        release.require_publish_ci(valid, commit, commit)
        for field, value in (("CI_COMMIT_BRANCH", "develop"), ("CI_COMMIT_REF_PROTECTED", "false"), ("CI_PIPELINE_SOURCE", "merge_request_event"), ("CI_COMMIT_SHA", "b" * 40)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                release.require_publish_ci(valid | {field: value}, commit, commit)
        with self.assertRaises(ValueError):
            release.require_publish_ci(valid, commit, "b" * 40)
        with self.assertRaises(ValueError):
            release.require_publish_ci({}, commit, commit)


if __name__ == "__main__":
    unittest.main()
