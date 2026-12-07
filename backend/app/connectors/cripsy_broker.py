from __future__ import annotations

from typing import Any, Dict, List, Optional

from app.connectors.base import BrokerConnector, ConnectorOrderResult


class CrispyBinaryApiConnector(BrokerConnector):
    """
    Fail-closed compatibility stub.

    The previously committed implementation generated synthetic SSIDs, a fixed
    Practice balance, fabricated quotes/candles, synthetic order IDs, and
    unconditional winning settlements. It did not establish a verified broker
    session or submit orders to IQ Option.

    Keep this class only so older imports/configuration fail safely and clearly.
    It must not be advertised or used as a trading connector until a real,
    independently tested transport implementation replaces this stub.
    """

    DISABLED_REASON = (
        "Crispy Binary API connector is disabled: no verified broker transport "
        "is implemented. Select SIMULATION for offline testing or use the "
        "separately validated IQ Option connector."
    )

    def __init__(
        self,
        email: str = "",
        password: str = "",
        balance_mode: str = "PRACTICE",
        initial_balance: float = 0.0,
        timeout_seconds: float = 12.0,
    ) -> None:
        # Accept legacy arguments for import/config compatibility only.
        # Never retain credentials or manufacture a session/balance.
        self._connected = False

    @property
    def name(self) -> str:
        return "cripsy_binary_api_disabled"

    @property
    def connected(self) -> bool:
        return False

    @property
    def live_authorized(self) -> bool:
        return False

    def get_capabilities(self) -> List[str]:
        return []

    def _disabled(self) -> RuntimeError:
        return RuntimeError(self.DISABLED_REASON)

    async def connect(self) -> bool:
        raise self._disabled()

    async def disconnect(self) -> None:
        self._connected = False

    async def get_market_data(self, instrument: str) -> Dict[str, float]:
        raise self._disabled()

    async def get_candles(
        self, instrument: str, timeframe: str, limit: int = 80
    ) -> List[Dict[str, float]]:
        raise self._disabled()

    async def get_balance(self) -> float:
        raise self._disabled()

    async def submit_order(
        self,
        instrument: str,
        timeframe: str,
        direction: str,
        amount: float,
        expiry_seconds: int,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        raise self._disabled()

    async def get_order_status(self, order_id: str) -> ConnectorOrderResult:
        raise self._disabled()

    async def get_settlement_result(self, order_id: str) -> ConnectorOrderResult:
        raise self._disabled()

    async def reconcile_order(
        self,
        order_id: str,
        correlation_id: Optional[str] = None,
    ) -> ConnectorOrderResult:
        raise self._disabled()
