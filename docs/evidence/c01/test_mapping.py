import unittest

from mapping import map_event


class MappingTest(unittest.TestCase):
    def test_standard_starts(self):
        for kind in ("select", "input", "confirm"):
            with self.subTest(kind=kind):
                self.assertEqual(map_event({"type": "ui_prompt_start", "reason": "ui_prompt", "kind": kind, "title": "Synthetic"}),
                                 {"state": "open", "kind": kind, "title": "Synthetic"})

    def test_end_has_no_invented_identity_or_outcome(self):
        self.assertEqual(map_event({"type": "ui_prompt_end", "reason": "ui_prompt"}), {"state": "closed"})
        self.assertEqual(map_event({"type": "ui_prompt_end", "reason": "ui_prompt", "kind": "input", "title": "Synthetic"}), {"state": "closed"})

    def test_unrelated_events_are_ignored(self):
        self.assertIsNone(map_event({"type": "ui_prompt_start", "reason": "other", "kind": "input"}))
        self.assertIsNone(map_event({"type": "ui_prompt_start", "reason": "ui_prompt", "kind": "custom"}))
        self.assertIsNone(map_event({"type": "unrelated", "reason": "ui_prompt"}))


if __name__ == "__main__":
    unittest.main()
