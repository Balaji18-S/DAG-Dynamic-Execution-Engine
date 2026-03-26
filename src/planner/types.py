"""
Data structures for the Feature Graph.
Defines the Node (Feature), the Graph, and all state enumerations.
"""

from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Callable, Dict, List, Optional


class FeatureState(str, Enum):
    PENDING    = "PENDING"
    RUNNING    = "RUNNING"
    COMPLETED  = "COMPLETED"
    FAILED     = "FAILED"
    CANCELLED  = "CANCELLED"


@dataclass
class FeatureNode:
    """
    Represents a single node (feature) in the DAG.

    feature_id   : Unique identifier for this feature.
    compute_func : The callable that computes this feature's value.
    dependencies : List of feature_ids this node depends on (parent features).
    state        : Current execution state.
    result       : Holds the computed result once COMPLETED.
    error        : Holds the error message if FAILED.
    """
    feature_id:   str
    compute_func: Callable
    dependencies: List[str]          = field(default_factory=list)
    state:        FeatureState       = FeatureState.PENDING
    result:       Optional[Any]      = None
    error:        Optional[str]      = None


@dataclass
class ExecutionGraph:
    """
    The compiled, minimal execution graph for a specific request.

    nodes            : feature_id -> FeatureNode  (all nodes in pruned sub-graph)
    adjacency_list   : feature_id -> [downstream feature IDs]  (fan-out / forward edges)
    in_degree        : feature_id -> int  (count of unsatisfied upstream dependencies)
    execution_layers : List[List[feature_id]]
                       Layer-grouped topological order produced by Phase 2.
                       Every feature inside a single layer is safe to run concurrently.
                       Example: [["F1","F2"], ["F3"], ["F4","F5","F6"]]
    """
    nodes:            Dict[str, FeatureNode]   = field(default_factory=dict)
    adjacency_list:   Dict[str, List[str]]     = field(default_factory=dict)
    in_degree:        Dict[str, int]           = field(default_factory=dict)
    execution_layers: List[List[str]]          = field(default_factory=list)

    def summary(self) -> str:
        return (
            f"ExecutionGraph("
            f"nodes={list(self.nodes.keys())}, "
            f"layers={self.execution_layers})"
        )
