"""
Inter-Request Global Cache.
An optional distributed cache layer (e.g., Redis) that allows feature
results to be reused across different inference requests.

Strategy:
  - Cache Key: hash(feature_id + user_id + item_id + timestamp_bucket)
  - Before execution, workers check this cache first.
  - On miss, the feature is computed and the result is written back.

This file provides a concrete in-memory stub for local dev/testing.
Swap `InMemoryGlobalCache` with `RedisGlobalCache` for production.
"""

import hashlib
import json
import time
from typing import Any, Dict, Optional


class InMemoryGlobalCache:
    """
    In-memory stub for the global inter-request cache.
    Useful for local development and testing when Redis is unavailable.
    Supports TTL-based expiry per entry.
    """

    def __init__(self, default_ttl_seconds: int = 300):
        self._store: Dict[str, Dict] = {}
        self.default_ttl = default_ttl_seconds

    def _make_key(self, feature_id: str, context: dict) -> str:
        """
        Generates a stable cache key by hashing the feature_id and
        relevant context values (user_id, item_id).
        """
        payload = {
            "feature_id": feature_id,
            "user_id": context.get("user_id", ""),
            "item_id": context.get("item_id", ""),
        }
        raw = json.dumps(payload, sort_keys=True)
        return hashlib.sha256(raw.encode()).hexdigest()

    def get(self, feature_id: str, context: dict) -> Optional[Any]:
        """Returns cached value if it exists and hasn't expired."""
        key = self._make_key(feature_id, context)
        entry = self._store.get(key)
        if entry is None:
            return None
        if time.time() > entry["expires_at"]:
            del self._store[key]
            return None
        return entry["value"]

    def set(self, feature_id: str, context: dict, value: Any, ttl: Optional[int] = None) -> None:
        """Writes a value into the cache with an expiry time."""
        key = self._make_key(feature_id, context)
        self._store[key] = {
            "value": value,
            "expires_at": time.time() + (ttl or self.default_ttl),
        }

    def invalidate(self, feature_id: str, context: dict) -> None:
        """Explicitly removes a cache entry."""
        key = self._make_key(feature_id, context)
        self._store.pop(key, None)

    def __repr__(self) -> str:
        return f"InMemoryGlobalCache(entries={len(self._store)})"


# ---------------------------------------------------------------------------
# Production Redis stub (swap in when Redis is available)
# ---------------------------------------------------------------------------

class RedisGlobalCache:
    """
    Production-grade global cache backed by Redis.
    Requires: pip install redis
    """

    def __init__(self, host: str = "localhost", port: int = 6379, default_ttl: int = 300):
        try:
            import redis
            self._client = redis.Redis(host=host, port=port, decode_responses=True)
            self.default_ttl = default_ttl
        except ImportError:
            raise RuntimeError("Redis package not installed. Run: pip install redis")

    def _make_key(self, feature_id: str, context: dict) -> str:
        payload = {"feature_id": feature_id, "user_id": context.get("user_id", "")}
        raw = json.dumps(payload, sort_keys=True)
        return hashlib.sha256(raw.encode()).hexdigest()

    def get(self, feature_id: str, context: dict) -> Optional[Any]:
        key = self._make_key(feature_id, context)
        raw = self._client.get(key)
        return json.loads(raw) if raw else None

    def set(self, feature_id: str, context: dict, value: Any, ttl: Optional[int] = None) -> None:
        key = self._make_key(feature_id, context)
        self._client.setex(key, ttl or self.default_ttl, json.dumps(value))
