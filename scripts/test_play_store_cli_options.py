"""CLI rejection contracts: incompatible options must never be ignored."""
import contextlib
import io
import sys
import unittest
from unittest.mock import patch

import play_store


class CliOptionTests(unittest.TestCase):
    def test_stage_rejects_prepare_only_metadata(self):
        argv = [
            "play_store.py", "stage",
            "--output", "batch",
            "--state", "state.json",
            "--metadata", "new-approved-text.json",
        ]
        with patch.object(sys, "argv", argv), \
                patch.object(play_store, "stage") as stage, \
                contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error:
                play_store.main()
            self.assertEqual(2, error.exception.code)
            stage.assert_not_called()

    def test_all_incompatible_options_fail_before_dispatch(self):
        for action in ["prepare", "check", "preflight", "stage", "verify", "commit"]:
            rejected = []
            if action != "prepare":
                rejected += [["--metadata", "texts.json"], ["--ios-root", "ios"]]
            if action in {"prepare", "check"}:
                rejected += [["--state", "state.json"]]
            if action != "preflight":
                rejected += [["--exclusive-access-confirmed"]]
            if action != "commit":
                rejected += [["--console-clear-confirmed"], ["--managed-publishing-confirmed"]]
            for option in rejected:
                with self.subTest(action=action, option=option), \
                        patch.object(sys, "argv", [
                            "play_store.py", action, "--output", "batch", *option]), \
                        patch.object(play_store.PlayAPI, "call") as remote, \
                        patch.object(play_store, "prepare") as prepare, \
                        contextlib.redirect_stderr(io.StringIO()):
                    with self.assertRaises(SystemExit) as error:
                        play_store.main()
                    self.assertEqual(2, error.exception.code)
                    remote.assert_not_called()
                    prepare.assert_not_called()
