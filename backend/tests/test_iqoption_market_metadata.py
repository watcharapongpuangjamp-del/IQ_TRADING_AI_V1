import asyncio

from app.connectors.iqoption_broker import IQOptionBrokerConnector


def _connector() -> IQOptionBrokerConnector:
    return IQOptionBrokerConnector(balance_mode="PRACTICE")


def test_order_targets_require_exact_broker_metadata_and_product_family() -> None:
    connector = _connector()
    connector._init_snapshot = {
        "candidates": [
            {"active_id": 10, "ticker": "EURUSD", "option_type_id": 3, "tradable": True, "profit_percent": 85},
            {"active_id": 11, "ticker": "EURUSD", "option_type_id": 1, "tradable": True, "profit_percent": 82},
            {"active_id": 12, "ticker": "EURUSD-OTC", "option_type_id": 3, "tradable": True, "profit_percent": 80},
            {"active_id": 13, "ticker": "GBPUSD", "option_type_id": 3, "tradable": True, "profit_percent": 80},
            {"active_id": 14, "ticker": "EURUSD", "option_type_id": 3, "tradable": False, "profit_percent": 85},
        ]
    }

    turbo = connector._resolve_targets("EUR/USD", 60)
    binary = connector._resolve_targets("EUR/USD", 600)

    assert [item["active_id"] for item in turbo] == [10]
    assert {item["option_type_id"] for item in turbo} == {3}
    assert [item["active_id"] for item in binary] == [11]
    assert {item["option_type_id"] for item in binary} == {1}
    # Selecting EUR/USD must never silently switch to EUR/USD-OTC.
    assert connector._resolve_targets("EUR/USD-OTC", 60) == [connector._init_snapshot["candidates"][2]]
    assert connector._resolve_candle_active_ids("EUR/USD") == [10, 11]
    assert connector._resolve_candle_active_ids("EUR/USD-OTC") == [12]


def test_empty_broker_metadata_never_uses_hardcoded_active_id_fallbacks() -> None:
    connector = _connector()
    connector._init_snapshot = {"candidates": []}

    assert connector._resolve_targets("EUR/USD", 60) == []
    assert connector._resolve_targets("EUR/USD", 600) == []
    assert connector._resolve_candle_active_ids("EUR/USD") == []


def test_submit_order_fails_closed_without_broker_confirmed_market() -> None:
    connector = _connector()
    connector._connected = True
    connector._practice_balance_id = 123

    async def balance() -> float:
        return 1000.0

    async def init_data(force: bool = False):
        connector._init_snapshot = {"candidates": []}
        return connector._init_snapshot

    connector.get_balance = balance
    connector._ensure_init_data = init_data

    result = asyncio.run(
        connector.submit_order(
            instrument="EUR/USD",
            timeframe="1m",
            direction="CALL",
            amount=1.0,
            expiry_seconds=60,
            correlation_id="metadata-missing-001",
        )
    )

    assert result.lifecycle_state == "REJECTED"
    assert result.status == "REJECTED"
    assert result.broker_order_id is None
    assert "no order was submitted" in result.message.lower()
