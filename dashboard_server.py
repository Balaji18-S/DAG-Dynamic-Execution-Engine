"""
dashboard_server.py - Flask backend with SSE streaming for DAG execution.

Simulates the feature execution engine with realistic async timing.
Provides:
  GET /api/graph       - Returns the DAG structure (nodes + edges)
  GET /api/execute     - SSE stream of execution events
  POST /api/trigger    - Trigger a new execution run for given models
  GET /api/metrics     - Live Micrometer-style metrics snapshot (for observability panel)
  GET /api/spans       - Completed OTel span summaries (for trace viewer)
"""

import json
import time
import threading
import random
from collections import deque
from flask import Flask, jsonify, Response, request, stream_with_context
from flask_cors import CORS

app = Flask(__name__)
CORS(app)

# ---------------------------------------------------------------------------
# Graph Definition (matches the Java/Python engine)
# ---------------------------------------------------------------------------

FEATURES = {
    # Layer 0: Sources (cricket data ingestion)
    "player_stats":      {"label": "Player Stats",      "layer": 0, "deps": []},
    "match_conditions":  {"label": "Match Conditions",   "layer": 0, "deps": []},
    "recent_form":       {"label": "Recent Form",        "layer": 0, "deps": []},
    "opposition_data":   {"label": "Opposition Data",    "layer": 0, "deps": []},
    # Layer 1: Transforms (cricket feature engineering)
    "batting_index":     {"label": "Batting Index",      "layer": 1, "deps": ["player_stats", "recent_form"]},
    "bowling_index":     {"label": "Bowling Index",      "layer": 1, "deps": ["player_stats", "match_conditions"]},
    "pitch_factor":      {"label": "Pitch Factor",       "layer": 1, "deps": ["match_conditions", "opposition_data"]},
    # Layer 2: Aggregates (multi-signal scoring)
    "player_performance":{"label": "Performance Pred.",  "layer": 2, "deps": ["batting_index", "bowling_index", "pitch_factor"]},
    "win_probability":   {"label": "Win Probability",    "layer": 2, "deps": ["pitch_factor", "batting_index"]},
    "fantasy_points":    {"label": "Fantasy Points",     "layer": 2, "deps": ["batting_index", "bowling_index", "pitch_factor"]},
    # Layer 3: Final predictions
    "dream_team_score":  {"label": "Dream Team Score",   "layer": 3, "deps": ["fantasy_points", "player_performance"]},
    "mom_probability":   {"label": "MoM Probability",    "layer": 3, "deps": ["player_performance", "win_probability", "fantasy_points"]},
}

MODEL_REGISTRY = {
    "M1_player_predictor":   ["dream_team_score"],
    "M2_match_analyzer":     ["win_probability"],
    "M3_fantasy_optimizer":  ["mom_probability", "dream_team_score"],
}

# Each feature's simulated compute time range (min_ms, max_ms)
COMPUTE_TIMES = {
    "player_stats":      (80,  150),
    "match_conditions":  (60,  120),
    "recent_form":       (100, 200),
    "opposition_data":   (70,  140),
    "batting_index":     (180, 350),
    "bowling_index":     (150, 300),
    "pitch_factor":      (120, 250),
    "player_performance":(250, 450),
    "win_probability":   (200, 380),
    "fantasy_points":    (220, 400),
    "dream_team_score":  (150, 280),
    "mom_probability":   (200, 360),
}

# Cache hit probability (0.0 to 1.0)
CACHE_HIT_PROB = 0.4


# ---------------------------------------------------------------------------
# Execution simulation state
# ---------------------------------------------------------------------------

execution_state = {
    "running": False,
    "events":  [],
    "lock":    threading.Lock(),
}

# ---------------------------------------------------------------------------
# Metrics store (Micrometer-style, in-memory for simulation)
# ---------------------------------------------------------------------------

metrics_store = {
    "lock": threading.Lock(),

    # Counters
    "cache_hits":   {},   # { feature_id: int }
    "cache_misses": {},   # { feature_id: int }
    "compute_errors": {}, # { feature_id: int }

    # Timers (store list of recorded durations in ms per tag)
    "compute_durations": {},  # { feature_id: [ms, ...] }
    "planning_durations": [],  # [ms, ...]

    # Gauge snapshots
    "active_threads": 0,
    "peak_active_threads": 0,
    "queue_depth": 0,

    # Run history for sparklines
    "run_history": deque(maxlen=20),  # [{elapsed_ms, cache_hits, cache_misses, ts}]

    # OTel span records (simplified)
    "spans": deque(maxlen=200),  # [{trace_id, span_id, name, layer, elapsed_ms, status, links:[]}]
}


def _reset_run_metrics():
    """Clear per-run metrics at execution start."""
    with metrics_store["lock"]:
        metrics_store["cache_hits"] = {}
        metrics_store["cache_misses"] = {}
        metrics_store["compute_errors"] = {}
        metrics_store["compute_durations"] = {}
        metrics_store["planning_durations"] = []
        metrics_store["active_threads"] = 0
        metrics_store["queue_depth"] = 0
        metrics_store["spans"] = deque(maxlen=200)


def _record_cache(feature_id: str, hit: bool):
    with metrics_store["lock"]:
        bucket = metrics_store["cache_hits" if hit else "cache_misses"]
        bucket[feature_id] = bucket.get(feature_id, 0) + 1


def _record_duration(feature_id: str, elapsed_ms: int):
    with metrics_store["lock"]:
        lst = metrics_store["compute_durations"].setdefault(feature_id, [])
        lst.append(elapsed_ms)


def _record_span(name: str, layer: int, elapsed_ms: int, status: str,
                 dep_feature_ids: list, trace_id: str, span_id: str):
    with metrics_store["lock"]:
        metrics_store["spans"].append({
            "traceid":   trace_id,
            "spanid":    span_id,
            "name":      name,
            "layer":     layer,
            "elapsed_ms": elapsed_ms,
            "status":    status,
            "links":     dep_feature_ids,  # Span Link targets (OTel DAG fan-in)
        })


def _set_thread_gauge(active: int, queue_depth: int = 0):
    with metrics_store["lock"]:
        metrics_store["active_threads"] = active
        if active > metrics_store["peak_active_threads"]:
            metrics_store["peak_active_threads"] = active
        metrics_store["queue_depth"] = queue_depth


def simulate_execution(model_ids: list):
    """Simulate DAG execution and emit events."""
    with execution_state["lock"]:
        execution_state["running"] = True
        execution_state["events"] = []

    # Determine required features via reverse BFS (simplified)
    required = set()
    for mid in model_ids:
        if mid in MODEL_REGISTRY:
            required.update(MODEL_REGISTRY[mid])

    visited = set()
    queue = list(required)
    while queue:
        fid = queue.pop(0)
        if fid in visited:
            continue
        visited.add(fid)
        for dep in FEATURES.get(fid, {}).get("deps", []):
            if dep not in visited:
                queue.append(dep)

    # Group into layers
    layers_map: dict[int, list] = {}
    for fid in visited:
        layer = FEATURES[fid]["layer"]
        layers_map.setdefault(layer, []).append(fid)

    # Emit start event
    start_ms = int(time.time() * 1000)
    trace_id = "%032x" % random.getrandbits(128)  # fake trace ID (128-bit hex)
    _reset_run_metrics()

    # Simulate planning phase timing
    plan_ms = random.randint(2, 12)
    with metrics_store["lock"]:
        metrics_store["planning_durations"].append(plan_ms)

    emit_event("execution_start", {
        "models": model_ids,
        "features": list(visited),
        "layers": [sorted(layers_map.get(i, [])) for i in sorted(layers_map)],
        "timestamp": start_ms,
    })

    cache_hits = 0
    cache_misses = 0
    feature_times = {}

    # Execute layer by layer, features in a layer run "in parallel" (threads)
    for layer_idx in sorted(layers_map.keys()):
        layer_features = sorted(layers_map[layer_idx])
        threads = []
        results = {}

        span_registry = {}   # fid -> span_id (simulating OTel span registry)

        def run_feature(fid, layer_i):
            t0 = time.time()
            is_hit = random.random() < CACHE_HIT_PROB
            span_id = "%016x" % random.getrandbits(64)
            span_registry[fid] = span_id

            # Simulate active-thread gauge increment
            _set_thread_gauge(
                active=sum(1 for _ in threads if _.is_alive()),
                queue_depth=max(0, len(layer_features) - sum(1 for _ in threads if _.is_alive()))
            )

            # RUNNING
            emit_event("feature_update", {
                "feature_id": fid,
                "state": "RUNNING",
                "layer": layer_i,
                "cache_hit": False,
                "elapsed_ms": 0,
                "span_id": span_id,
                "trace_id": trace_id,
            })

            # Record cache metric
            _record_cache(fid, is_hit)

            if is_hit:
                time.sleep(random.uniform(0.01, 0.03))  # Cache lookup time
                elapsed = int((time.time() - t0) * 1000)
                results[fid] = {"hit": True, "elapsed": elapsed}
                # Still record a short span for cache hits
                dep_ids = FEATURES.get(fid, {}).get("deps", [])
                _record_span(
                    name=f"cache_hit_{fid}", layer=layer_i,
                    elapsed_ms=elapsed, status="cached",
                    dep_feature_ids=[span_registry.get(d) for d in dep_ids if d in span_registry],
                    trace_id=trace_id, span_id=span_id
                )
                emit_event("feature_update", {
                    "feature_id": fid,
                    "state": "COMPLETED",
                    "layer": layer_i,
                    "cache_hit": True,
                    "elapsed_ms": elapsed,
                    "result_summary": "cached",
                    "span_id": span_id,
                })
            else:
                min_ms, max_ms = COMPUTE_TIMES.get(fid, (100, 300))
                delay = random.uniform(min_ms / 1000, max_ms / 1000)
                time.sleep(delay)
                elapsed = int((time.time() - t0) * 1000)
                results[fid] = {"hit": False, "elapsed": elapsed}
                _record_duration(fid, elapsed)

                dep_ids = FEATURES.get(fid, {}).get("deps", [])
                _record_span(
                    name=f"compute_{fid}", layer=layer_i,
                    elapsed_ms=elapsed, status="success",
                    dep_feature_ids=[span_registry.get(d) for d in dep_ids if d in span_registry],
                    trace_id=trace_id, span_id=span_id
                )
                emit_event("feature_update", {
                    "feature_id": fid,
                    "state": "COMPLETED",
                    "layer": layer_i,
                    "cache_hit": False,
                    "elapsed_ms": elapsed,
                    "result_summary": f"{round(random.uniform(0.1, 0.99), 3)}",
                    "span_id": span_id,
                })

        for fid in layer_features:
            t = threading.Thread(target=run_feature, args=(fid, layer_idx), daemon=True)
            threads.append(t)

        for t in threads:
            t.start()
        for t in threads:
            t.join()

        for fid, res in results.items():
            feature_times[fid] = res["elapsed"]
            if res["hit"]:
                cache_hits += 1
            else:
                cache_misses += 1

    # Evaluate model results
    total_elapsed = int(time.time() * 1000) - start_ms
    model_results = {}
    for mid in model_ids:
        if mid in MODEL_REGISTRY:
            required_feats = MODEL_REGISTRY[mid]
            all_done = all(f in visited for f in required_feats)
            model_results[mid] = "SUCCESS" if all_done else "FAILED"

    hit_rate = round(cache_hits / (cache_hits + cache_misses) * 100, 1) if (cache_hits + cache_misses) > 0 else 0

    emit_event("execution_complete", {
        "elapsed_ms": total_elapsed,
        "cache_hits": cache_hits,
        "cache_misses": cache_misses,
        "hit_rate": hit_rate,
        "feature_times": feature_times,
        "model_results": model_results,
    })

    # Archive run summary into run history
    with metrics_store["lock"]:
        metrics_store["run_history"].append({
            "elapsed_ms":   total_elapsed,
            "cache_hits":   cache_hits,
            "cache_misses": cache_misses,
            "hit_rate":     hit_rate,
            "ts":           int(time.time() * 1000),
        })
        metrics_store["active_threads"] = 0
        metrics_store["queue_depth"] = 0

    with execution_state["lock"]:
        execution_state["running"] = False


def emit_event(event_type: str, data: dict):
    """Append an event to the queue."""
    with execution_state["lock"]:
        execution_state["events"].append({
            "type": event_type,
            "data": data,
            "ts": int(time.time() * 1000),
        })


# ---------------------------------------------------------------------------
# Routes
# ---------------------------------------------------------------------------

@app.route("/api/graph")
def get_graph():
    """Return the full DAG structure for React Flow."""
    nodes = []
    edges = []

    for fid, meta in FEATURES.items():
        nodes.append({
            "id": fid,
            "label": meta["label"],
            "layer": meta["layer"],
        })
        for dep in meta["deps"]:
            edges.append({
                "id": f"{dep}->{fid}",
                "source": dep,
                "target": fid,
            })

    return jsonify({
        "nodes": nodes,
        "edges": edges,
        "models": list(MODEL_REGISTRY.keys()),
    })


@app.route("/api/trigger", methods=["POST"])
def trigger():
    """Trigger a new execution run."""
    body = request.json or {}
    model_ids = body.get("models", list(MODEL_REGISTRY.keys()))

    with execution_state["lock"]:
        if execution_state["running"]:
            return jsonify({"error": "Already running"}), 409
        execution_state["events"] = []

    thread = threading.Thread(target=simulate_execution, args=(model_ids,), daemon=True)
    thread.start()
    return jsonify({"status": "started", "models": model_ids})


@app.route("/api/execute")
def stream_execution():
    """SSE stream: poll events and emit as server-sent events."""
    def generate():
        last_idx = 0
        timeout_at = time.time() + 60  # max 60s stream per request

        yield "data: {\"type\": \"connected\"}\n\n"

        while time.time() < timeout_at:
            with execution_state["lock"]:
                events = execution_state["events"]
                new_events = events[last_idx:]
                last_idx = len(events)
                is_running = execution_state["running"]

            for evt in new_events:
                yield f"data: {json.dumps(evt)}\n\n"

            if not is_running and last_idx > 0 and not new_events:
                # Done and nothing more to send
                yield "data: {\"type\": \"stream_end\"}\n\n"
                break

            time.sleep(0.1)

    return Response(
        stream_with_context(generate()),
        content_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
        }
    )


@app.route("/api/metrics")
def get_metrics():
    """Return a Micrometer-style metrics snapshot for the observability panel."""
    with metrics_store["lock"]:
        all_features = list(FEATURES.keys())

        # Build per-feature metric summaries
        feature_metrics = []
        all_ids = set(
            list(metrics_store["cache_hits"].keys()) +
            list(metrics_store["cache_misses"].keys()) +
            list(metrics_store["compute_durations"].keys())
        )
        for fid in (all_ids or all_features):
            durations = metrics_store["compute_durations"].get(fid, [])
            hits      = metrics_store["cache_hits"].get(fid, 0)
            misses    = metrics_store["cache_misses"].get(fid, 0)
            feature_metrics.append({
                "feature_id":  fid,
                "cache_hits":  hits,
                "cache_misses": misses,
                "hit_rate":    round(hits / (hits + misses) * 100, 1) if (hits + misses) > 0 else 0,
                "compute_count":     len(durations),
                "avg_duration_ms":   round(sum(durations) / len(durations), 1) if durations else 0,
                "max_duration_ms":   max(durations) if durations else 0,
                "min_duration_ms":   min(durations) if durations else 0,
            })

        planning_dur = metrics_store["planning_durations"]

        return jsonify({
            # Micrometer timer: engine.planning.duration
            "planning": {
                "count":    len(planning_dur),
                "avg_ms":   round(sum(planning_dur) / len(planning_dur), 2) if planning_dur else 0,
                "max_ms":   max(planning_dur) if planning_dur else 0,
                "total_ms": sum(planning_dur),
            },

            # Micrometer gauge: executor.active.threads / executor.queue.size
            "executor": {
                "active_threads":     metrics_store["active_threads"],
                "peak_active_threads": metrics_store["peak_active_threads"],
                "queue_depth":        metrics_store["queue_depth"],
                "pool_size":          50,  # Matches Java threadPoolSize
            },

            # Per-feature metrics (feature.cache.access + feature.compute.duration)
            "features": feature_metrics,

            # Run history (for trend sparklines)
            "run_history": list(metrics_store["run_history"]),
        })


@app.route("/api/spans")
def get_spans():
    """Return completed OTel span summaries for the trace viewer panel."""
    with metrics_store["lock"]:
        spans = list(metrics_store["spans"])
    return jsonify({"spans": spans})


if __name__ == "__main__":
    app.run(port=8000, debug=True, threaded=True)
