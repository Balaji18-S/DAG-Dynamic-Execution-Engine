"""
API Gateway / Request Coordinator.

Accepts an inference request containing:
  - payload  : Raw request data (user_id, item_id, etc.)
  - model_ids: List of model IDs to run (e.g., ["M1", "M3"])

Coordinates the full pipeline:
  1. DAG Planner  → builds the optimized execution graph
  2. Orchestrator → runs the parallel feature computation
  3. Model Evaluator → scores each model using its required features
  4. Returns structured response with per-model results
"""

import asyncio
import logging
import time
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional

from src.cache.global_cache import InMemoryGlobalCache
from src.metadata.registry import MODEL_REGISTRY, get_model_features
from src.orchestrator.engine import Orchestrator
from src.planner.dag import DAGPlanner
from src.planner.types import FeatureState

logger = logging.getLogger(__name__)

# Singleton global cache (shared across requests)
_global_cache = InMemoryGlobalCache(default_ttl_seconds=300)


@dataclass
class ModelResult:
    model_id: str
    status: str          # "SUCCESS" | "PARTIAL_FAILURE" | "FAILED"
    features: Dict[str, Any] = field(default_factory=dict)
    error: Optional[str] = None


@dataclass
class InferenceResponse:
    request_id: str
    elapsed_ms: float
    model_results: List[ModelResult] = field(default_factory=list)


async def handle_inference_request(
    request_id: str,
    payload: dict,
    model_ids: List[str],
) -> InferenceResponse:
    """
    Main entrypoint for an inference request.
    Orchestrates the full DAG pipeline and returns per-model results.
    """
    start = time.monotonic()
    logger.info(f"[Gateway] Request {request_id} | Models: {model_ids}")

    # Validate requested models
    unknown = [m for m in model_ids if m not in MODEL_REGISTRY]
    if unknown:
        raise ValueError(f"Unknown model IDs: {unknown}")

    # 1. Build the optimized execution graph
    planner = DAGPlanner()
    graph = planner.build(model_ids)
    logger.info(f"[Gateway] Graph built: {graph.summary()}")

    # 2. Execute the DAG in parallel
    orchestrator = Orchestrator(global_cache=_global_cache)
    computed_features = await orchestrator.run(graph, request_context=payload)

    # 3. Evaluate each model independently
    model_results = []
    for model_id in model_ids:
        required_features = get_model_features(model_id)
        model_features = {}
        failed_deps = []

        for fid in required_features:
            node = graph.nodes.get(fid)
            if node and node.state == FeatureState.COMPLETED:
                model_features[fid] = computed_features.get(fid)
            else:
                failed_deps.append(fid)

        if not failed_deps:
            status = "SUCCESS"
            error = None
        elif model_features:
            status = "PARTIAL_FAILURE"
            error = f"Some dependencies failed: {failed_deps}"
        else:
            status = "FAILED"
            error = f"All dependencies failed: {failed_deps}"

        model_results.append(ModelResult(
            model_id=model_id,
            status=status,
            features=model_features,
            error=error,
        ))
        logger.info(f"[Gateway] Model {model_id}: {status}")

    elapsed_ms = (time.monotonic() - start) * 1000
    return InferenceResponse(
        request_id=request_id,
        elapsed_ms=round(elapsed_ms, 2),
        model_results=model_results,
    )
