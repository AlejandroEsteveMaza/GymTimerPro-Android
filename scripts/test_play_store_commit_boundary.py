"""Commit clearance is independent from permission to stage an edit."""
import unittest
from unittest.mock import patch

import play_store as p


class CommitBoundaryTests(unittest.TestCase):
    def test_missing_confirmations_never_access_transaction(self):
        for flags in ({}, {"console_clear": True},
                      {"managed_publishing": True}):
            with self.subTest(flags=flags):
                with patch.object(p, "transaction") as transaction:
                    with self.assertRaises(ValueError) as error:
                        p.commit("missing", "missing", **flags)
                    self.assertEqual(
                        str(error.exception),
                        "Console conflict clearance and managed "
                        "publishing confirmation required",
                    )
                    transaction.assert_not_called()

    def test_confirmations_are_keyword_only(self):
        with self.assertRaises(TypeError):
            p.commit("missing", "missing", True, True)
