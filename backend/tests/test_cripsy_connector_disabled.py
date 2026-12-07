import asyncio

import pytest

from app.connectors.cripsy_broker import CrispyBinaryApiConnector


def test_cripsy_connector_is_explicitly_disabled_and_has_no_capabilities() -> None:
    connector = CrispyBinaryApiConnector(
        email="practice@example.invalid",
        password="not-a-real-password",
        balance_mode="PRACTICE",
        initial_balance=10000.0,
    )

    assert connector.connected is False
    assert connector.live_authorized is False
    assert connector.get_capabilities() == []
    assert "disabled" in connector.name


@pytest.mark.parametrize(
    "operation",
    [
        lambda c: c.connect(),
        lambda c: c.get_market_data("EUR/USD"),
        lambda c: c.get_candles("EUR/USD", "1m"),
        lambda c: c.get_balance(),
        lambda c: c.submit_order("EUR/USD", "1m", "CALL", 1.0, 60),
        lambda c: c.get_order_status("fake-order"),
        lambda c: c.get_settlement_result("fake-order"),
        lambda c: c.reconcile_order("fake-order"),
    ],
)
def test_cripsy_connector_never_returns_synthetic_broker_data(operation) -> None:
    connector = CrispyBinaryApiConnector()

    with pytest.raises(RuntimeError, match="connector is disabled"):
        asyncio.run(operation(connector))


def test_cripsy_disconnect_is_safe_and_does_not_enable_connector() -> None:
    connector = CrispyBinaryApiConnector()
    asyncio.run(connector.disconnect())
    assert connector.connected is False
