import subprocess
import unittest
from unittest.mock import patch

from products import ALL, affected, select


class ProductChecks(unittest.TestCase):
    def test_release_metadata_and_examples_need_only_the_fast_checks(self):
        self.assertEqual(affected(["updates/channels.json", "docs/updates.md",
                                   "home-assistant/check_examples.py", "publishing/play.py"]), [])

    def test_product_source_sets_follow_gradle(self):
        for product in ALL:
            for source in (product.lower(), "test" + product, "androidTest" + product):
                self.assertEqual(affected(["app/src/" + source + "/code.kt"]), [product])
        self.assertEqual(affected(["app/src/store/file.kt"]), ["Personal", "Kiosk"])
        self.assertEqual(affected(["app/src/display/file.kt"]), ["Kiosk", "Managed"])
        self.assertEqual(affected(["provisioning/src/main/code.kt"]), ["Managed"])

    def test_shared_and_unknown_inputs_use_every_product(self):
        for path in ("app/src/main/test", "app/src/test/test", "app/build.gradle.kts", "app/editions.yaml",
                     "core/src/main/file", ".github/workflows/checks.yml", "new"):
            self.assertEqual(affected(["docs/file", path]), list(ALL))

    def test_renames_missing_history_and_manual_runs(self):
        with patch("products.subprocess.check_output") as diff:
            self.assertEqual(select(""), list(ALL))
            self.assertEqual(select("0" * 40), list(ALL))
            diff.assert_not_called()
            diff.return_value = b"app/src/personal/a\0app/src/managed/a\0"
            self.assertEqual(select("1" * 40), ["Personal", "Managed"])
            diff.side_effect = subprocess.CalledProcessError(1, "git")
            self.assertEqual(select("2" * 40), list(ALL))
