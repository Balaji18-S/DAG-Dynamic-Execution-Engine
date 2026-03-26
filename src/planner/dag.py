"""
DAG Planner: The compiler of the system.

Implements the two-phase algorithm for building a minimal, layered execution plan:

  Phase 1 — Sub-Graph Extraction  (Reverse BFS)
  -----------------------------------------------
  Starting from the union of features required by the requested models, we
  traverse BACKWARD through the global feature dependency graph discovering
  all ancestor features.  Only the resulting minimal required set V' and its
  internal edges E' are carried forward — everything else in the registry is
  pruned out.
  Time & Space: O(V' + E')

  Phase 2 — Layered Topological Sort  (Kahn's Algorithm adaptation)
  ------------------------------------------------------------------
  Standard Kahn's gives a flat linear ordering.  Here we modify it to group
  nodes into *layers*:  every feature in layer N has in_degree == 0 within the
  remaining sub-graph — meaning all features in the same layer can execute
  concurrently.  Layer N+1 starts only after all preceding layers are complete.
  Time & Space: O(V' + E')

  Total: O(V' + E')  (highly optimized — never touches the full O(V+E) registry)

Output: ExecutionGraph with
  - nodes            : the pruned FeatureNode map
  - adjacency_list   : forward fan-out edges
  - in_degree        : original fan-in counts (used by Orchestrator for bookkeeping)
  - execution_layers : [[layer-0 features], [layer-1 features], ...]
"""

import copy
from collections import deque
from typing import Dict, List, Set

from src.metadata.registry import get_feature_node, get_model_features
from src.planner.types import ExecutionGraph, FeatureNode, FeatureState


class CircularDependencyError(Exception):
    """Raised when a cycle is detected in the feature dependency graph."""


class DAGPlanner:
    """
    Builds a minimal, layered ExecutionGraph at runtime for a given set of
    requested model IDs using the two-phase algorithm described above.
    """

    # ------------------------------------------------------------------
    # Public API
    # ------------------------------------------------------------------

    def build(self, model_ids: List[str]) -> ExecutionGraph:
        """
        Main entry point.
        Returns a fully constructed ExecutionGraph ready for the Orchestrator.
        """
        minimal_required_set, adjacency_list, in_degree, nodes = \
            self._phase1_subgraph_extraction(model_ids)

        execution_layers = self._phase2_layered_topological_sort(
            minimal_required_set, adjacency_list, in_degree
        )

        graph = ExecutionGraph(
            nodes=nodes,
            adjacency_list=adjacency_list,
            in_degree=in_degree,
            execution_layers=execution_layers,
        )

        print(f"[DAGPlanner] {graph.summary()}")
        return graph

    # ------------------------------------------------------------------
    # Phase 1 – Sub-Graph Extraction  (Reverse BFS)
    # ------------------------------------------------------------------

    def _phase1_subgraph_extraction(
        self, model_ids: List[str]
    ):
        """
        Reverse BFS from the target feature set to discover all ancestors.

        Returns:
          minimal_required_set : set of feature_ids in the pruned sub-graph
          adjacency_list       : forward edges  feature -> [downstream features]
          in_degree            : feature -> # of upstream dependencies (within sub-graph)
          nodes                : feature_id -> deep-copied FeatureNode
        """

        # ── Target Identification ──────────────────────────────────────
        target_features: Set[str] = set()
        for model_id in model_ids:
            for fid in get_model_features(model_id):
                target_features.add(fid)

        print(f"[DAGPlanner] Phase 1 | Target features for {model_ids}: {target_features}")

        # ── Data structures (mirror the pseudocode exactly) ────────────
        minimal_required_set: Set[str]          = set()
        sub_graph_adj:        Dict[str, List[str]] = {}   # forward edges (fan-out)
        in_degree_map:        Dict[str, int]       = {}   # fan-in counts
        nodes:                Dict[str, FeatureNode] = {}

        # Initialise target features in our maps before BFS
        queue: deque = deque()
        for f in target_features:
            if f not in in_degree_map:
                in_degree_map[f] = 0
                sub_graph_adj[f] = []
                minimal_required_set.add(f)
                node = copy.deepcopy(get_feature_node(f))
                node.state = FeatureState.PENDING
                nodes[f] = node
            queue.append(f)

        # ── Reverse BFS ────────────────────────────────────────────────
        while queue:
            current_feature = queue.popleft()
            current_node    = nodes[current_feature]
            dependencies    = current_node.dependencies   # immediate parent feature IDs

            # Each dependency contributes +1 to this feature's in_degree
            in_degree_map[current_feature] += len(dependencies)

            for dep in dependencies:
                if dep not in minimal_required_set:
                    # First time we see this ancestor — initialise it
                    minimal_required_set.add(dep)
                    in_degree_map[dep] = 0
                    sub_graph_adj[dep] = []
                    dep_node = copy.deepcopy(get_feature_node(dep))
                    dep_node.state = FeatureState.PENDING
                    nodes[dep] = dep_node
                    queue.append(dep)

                # Build the FORWARD adjacency list for Phase 2
                # dep -> current_feature  (dep unlocks current_feature)
                sub_graph_adj[dep].append(current_feature)

        print(
            f"[DAGPlanner] Phase 1 | Pruned sub-graph -> "
            f"{len(minimal_required_set)} nodes, "
            f"adj={sub_graph_adj}, in_degree={in_degree_map}"
        )

        return minimal_required_set, sub_graph_adj, in_degree_map, nodes

    # ------------------------------------------------------------------
    # Phase 2 – Layered Topological Sort  (Kahn's Algorithm adaptation)
    # ------------------------------------------------------------------

    def _phase2_layered_topological_sort(
        self,
        minimal_required_set: Set[str],
        adjacency_list:       Dict[str, List[str]],
        in_degree:            Dict[str, int],
    ) -> List[List[str]]:
        """
        Adapts Kahn's algorithm to produce *layers* instead of a flat order.

        Each layer contains all features whose in_degree dropped to 0 after
        processing the previous layer — they are safe to run in parallel.

        Raises CircularDependencyError if a cycle is detected.
        """

        # Work on a local mutable copy of in_degrees
        working_in_degree = dict(in_degree)

        execution_layers: List[List[str]] = []

        # ── Seed: layer 0 = all root features (in_degree == 0) ────────
        current_layer: List[str] = [
            fid for fid, deg in working_in_degree.items() if deg == 0
        ]

        # Cycle guard: no roots but non-empty graph → cycle exists
        if not current_layer and minimal_required_set:
            raise CircularDependencyError(
                "Cycle detected in feature graph — no root nodes found."
            )

        processed_count = 0

        while current_layer:
            execution_layers.append(current_layer)
            processed_count += len(current_layer)
            next_layer: List[str] = []

            for feature in current_layer:
                for downstream in adjacency_list.get(feature, []):
                    working_in_degree[downstream] -= 1
                    if working_in_degree[downstream] == 0:
                        next_layer.append(downstream)

            current_layer = next_layer

        # Final validation: unreachable nodes → cycle deep in sub-graph
        if processed_count != len(minimal_required_set):
            raise CircularDependencyError(
                f"Cycle detected in sub-graph dependencies. "
                f"Processed {processed_count} of {len(minimal_required_set)} features."
            )

        print(f"[DAGPlanner] Phase 2 | Execution layers: {execution_layers}")
        return execution_layers
