"""
Worker Pool: Stateless async workers that execute feature computation logic.

Each worker:
  1. Checks the Global Cache for a pre-computed result (cache hit → skip).
  2. Builds a local context dict from already-resolved parent results.
  3. Executes the feature's compute_func.
  4. Implements exponential backoff retry on transient failures.
  5. Writes the result to the Intra-Request FeatureStateStore.
"""

import asyncio
import logging
from typing import Any, Callable, Optional

from src.cache.global_cache import InMemoryGlobalCache
from src.cache.store import FeatureStateStore
from src.planner.types import FeatureNode, FeatureState

logger = logging.getLogger(__name__)

MAX_RETRIES = 3
BASE_BACKOFF_SECONDS = 0.5  # Doubles on each retry: 0.5s, 1s, 2s


class Worker:
    """
    A stateless async worker responsible for executing a single FeatureNode.
    """

    def __init__(
        self,
        store: FeatureStateStore,
        global_cache: InMemoryGlobalCache,
        request_context: dict,
    ):
        self.store = store
        self.global_cache = global_cache
        self.request_context = request_context

    async def execute(self, node: FeatureNode) -> bool:
        """
        Executes the feature node.
        Returns True on success, False on terminal failure.
        """
        feature_id = node.feature_id
        node.state = FeatureState.RUNNING

        # --- Tier 1: Intra-Request Cache Check ---
        if await self.store.has(feature_id):
            logger.info(f"[Worker] HIT (intra-request): {feature_id}")
            node.result = await self.store.get(feature_id)
            node.state = FeatureState.COMPLETED
            return True

        # --- Tier 2: Global Inter-Request Cache Check ---
        cached = self.global_cache.get(feature_id, self.request_context)
        if cached is not None:
            logger.info(f"[Worker] HIT (global cache): {feature_id}")
            node.result = cached
            node.state = FeatureState.COMPLETED
            await self.store.set(feature_id, cached)
            return True

        # --- Build context dict for the compute function ---
        # Inject resolved parent feature results into a local context map
        local_ctx = dict(self.request_context)
        for dep_id in node.dependencies:
            dep_result = await self.store.get(dep_id)
            local_ctx[dep_id] = dep_result

        # --- Execute with Exponential Backoff Retry ---
        result = await self._execute_with_retry(node.compute_func, local_ctx)

        if result is not None:
            node.result = result
            node.state = FeatureState.COMPLETED
            # Write to both caches
            await self.store.set(feature_id, result)
            self.global_cache.set(feature_id, self.request_context, result)
            logger.info(f"[Worker] COMPLETED: {feature_id} -> {result}")
            return True
        else:
            node.state = FeatureState.FAILED
            logger.error(f"[Worker] FAILED (all retries exhausted): {feature_id}")
            return False

    async def _execute_with_retry(
        self, compute_func: Callable, context: dict
    ) -> Optional[Any]:
        """
        Calls compute_func with exponential backoff on transient failures.
        Returns the result on success, None on terminal failure.
        """
        for attempt in range(1, MAX_RETRIES + 1):
            try:
                result = await compute_func(context)
                return result
            except Exception as e:
                wait = BASE_BACKOFF_SECONDS * (2 ** (attempt - 1))
                logger.warning(
                    f"[Worker] Attempt {attempt}/{MAX_RETRIES} failed: {e}. "
                    f"Retrying in {wait:.1f}s..."
                )
                if attempt < MAX_RETRIES:
                    await asyncio.sleep(wait)
        return None
