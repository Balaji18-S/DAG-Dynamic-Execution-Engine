"""
verify_output.py - Clean output verification script (no unicode, no emoji).
Runs all 4 demo scenarios and prints structured results.
"""
import asyncio
import logging
import uuid

# Suppress INFO logs so only our print statements show
logging.disable(logging.CRITICAL)

from src.api.gateway import handle_inference_request


async def run():
    payload = {"user_id": "user_42", "item_id": "item_007"}

    scenarios = [
        ("DEMO 1 - Single Model",         ["M1_similarity_ranker"]),
        ("DEMO 2 - Multi-Model (M1+M2)",   ["M1_similarity_ranker", "M2_collaborative_ranker"]),
        ("DEMO 3 - Hybrid Model (M3)",     ["M3_hybrid_ranker"]),
        ("DEMO 4 - All Models (M1+M2+M3)", ["M1_similarity_ranker", "M2_collaborative_ranker", "M3_hybrid_ranker"]),
    ]

    all_passed = True

    for label, model_ids in scenarios:
        print()
        print("-" * 60)
        print(f"  {label}")
        print(f"  Models requested : {model_ids}")
        print("-" * 60)

        resp = await handle_inference_request(
            request_id=str(uuid.uuid4()),
            payload=payload,
            model_ids=model_ids,
        )

        print(f"  Elapsed          : {resp.elapsed_ms} ms")
        print(f"  Execution layers : (see DAGPlanner logs above)")

        for mr in resp.model_results:
            ok = mr.status == "SUCCESS"
            if not ok:
                all_passed = False
            tag = "[PASS]" if ok else "[FAIL]"
            print(f"\n  {tag}  Model  : {mr.model_id}")
            print(f"         Status : {mr.status}")
            if mr.features:
                for feat_id, value in mr.features.items():
                    print(f"         Feature '{feat_id}': {value}")
            if mr.error:
                print(f"         Error  : {mr.error}")

    print()
    print("=" * 60)
    if all_passed:
        print("  RESULT: ALL DEMOS PASSED - System is working correctly.")
    else:
        print("  RESULT: SOME DEMOS FAILED - Check above for details.")
    print("=" * 60)


if __name__ == "__main__":
    asyncio.run(run())
