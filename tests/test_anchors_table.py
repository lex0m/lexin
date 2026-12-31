"""Anchor table regression checks for the WeChat 8.0.72-8.0.81 matrix."""
import json
from pathlib import Path
import unittest

PROJECT = Path(__file__).resolve().parents[1]
TABLE = PROJECT / "assets" / "anchors.json"


class AnchorTableTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = json.loads(TABLE.read_text(encoding="utf-8"))

    def test_all_versions_present(self):
        for v in ("8.0.72", "8.0.74", "8.0.76", "8.0.77", "8.0.78", "8.0.79", "8.0.80", "8.0.81"):
            self.assertIn(v, self.data["versions"], v)
        self.assertEqual(self.data["versions"]["8.0.81"]["code"], 3240)

    def test_8081_required_slots(self):
        slots = self.data["versions"]["8.0.81"]["slots"]
        required = ("sysmsg_parser", "msg", "revoke_handler", "chat_binder",
                    "chat_adapter", "rng", "emoji_panel", "gallery", "sns_db",
                    "sns_db2", "ad_appbrand", "ad_open", "sns_ad", "care_mode",
                    "qr_scan", "sport_util", "chat_menu", "chat_menu_select",
                    "chat_quick_select", "transform_component", "chat_bind_mvvm",
                    "chatting_context", "chatting_adapter_v3", "api_manager",
                    "chat_footer", "net_scene_queue", "mm_kernel",
                    "add_contact_label", "modify_contact_label", "core_storage",
                    "sqlite_db_wrapper", "xposed_check", "matrix_hookcheck",
                    "client_check", "stealth_extra")
        for slot in required:
            self.assertTrue(slots.get(slot), "8.0.81 missing " + slot)
        self.assertEqual(slots["sns_db"], "md3.l")
        self.assertEqual(slots["sns_db2"], "md3.l")
        self.assertEqual(len(slots["stealth_extra"]), 3)

    def test_sns_rule_matches_both_old_and_new_method_names(self):
        rule = self.data["slots"]["sns_db"]
        self.assertTrue(rule["method"].startswith("*("))
        self.assertIn("md3.l", rule["seed"])


if __name__ == "__main__":
    unittest.main(verbosity=2)