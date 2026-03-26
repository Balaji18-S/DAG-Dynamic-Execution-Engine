"""
Cricket Analytics Feature Registry
====================================
Domain-specific metadata registry for a Cricket Analytics & Fantasy
Prediction engine using real IPL / international cricket data.

  Layer 0 (Source)    : Raw data from cricket DBs (Cricbuzz/ESPNcricinfo style)
  Layer 1 (Transform) : Feature engineering (batting, bowling, pitch indices)
  Layer 2 (Aggregate) : Multi-signal scoring (performance, win prob, fantasy)
  Layer 3 (Final)     : Business predictions (dream team, MoM probability)

Models:
  M1_player_predictor   : Individual player performance prediction
  M2_match_analyzer     : Match outcome & win probability analysis
  M3_fantasy_optimizer  : Full fantasy cricket optimization (hybrid)
"""

from typing import Callable, Dict, List
from src.planner.types import FeatureNode

# ---------------------------------------------------------------------------
# Real-world Cricket Data Stubs
# Simulates data that would come from Cricbuzz API / ESPNcricinfo DB
# ---------------------------------------------------------------------------

import random

# ── Dynamic Large Dataset Generation ──────────────────────────────────────
# Generates 50,000 players, 500 venues, and 1,000 opposition matchups
# to simulate a massive production cricket database.

PLAYER_DB = {
    "virat_kohli":    {"name": "Virat Kohli",    "role": "batsman",     "team": "RCB",  "matches": 237, "runs": 7263,  "avg": 37.25, "sr": 130.02, "centuries": 7,  "fifties": 50, "wickets": 4,   "bowl_avg": 119.50, "econ": 8.80, "catches": 109},
    "jasprit_bumrah": {"name": "Jasprit Bumrah", "role": "bowler",      "team": "MI",   "matches": 120, "runs": 56,    "avg": 5.60,  "sr": 72.73,  "centuries": 0,  "fifties": 0,  "wickets": 145, "bowl_avg": 23.31,  "econ": 7.39, "catches": 17},
    "ravindra_jadeja":{"name": "Ravindra Jadeja","role": "all_rounder", "team": "CSK",  "matches": 210, "runs": 2692,  "avg": 27.19, "sr": 128.09, "centuries": 0,  "fifties": 14, "wickets": 132, "bowl_avg": 30.11,  "econ": 7.60, "catches": 82},
    "ms_dhoni":       {"name": "MS Dhoni",       "role": "wk_batsman",  "team": "CSK",  "matches": 250, "runs": 5082,  "avg": 39.08, "sr": 135.20, "centuries": 0,  "fifties": 24, "wickets": 0,   "bowl_avg": 0,      "econ": 0,    "catches": 167},
}

RECENT_FORM_DB = {
    "virat_kohli":     [{"runs": 73, "balls": 54, "wickets": 0}, {"runs": 12, "balls": 11, "wickets": 0}, {"runs": 101, "balls": 63, "wickets": 0}, {"runs": 48, "balls": 35, "wickets": 0}, {"runs": 29, "balls": 22, "wickets": 0}],
    "jasprit_bumrah":  [{"runs": 2,  "balls": 5,  "wickets": 3}, {"runs": 0,  "balls": 1,  "wickets": 2}, {"runs": 8,  "balls": 6,  "wickets": 1}, {"runs": 0,  "balls": 2,  "wickets": 4}, {"runs": 5,  "balls": 4,  "wickets": 2}],
    "ravindra_jadeja": [{"runs": 44, "balls": 28, "wickets": 2}, {"runs": 18, "balls": 14, "wickets": 1}, {"runs": 36, "balls": 22, "wickets": 3}, {"runs": 9,  "balls": 8,  "wickets": 0}, {"runs": 52, "balls": 34, "wickets": 1}],
    "ms_dhoni":        [{"runs": 32, "balls": 17, "wickets": 0}, {"runs": 18, "balls": 12, "wickets": 0}, {"runs": 5,  "balls": 6,  "wickets": 0}, {"runs": 47, "balls": 28, "wickets": 0}, {"runs": 11, "balls": 9,  "wickets": 0}],
}

VENUE_DB = {
    "wankhede":    {"name": "Wankhede Stadium, Mumbai",    "avg_1st_score": 178, "pace_friendly": 0.6, "spin_friendly": 0.3, "dew_factor": 0.7},
    "chepauk":     {"name": "MA Chidambaram, Chennai",     "avg_1st_score": 162, "pace_friendly": 0.3, "spin_friendly": 0.8, "dew_factor": 0.6},
}

OPPOSITION_DB = {
    "CSK_vs_MI":  {"matches": 35, "team_a_wins": 20, "team_b_wins": 15, "last_5": ["CSK","MI","CSK","CSK","MI"]},
    "RCB_vs_CSK": {"matches": 30, "team_a_wins": 11, "team_b_wins": 19, "last_5": ["CSK","RCB","CSK","CSK","RCB"]},
}

# 1. Generate 50,000 synthetic players for large dataset simulation
roles = ["batsman", "bowler", "all_rounder", "wk_batsman"]
teams = ["CSK", "MI", "RCB", "KKR", "DC", "PBKS", "RR", "SRH", "GT", "LSG"]

# Keep deterministic seed so it doesn't change every restart
random.seed(42)

for i in range(50000):
    pid = f"player_{i}"
    role = random.choice(roles)
    PLAYER_DB[pid] = {
        "name": f"Generated Player {i}",
        "role": role,
        "team": random.choice(teams),
        "matches": random.randint(1, 150),
        "runs": random.randint(0, 4000) if role != "bowler" else random.randint(0, 500),
        "avg": round(random.uniform(10.0, 50.0), 2),
        "sr": round(random.uniform(100.0, 160.0), 2),
        "centuries": random.randint(0, 5),
        "fifties": random.randint(0, 20),
        "wickets": random.randint(0, 150) if role in ["bowler", "all_rounder"] else 0,
        "bowl_avg": round(random.uniform(20.0, 40.0), 2) if role != "batsman" else 0,
        "econ": round(random.uniform(6.0, 10.0), 2),
        "catches": random.randint(0, 80)
    }
    # recent form
    RECENT_FORM_DB[pid] = [
        {"runs": random.randint(0, 100), "balls": random.randint(1, 60), "wickets": random.randint(0, 4)}
        for _ in range(5)
    ]

# 2. Generate 500 synthetic venues
for i in range(500):
    VENUE_DB[f"venue_{i}"] = {
        "name": f"Dynamic Stadium {i}",
        "avg_1st_score": random.randint(140, 210),
        "pace_friendly": round(random.uniform(0.1, 0.9), 2),
        "spin_friendly": round(random.uniform(0.1, 0.9), 2),
        "dew_factor": round(random.uniform(0.1, 0.9), 2),
    }

# 3. Generate 1,000 synthetic matchups
for i in range(1000):
    OPPOSITION_DB[f"matchup_{i}"] = {
        "matches": random.randint(5, 40),
        "team_a_wins": random.randint(0, 20),
        "team_b_wins": random.randint(0, 20),
        "last_5": [random.choice(["TeamA", "TeamB"]) for _ in range(5)],
    }


# ---------------------------------------------------------------------------
# Layer 0: SOURCE Features (no dependencies)
# ---------------------------------------------------------------------------

async def fetch_player_stats(context: dict) -> dict:
    """Fetches career stats for the given player from the player database."""
    player_id = context.get("player_id", "virat_kohli")
    stats = PLAYER_DB.get(player_id, PLAYER_DB["virat_kohli"])
    return stats


async def fetch_match_conditions(context: dict) -> dict:
    """Fetches venue, pitch report, weather, and toss data."""
    venue_id = context.get("venue_id", "wankhede")
    venue = VENUE_DB.get(venue_id, VENUE_DB["wankhede"])
    return {
        **venue,
        "weather": context.get("weather", "clear"),
        "toss_winner": context.get("toss_winner", "batting"),
        "innings": context.get("innings", 1),
        "target": context.get("target", None),
    }


async def fetch_recent_form(context: dict) -> list:
    """Fetches last 5 match performances for the player."""
    player_id = context.get("player_id", "virat_kohli")
    return RECENT_FORM_DB.get(player_id, RECENT_FORM_DB["virat_kohli"])


async def fetch_opposition_data(context: dict) -> dict:
    """Fetches head-to-head stats and opposition team analysis."""
    matchup = context.get("matchup", "CSK_vs_MI")
    h2h = OPPOSITION_DB.get(matchup, OPPOSITION_DB["CSK_vs_MI"])
    return {
        **h2h,
        "opposition_strength": round(h2h["team_b_wins"] / h2h["matches"], 3),
    }


# ---------------------------------------------------------------------------
# Layer 1: TRANSFORM Features
# ---------------------------------------------------------------------------

async def compute_batting_index(context: dict) -> dict:
    """Computes a weighted batting performance index from career + recent form."""
    stats = context.get("player_stats", {})
    form = context.get("recent_form", [])
    career_avg = stats.get("avg", 25.0)
    career_sr = stats.get("sr", 120.0)

    # Recent form weighted average (last 5 matches)
    recent_runs = [m["runs"] for m in form] if form else [0]
    recent_avg = sum(recent_runs) / len(recent_runs)

    # Batting Index = 40% career avg + 30% strike rate + 30% recent form
    index = round(
        (career_avg / 50) * 0.4 + (career_sr / 150) * 0.3 + (recent_avg / 60) * 0.3, 3
    )
    return {
        "batting_index": min(index, 1.0),
        "career_avg": career_avg,
        "recent_avg": round(recent_avg, 1),
        "form_trend": "rising" if recent_runs[-1] > recent_avg else "declining",
    }


async def compute_bowling_index(context: dict) -> dict:
    """Computes bowling threat index from career economy/average + conditions."""
    stats = context.get("player_stats", {})
    conditions = context.get("match_conditions", {})
    wickets = stats.get("wickets", 0)
    econ = stats.get("econ", 9.0)
    bowl_avg = stats.get("bowl_avg", 40.0)

    # Adjust for pitch conditions
    if stats.get("role") in ("bowler", "all_rounder") and wickets > 0:
        pace_bonus = conditions.get("pace_friendly", 0.5) if "pace" not in stats.get("role", "") else conditions.get("spin_friendly", 0.5)
        raw_index = (1 - econ / 12) * 0.4 + (1 - bowl_avg / 50) * 0.35 + pace_bonus * 0.25
        index = round(min(max(raw_index, 0), 1.0), 3)
    else:
        index = 0.05  # non-bowlers

    return {
        "bowling_index": index,
        "wickets": wickets,
        "economy": econ,
        "bowl_avg": bowl_avg,
    }


async def compute_pitch_factor(context: dict) -> dict:
    """Calculates pitch/weather impact score affecting batting/bowling balance."""
    conditions = context.get("match_conditions", {})
    opposition = context.get("opposition_data", {})
    pace = conditions.get("pace_friendly", 0.5)
    spin = conditions.get("spin_friendly", 0.5)
    dew = conditions.get("dew_factor", 0.5)
    avg_score = conditions.get("avg_1st_score", 170)

    batting_ease = round((avg_score / 200) * 0.5 + dew * 0.3 + (1 - (pace + spin) / 2) * 0.2, 3)
    return {
        "batting_ease": batting_ease,
        "pace_threat": pace,
        "spin_threat": spin,
        "dew_factor": dew,
        "venue_avg_score": avg_score,
        "opposition_strength": opposition.get("opposition_strength", 0.5),
    }


# ---------------------------------------------------------------------------
# Layer 2: AGGREGATE Features
# ---------------------------------------------------------------------------

async def compute_player_performance(context: dict) -> dict:
    """Predicts expected runs/wickets for a player in this specific match."""
    batting = context.get("batting_index", {})
    bowling = context.get("bowling_index", {})
    pitch = context.get("pitch_factor", {})

    bat_idx = batting.get("batting_index", 0.5)
    bowl_idx = bowling.get("bowling_index", 0.1)
    ease = pitch.get("batting_ease", 0.5)

    predicted_runs = round(bat_idx * ease * 85, 1)  # scale to realistic runs
    predicted_wickets = round(bowl_idx * (1 - ease) * 4, 1)

    return {
        "predicted_runs": predicted_runs,
        "predicted_wickets": predicted_wickets,
        "impact_score": round(bat_idx * 0.6 + bowl_idx * 0.4, 3),
        "confidence": "high" if bat_idx > 0.7 or bowl_idx > 0.7 else "medium",
    }


async def compute_win_probability(context: dict) -> dict:
    """Calculates match win probability considering pitch + opposition + form."""
    pitch = context.get("pitch_factor", {})
    batting = context.get("batting_index", {})

    ease = pitch.get("batting_ease", 0.5)
    opp_strength = pitch.get("opposition_strength", 0.5)
    bat_idx = batting.get("batting_index", 0.5)

    # Win prob = team batting strength vs opposition, adjusted by conditions
    win_prob = round(
        bat_idx * 0.35 + (1 - opp_strength) * 0.35 + ease * 0.3, 3
    )
    return {
        "win_probability": min(win_prob, 0.95),
        "toss_advantage": pitch.get("dew_factor", 0.5) > 0.6,
        "venue_advantage": ease > 0.5,
    }


async def compute_fantasy_points(context: dict) -> dict:
    """Estimates Dream11/fantasy cricket points for the player."""
    batting = context.get("batting_index", {})
    bowling = context.get("bowling_index", {})
    pitch = context.get("pitch_factor", {})

    bat_idx = batting.get("batting_index", 0.5)
    bowl_idx = bowling.get("bowling_index", 0.1)
    ease = pitch.get("batting_ease", 0.5)
    recent_avg = batting.get("recent_avg", 25)

    # Fantasy point estimation (Dream11 style)
    batting_pts = round(bat_idx * ease * 65, 1)
    bowling_pts = round(bowl_idx * (1 - ease) * 55, 1)
    fielding_pts = 8  # avg fielding contribution
    total_pts = round(batting_pts + bowling_pts + fielding_pts, 1)

    return {
        "estimated_points": total_pts,
        "batting_pts": batting_pts,
        "bowling_pts": bowling_pts,
        "fielding_pts": fielding_pts,
        "value_rating": "premium" if total_pts > 60 else ("value" if total_pts > 35 else "budget"),
    }


# ---------------------------------------------------------------------------
# Layer 3: FINAL Features
# ---------------------------------------------------------------------------

async def compute_dream_team_score(context: dict) -> dict:
    """Generates a Dream Team selection score combining fantasy + performance."""
    fantasy = context.get("fantasy_points", {})
    performance = context.get("player_performance", {})

    est_points = fantasy.get("estimated_points", 30)
    impact = performance.get("impact_score", 0.5)

    # Dream team score = fantasy potential * match impact
    score = round(est_points * 0.6 + impact * 50 * 0.4, 1)
    should_pick = score > 40

    return {
        "dream_team_score": score,
        "should_pick": should_pick,
        "captain_worthy": score > 55,
        "vice_captain_worthy": score > 45,
        "predicted_runs": performance.get("predicted_runs", 0),
        "predicted_wickets": performance.get("predicted_wickets", 0),
    }


async def compute_mom_probability(context: dict) -> dict:
    """Predicts Man of the Match probability from all signals."""
    performance = context.get("player_performance", {})
    win_prob = context.get("win_probability", {})
    fantasy = context.get("fantasy_points", {})

    impact = performance.get("impact_score", 0.5)
    team_winning = win_prob.get("win_probability", 0.5)
    points = fantasy.get("estimated_points", 30)

    # MoM = high personal impact + team winning + fantasy value
    mom_prob = round(
        impact * 0.45 + team_winning * 0.25 + (points / 100) * 0.30, 3
    )
    return {
        "mom_probability": min(mom_prob, 0.95),
        "impact_score": impact,
        "team_win_chance": team_winning,
        "verdict": "strong_contender" if mom_prob > 0.6 else ("possible" if mom_prob > 0.4 else "unlikely"),
    }


# ---------------------------------------------------------------------------
# FEATURE REGISTRY  (Cricket Analytics Domain)
# ---------------------------------------------------------------------------

FEATURE_REGISTRY: Dict[str, FeatureNode] = {
    # ── Layer 0: Sources ──────────────────────────────────────────────────
    "player_stats": FeatureNode(
        feature_id="player_stats",
        compute_func=fetch_player_stats,
        dependencies=[],
    ),
    "match_conditions": FeatureNode(
        feature_id="match_conditions",
        compute_func=fetch_match_conditions,
        dependencies=[],
    ),
    "recent_form": FeatureNode(
        feature_id="recent_form",
        compute_func=fetch_recent_form,
        dependencies=[],
    ),
    "opposition_data": FeatureNode(
        feature_id="opposition_data",
        compute_func=fetch_opposition_data,
        dependencies=[],
    ),

    # ── Layer 1: Transforms ───────────────────────────────────────────────
    "batting_index": FeatureNode(
        feature_id="batting_index",
        compute_func=compute_batting_index,
        dependencies=["player_stats", "recent_form"],
    ),
    "bowling_index": FeatureNode(
        feature_id="bowling_index",
        compute_func=compute_bowling_index,
        dependencies=["player_stats", "match_conditions"],
    ),
    "pitch_factor": FeatureNode(
        feature_id="pitch_factor",
        compute_func=compute_pitch_factor,
        dependencies=["match_conditions", "opposition_data"],
    ),

    # ── Layer 2: Aggregates ───────────────────────────────────────────────
    "player_performance": FeatureNode(
        feature_id="player_performance",
        compute_func=compute_player_performance,
        dependencies=["batting_index", "bowling_index", "pitch_factor"],
    ),
    "win_probability": FeatureNode(
        feature_id="win_probability",
        compute_func=compute_win_probability,
        dependencies=["pitch_factor", "batting_index"],
    ),
    "fantasy_points": FeatureNode(
        feature_id="fantasy_points",
        compute_func=compute_fantasy_points,
        dependencies=["batting_index", "bowling_index", "pitch_factor"],
    ),

    # ── Layer 3: Final Scores ─────────────────────────────────────────────
    "dream_team_score": FeatureNode(
        feature_id="dream_team_score",
        compute_func=compute_dream_team_score,
        dependencies=["fantasy_points", "player_performance"],
    ),
    "mom_probability": FeatureNode(
        feature_id="mom_probability",
        compute_func=compute_mom_probability,
        dependencies=["player_performance", "win_probability", "fantasy_points"],
    ),
}

# ---------------------------------------------------------------------------
# MODEL REGISTRY  (Cricket Analytics Domain)
# ---------------------------------------------------------------------------

MODEL_REGISTRY: Dict[str, List[str]] = {
    "M1_player_predictor":  ["dream_team_score"],
    "M2_match_analyzer":    ["win_probability"],
    "M3_fantasy_optimizer": ["mom_probability", "dream_team_score"],
}


def get_feature_node(feature_id: str) -> FeatureNode:
    """Look up a feature definition from the registry."""
    if feature_id not in FEATURE_REGISTRY:
        raise KeyError(f"Feature '{feature_id}' not found in Feature Registry.")
    return FEATURE_REGISTRY[feature_id]


def get_model_features(model_id: str) -> List[str]:
    """Look up the top-level features required by a model."""
    if model_id not in MODEL_REGISTRY:
        raise KeyError(f"Model '{model_id}' not found in Model Registry.")
    return MODEL_REGISTRY[model_id]
