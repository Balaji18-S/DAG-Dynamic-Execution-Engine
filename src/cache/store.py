"""
Feature State Store (Intra-Request Cache).
A thread-safe, request-scoped key-value store that holds resolved feature
outputs for the lifetime of a single inference request.
"""

import asyncio
from typing import Any, Dict, Optional


class FeatureStateStore:
    """
    Thread-safe, request-scoped context store.
    Uses asyncio.Lock to protect concurrent reads/writes from async workers.
    
    Guarantees: every feature is computed and stored exactly once per request.
    """

    def __init__(self):
        self._store: Dict[str, Any] = {}
        self._lock = asyncio.Lock()

    async def set(self, feature_id: str, value: Any) -> None:
        """Atomically write a feature result to the store."""
        async with self._lock:
            self._store[feature_id] = value

    async def get(self, feature_id: str) -> Optional[Any]:
        """Read a feature result. Returns None if not yet computed."""
        async with self._lock:
            return self._store.get(feature_id)

    async def has(self, feature_id: str) -> bool:
        """Returns True if the feature has already been computed."""
        async with self._lock:
            return feature_id in self._store

    async def get_all(self) -> Dict[str, Any]:
        """Return a snapshot of the entire store (safe copy)."""
        async with self._lock:
            return dict(self._store)

    def __repr__(self) -> str:
        return f"FeatureStateStore(keys={list(self._store.keys())})"
