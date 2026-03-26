"""
main.py -- Entry point for the DAG-based Cricket Analytics System.

Run with:
    python main.py

Demonstrates:
  - Demo 1: Player Predictor    (M1 - dream team selection scoring)
  - Demo 2: Multi-model + reuse (M1 + M2 - shared cricket feature reuse)
  - Demo 3: Fantasy Optimizer   (M3 - full fantasy cricket hybrid DAG)
"""

import asyncio
import json
import logging
import uuid

# Use ASCII-safe format for Windows terminal compatibility
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
)

from src.api.gateway import handle_inference_request


def print_response(label: str, response) -> None:
    print()
    print("=" * 65)
    print(f"  {label}")
    print(f"  Request ID : {response.request_id}")
    print(f"  Elapsed    : {response.elapsed_ms} ms")
    print("=" * 65)
    for mr in response.model_results:
        status_icon = {"SUCCESS": "[OK]", "PARTIAL_FAILURE": "[WARN]", "FAILED": "[FAIL]"}.get(mr.status, "?")
        print(f"\n  {status_icon} Model: {mr.model_id}  -->  {mr.status}")
        if mr.features:
            print(f"     Features resolved:")
            for k, v in mr.features.items():
                print(f"       {k}: {v}")
        if mr.error:
            print(f"     Error: {mr.error}")
    print("=" * 65)


async def main():
    payload = {
        "player_id": "player_12345",
        "venue_id": "venue_400",
        "matchup": "matchup_500",
        "weather": "clear",
        "toss_winner": "batting",
        "innings": 1,
    }

    # ------------------------------------------------------------------
    # Demo 1: Player Predictor - dream team selection scoring
    # ------------------------------------------------------------------
    print("\nDemo 1: Single Model (M1 -- Player Predictor)")
    resp1 = await handle_inference_request(
        request_id=str(uuid.uuid4()),
        payload=payload,
        model_ids=["M1_player_predictor"],
    )
    print_response("Demo 1: M1_player_predictor (player_12345 @ venue_400)", resp1)

    # ------------------------------------------------------------------
    # Demo 2: Multi-model - shared features computed exactly ONCE
    # ------------------------------------------------------------------
    print("\nDemo 2: Multi-Model (M1 + M2 -- Shared feature reuse)")
    resp2 = await handle_inference_request(
        request_id=str(uuid.uuid4()),
        payload=payload,
        model_ids=["M1_player_predictor", "M2_match_analyzer"],
    )
    print_response("Demo 2: M1 + M2 (shared reuse)", resp2)

    # ------------------------------------------------------------------
    # Demo 3: Fantasy Optimizer - full fantasy cricket unified DAG
    # ------------------------------------------------------------------
    print("\nDemo 3: Fantasy Optimizer (M3 -- Full Cricket DAG)")
    resp3 = await handle_inference_request(
        request_id=str(uuid.uuid4()),
        payload=payload,
        model_ids=["M3_fantasy_optimizer"],
    )
    print_response("Demo 3: M3_fantasy_optimizer", resp3)

    # ------------------------------------------------------------------
    # Demo 4: All models at once (Bumrah @ Chepauk vs RCB)
    # ------------------------------------------------------------------
    print("\nDemo 4: All Cricket models (Bumrah @ Chepauk)")
    payload_bumrah = {
        "player_id": "jasprit_bumrah",
        "venue_id": "chepauk",
        "matchup": "RCB_vs_CSK",
        "weather": "humid",
        "toss_winner": "bowling",
        "innings": 2,
    }
    resp4 = await handle_inference_request(
        request_id=str(uuid.uuid4()),
        payload=payload_bumrah,
        model_ids=["M1_player_predictor", "M2_match_analyzer", "M3_fantasy_optimizer"],
    )
    print_response("Demo 4: M1+M2+M3 (Bumrah @ Chepauk, max parallelism)", resp4)


if __name__ == "__main__":
    asyncio.run(main())
