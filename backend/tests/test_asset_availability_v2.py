import time
import unittest

from app.connectors.iqoption_broker import IQOptionBrokerConnector


class AssetAvailabilityV2Tests(unittest.TestCase):
    def setUp(self):
        self.connector = IQOptionBrokerConnector(balance_mode="PRACTICE")

    def test_missing_snapshot_never_synthesizes_static_active_id(self):
        self.connector._init_snapshot = None
        self.assertEqual([], self.connector._resolve_targets("EUR/USD", 60))

    def test_closed_or_suspended_assets_are_not_selected(self):
        now = int(time.time())
        payload = {
            "turbo": {
                "actives": {
                    "1": {
                        "id": 1, "name": "front.EURUSD",
                        "enabled": True, "is_suspended": False,
                        "schedule": [[1, 2]],
                        "option": {"profit": {"commission": 15}},
                    }
                }
            },
            "binary": {"actives": {}},
        }
        candidates = self.connector._parse_init_candidates(payload, now)
        self.connector._init_snapshot = {"fetched_at": time.time(), "candidates": candidates}
        self.assertEqual([], self.connector._resolve_targets("EUR/USD", 60))

    def test_missing_broker_flags_are_unknown_and_excluded(self):
        payload = {
            "turbo": {
                "actives": {
                    "1": {
                        "id": 1, "name": "front.EURUSD",
                        "option": {"profit": {"commission": 15}},
                    }
                }
            },
            "binary": {"actives": {}},
        }
        candidates = self.connector._parse_init_candidates(payload, int(time.time()))
        self.assertEqual([], candidates)

    def test_open_asset_requires_verified_payout_and_matching_duration_family(self):
        now = int(time.time())
        payload = {
            "turbo": {
                "actives": {
                    "76": {
                        "id": 76, "name": "front.EURUSD-OTC",
                        "enabled": True, "is_suspended": False,
                        "schedule": [[1, 4102444800]],
                        "option": {"profit": {"commission": 13}},
                    }
                }
            },
            "binary": {"actives": {}},
        }
        candidates = self.connector._parse_init_candidates(payload, now)
        self.connector._init_snapshot = {"fetched_at": time.time(), "candidates": candidates}
        targets = self.connector._resolve_targets("EUR/USD", 60)
        self.assertEqual([76], [item["active_id"] for item in targets])
        self.assertEqual([3], [item["option_type_id"] for item in targets])
        self.assertEqual(87, targets[0]["profit_percent"])
        self.assertTrue(targets[0]["payout_verified"])
        self.assertEqual([], self.connector._resolve_targets("EUR/USD", 900))

    def test_stale_snapshot_is_not_authorized(self):
        now = int(time.time())
        payload = {
            "turbo": {
                "actives": {
                    "1": {
                        "id": 1, "name": "front.EURUSD",
                        "enabled": True, "is_suspended": False,
                        "schedule": [[1, 4102444800]],
                        "option": {"profit": {"commission": 15}},
                    }
                }
            },
            "binary": {"actives": {}},
        }
        candidates = self.connector._parse_init_candidates(payload, now)
        self.connector._init_snapshot = {"fetched_at": time.time() - 120, "candidates": candidates}
        self.assertEqual([], self.connector._resolve_targets("EUR/USD", 60))


if __name__ == "__main__":
    unittest.main()
