"""
Execution Orchestrator: The engine that drives layer-by-layer parallel
feature computation using the execution_layers produced by the DAG Planner.

Algorithm (matches Phase 2 output exactly):
  For each layer in execution_layers:
    1. Launch ALL features in the layer concurrently via asyncio.gather().
    2. Wait for every task in the layer to settle (success, failure, or cancel).
    3. Propagate cascading cancellations before advancing to the next layer.
    4. A layer with any FAILED feature stops dependent downstream layers from
       running — but independent parallel branches are unaffected.

Guarantees:
  - Every feature in layer N is executed concurrently (max safe parallelism).
  - Layer N+1 never starts until every feature in layer N has settled.
  - No feature is computed twice (two-tier cache in Worker).
  - Partial results are always returned -- a failed branch never blocks success branches.
"""

import asyncio
import logging
from collections import deque
from typing import Dict, List, Set

from src.cache.global_cache import InMemoryGlobalCache
from src.cache.store import FeatureStateStore
from src.planner.types import ExecutionGraph, FeatureState
from src.workers.pool import Worker

logger = logging.getLogger(__name__)


class Orchestrator:
    """
    Drives the DAG execution layer-by-layer using the pre-computed
    execution_layers from the DAG Planner.
    """

    def __init__(self, global_cache: InMemoryGlobalCache):
        self.global_cache = global_cache

    async def run(
        self,
        graph: ExecutionGraph,
        request_context: dict,
    ) -> Dict[str, object]:
        """
        Execute the graph layer by layer and return a {feature_id: result}
        dict for all COMPLETED nodes.  Partial results are returned if some
        branches fail.
        """
        store  = FeatureStateStore()
        failed: Set[str] = set()   # features that have permanently failed

        logger.info(
            f"[Orchestrator] Starting execution | "
            f"{len(graph.execution_layers)} layers | "
            f"{len(graph.nodes)} total features"
        )

        for layer_idx, layer in enumerate(graph.execution_layers):
            # ── Filter out features cancelled by upstream failures ──────
            ready    = []
            skipped  = []
            for fid in layer:
                node = graph.nodes[fid]
                if node.state in (FeatureState.CANCELLED, FeatureState.FAILED):
                    skipped.append(fid)
                else:
                    ready.append(fid)

            if skipped:
                logger.warning(
                    f"[Orchestrator] Layer {layer_idx} | "
                    f"Skipping cancelled/failed: {skipped}"
                )

            if not ready:
                logger.info(
                    f"[Orchestrator] Layer {layer_idx} | "
                    f"All features skipped — advancing."
                )
                continue

            logger.info(
                f"[Orchestrator] Layer {layer_idx} | "
                f"Launching {len(ready)} feature(s) concurrently: {ready}"
            )

            # ── Execute all features in this layer concurrently ─────────
            worker = Worker(store, self.global_cache, request_context)
            results = await asyncio.gather(
                *[worker.execute(graph.nodes[fid]) for fid in ready],
                return_exceptions=False,
            )

            # ── Collect failures and cascade cancellations ──────────────
            for fid, success in zip(ready, results):
                if not success:
                    failed.add(fid)
                    graph.nodes[fid].state = FeatureState.FAILED
                    logger.error(
                        f"[Orchestrator] FAILED: {fid} — cascading to downstream nodes."
                    )
                    self._cascade_cancel(fid, graph)

            layer_succeeded = [fid for fid, ok in zip(ready, results) if ok]
            logger.info(
                f"[Orchestrator] Layer {layer_idx} complete | "
                f"✅ {layer_succeeded} | "
                f"❌ {[fid for fid, ok in zip(ready, results) if not ok]}"
            )

        return await store.get_all()

    # ------------------------------------------------------------------
    # Helpers
    # ------------------------------------------------------------------

    def _cascade_cancel(
        self,
        failed_feature_id: str,
        graph: ExecutionGraph,
    ) -> None:
        """
        BFS from failed_feature_id — marks every reachable downstream
        feature as CANCELLED so it is skipped in subsequent layers.
        """
        queue = deque(graph.adjacency_list.get(failed_feature_id, []))
        visited: Set[str] = set()

        while queue:
            fid = queue.popleft()
            if fid in visited:
                continue
            visited.add(fid)

            node = graph.nodes.get(fid)
            if node and node.state == FeatureState.PENDING:
                node.state = FeatureState.CANCELLED
                logger.warning(f"[Orchestrator] CANCELLED (cascade from {failed_feature_id}): {fid}")
                queue.extend(graph.adjacency_list.get(fid, []))
