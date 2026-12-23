"""Contract tests for the internal publishing workflow. No network calls."""
import hashlib
import json
import os
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import play

VIEW, KIOSK = play.APPS.values()
BUNDLE = b"test bundle"
SHA = hashlib.sha256(BUNDLE).hexdigest()


def track(code=31, name="internal", status="completed"):
    return {"track": name, "releases": [{"versionCodes": [str(code)], "status": status}]}


class PlayTests(unittest.TestCase):
    def setUp(self):
        # Simulated publishing messages must never appear in actual release logs.
        output = patch("builtins.print")
        output.start()
        self.addCleanup(output.stop)
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        env = patch.dict(os.environ, RUNNER_TEMP=temp.name, OPERATION="verify",
                         RELEASE_NOTES="", EXPECTED_SHA256=SHA)
        env.start()
        self.addCleanup(env.stop)
        api = patch.object(play, "play")
        self.api = api.start()
        self.addCleanup(api.stop)
        gh = patch.object(play.subprocess, "check_output")
        self.gh = gh.start()
        self.addCleanup(gh.stop)

    def methods(self):
        return [call.args[0] for call in self.api.call_args_list]

    def test_verify_discards_each_edit_without_upload_or_commit(self):
        self.api.side_effect = [
            {"id": "a"}, {"tracks": [track(80, "production"), track()]}, {},
            {"id": "b"}, {"tracks": [track(8)]}, {},
        ]
        play.main("run")
        self.assertEqual(self.methods(), ["POST", "GET", "DELETE"] * 2)
        for i, package in enumerate([VIEW, KIOSK]):
            root = f"{play.API}/androidpublisher/v3/applications/{package}/edits"
            path = root + "/" + "ab"[i]
            self.assertEqual([c.args[1] for c in self.api.call_args_list[3*i:3*i+3]],
                             [root, path + "/tracks", path])
        self.gh.assert_not_called()

    def test_no_track_fallback_or_existing_draft_replacement(self):
        for rows in ([track(80, "production")], [track(status="draft")], [], [track(1, "qa")]):
            self.api.reset_mock()
            self.api.side_effect = [{"id": "e"}, {"tracks": rows}, {}]
            with self.assertRaises((ValueError, RuntimeError)):
                play.edit(VIEW, BUNDLE)
            self.assertEqual(self.methods(), ["POST", "GET", "DELETE"])

    def test_wrong_app_or_operation_never_contacts_play(self):
        with self.assertRaises(ValueError):
            play.edit("another.app", BUNDLE)
        self.api.assert_not_called()
        with self.assertRaises(KeyError):
            play.stage("production", "234", SHA)
        self.gh.assert_not_called()

    def test_upload_version_and_digest_must_match(self):
        for code, digest in [(31, SHA), (30, SHA), (32, "0" * 64)]:
            self.api.reset_mock()
            self.api.side_effect = [
                {"id": "e"}, {"tracks": [track()]}, {"versionCode": code, "sha256": digest}, {}
            ]
            with self.assertRaises(ValueError):
                play.edit(VIEW, BUNDLE)
            self.assertEqual(self.methods(), ["POST", "GET", "POST", "DELETE"])

    def test_validate_then_commit_only_internal_and_read_back(self):
        os.environ.update(OPERATION="publish-kiosk", RELEASE_NOTES="Release notes")
        play.bundle_path().write_bytes(BUNDLE)
        self.api.side_effect = [
            {"id": "a"}, {"tracks": [track(8)]}, {"versionCode": 9, "sha256": SHA},
            track(9), {}, {}, {"id": "b"}, {"tracks": [track(9)]}, {},
        ]
        play.main("run")
        self.assertEqual(self.methods(), ["POST", "GET", "POST", "PUT", "POST", "POST",
                                          "POST", "GET", "DELETE"])
        calls = self.api.call_args_list
        for call in calls:
            self.assertIn("/applications/" + KIOSK + "/edits", call.args[1])
        self.assertTrue(calls[2].args[1].endswith("/a/bundles?uploadType=media"))
        self.assertEqual(calls[2].args[2], BUNDLE)
        self.assertTrue(calls[3].args[1].endswith("/a/tracks/internal"))
        expected = track(9)
        expected["releases"][0]["releaseNotes"] = [{"language": "en-US", "text": "Release notes"}]
        self.assertEqual(calls[3].args[2], expected)
        self.assertTrue(calls[4].args[1].endswith("/a:validate"))
        self.assertTrue(calls[5].args[1].endswith("/a:commit"))

    def test_validation_failure_discards_edit(self):
        self.api.side_effect = [
            {"id": "a"}, {"tracks": [track()]}, {"versionCode": 32, "sha256": SHA},
            track(32), RuntimeError("Validation failed"), {},
        ]
        with self.assertRaisesRegex(RuntimeError, "Validation failed"):
            play.edit(VIEW, BUNDLE)
        self.assertEqual(self.methods(), ["POST", "GET", "POST", "PUT", "POST", "DELETE"])

    def test_stage_by_id_and_recheck_bytes_before_upload(self):
        asset = {"name": VIEW + ".aab", "id": 12, "size": len(BUNDLE)}
        draft = json.dumps({"id": 234, "draft": True, "assets": [asset]})
        self.gh.side_effect = [draft, BUNDLE]
        play.stage("verify", "234", SHA)
        self.assertEqual(play.bundle_path().read_bytes(), BUNDLE)
        self.assertEqual(self.gh.call_args.args[0][-1], play.REPO + "/assets/12")
        os.environ["OPERATION"] = "publish-view"
        play.bundle_path().write_bytes(BUNDLE + b"changed")
        with self.assertRaises(ValueError):
            play.main("run")
        self.api.assert_not_called()

    def test_stage_fails_closed(self):
        asset = {"name": VIEW + ".aab", "id": 12, "size": len(BUNDLE)}
        with self.assertRaises(ValueError):
            play.stage("publish-view", "../123", SHA)
        self.gh.assert_not_called()
        for published, op, assets, digest in [
            (True, "publish-view", [asset], SHA), (False, "publish-kiosk", [asset], SHA),
            (False, "publish-view", [asset], "0" * 64), (False, "verify", [asset, asset], SHA)
        ]:
            self.gh.side_effect = [json.dumps({"id": 234, "draft": not published,
                                               "assets": assets}), BUNDLE]
            with self.assertRaises(ValueError):
                play.stage(op, "234", digest)
            self.assertFalse(play.bundle_path().exists())
        self.api.assert_not_called()


if __name__ == "__main__":
    unittest.main()
