package com.engine.planner;

import com.engine.graph.FeatureGraph;
import com.engine.registry.ModelRegistry;

import java.util.*;

/**
 * ExecutionPlanner - The "compiler" that builds a minimal, layered execution plan.
 *
 * Phase 1: Sub-Graph Extraction (Reverse BFS)
 *   - Starts from the union of features required by requested models.
 *   - Traverses backward through the FeatureGraph to discover all ancestor features.
 *   - Produces the minimal required feature set (V') and forward adjacency list (E').
 *   - Time: O(V' + E')
 *
 * Phase 2: Layered Topological Sort (Kahn's Algorithm Adaptation)
 *   - Groups features into layers where ALL features in a layer can run concurrently.
 *   - Layer N+1 starts only after all features in layer N complete.
 *   - Time: O(V' + E')
 *
 * Total Complexity: O(V' + E') -- never touches the full global graph.
 */
public class ExecutionPlanner {

    private final FeatureGraph featureGraph;
    private final ModelRegistry modelRegistry;

    public ExecutionPlanner(FeatureGraph featureGraph, ModelRegistry modelRegistry) {
        this.featureGraph = featureGraph;
        this.modelRegistry = modelRegistry;
    }

    /**
     * Build a layered execution plan for the given model IDs.
     *
     * @param modelIds List of model IDs to plan for
     * @return ExecutionPlan containing the minimal feature set and execution layers
     */
    public ExecutionPlan plan(List<String> modelIds) {
        // -- Phase 1: Sub-Graph Extraction --
        Set<String> targetFeatures = new LinkedHashSet<>();
        for (String modelId : modelIds) {
            targetFeatures.addAll(modelRegistry.getRequiredFeatures(modelId));
        }

        System.out.printf("[Planner] Phase 1 | Target features for %s: %s%n",
                modelIds, targetFeatures);

        Set<String> minimalRequiredSet = new LinkedHashSet<>();
        Map<String, List<String>> adjacencyList = new HashMap<>();  // forward edges
        Map<String, Integer> inDegree = new HashMap<>();

        // Initialize targets
        Queue<String> queue = new LinkedList<>();
        for (String f : targetFeatures) {
            if (!inDegree.containsKey(f)) {
                inDegree.put(f, 0);
                adjacencyList.put(f, new ArrayList<>());
                minimalRequiredSet.add(f);
            }
            queue.add(f);
        }

        // Reverse BFS -- discover all ancestors
        while (!queue.isEmpty()) {
            String current = queue.poll();
            String[] dependencies = featureGraph.getDependencies(current);

            // Each dependency adds +1 to this feature's in-degree
            inDegree.put(current, inDegree.get(current) + dependencies.length);

            for (String dep : dependencies) {
                if (!minimalRequiredSet.contains(dep)) {
                    minimalRequiredSet.add(dep);
                    inDegree.put(dep, 0);
                    adjacencyList.put(dep, new ArrayList<>());
                    queue.add(dep);
                }
                // Forward edge: dep -> current (dep unlocks current)
                adjacencyList.get(dep).add(current);
            }
        }

        System.out.printf("[Planner] Phase 1 | Pruned sub-graph -> %d nodes%n",
                minimalRequiredSet.size());

        // -- Phase 2: Layered Topological Sort --
        List<List<String>> executionLayers = new ArrayList<>();
        Map<String, Integer> workingInDegree = new HashMap<>(inDegree);

        // Seed: layer 0 = all root features (in_degree == 0)
        List<String> currentLayer = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : workingInDegree.entrySet()) {
            if (entry.getValue() == 0) {
                currentLayer.add(entry.getKey());
            }
        }

        if (currentLayer.isEmpty() && !minimalRequiredSet.isEmpty()) {
            throw new IllegalStateException("Circular dependency detected -- no root nodes found.");
        }

        int processedCount = 0;

        while (!currentLayer.isEmpty()) {
            executionLayers.add(new ArrayList<>(currentLayer));
            processedCount += currentLayer.size();
            List<String> nextLayer = new ArrayList<>();

            for (String feature : currentLayer) {
                for (String downstream : adjacencyList.getOrDefault(feature, Collections.emptyList())) {
                    int newDeg = workingInDegree.get(downstream) - 1;
                    workingInDegree.put(downstream, newDeg);
                    if (newDeg == 0) {
                        nextLayer.add(downstream);
                    }
                }
            }
            currentLayer = nextLayer;
        }

        if (processedCount != minimalRequiredSet.size()) {
            throw new IllegalStateException(String.format(
                    "Cycle detected in sub-graph. Processed %d of %d features.",
                    processedCount, minimalRequiredSet.size()));
        }

        System.out.printf("[Planner] Phase 2 | Execution layers: %s%n", executionLayers);

        return new ExecutionPlan(minimalRequiredSet, adjacencyList, inDegree, executionLayers);
    }

    /**
     * Immutable result of the planning phase.
     */
    public static class ExecutionPlan {
        private final Set<String> minimalRequiredSet;
        private final Map<String, List<String>> adjacencyList;
        private final Map<String, Integer> inDegree;
        private final List<List<String>> executionLayers;

        public ExecutionPlan(Set<String> minimalRequiredSet,
                             Map<String, List<String>> adjacencyList,
                             Map<String, Integer> inDegree,
                             List<List<String>> executionLayers) {
            this.minimalRequiredSet = minimalRequiredSet;
            this.adjacencyList = adjacencyList;
            this.inDegree = inDegree;
            this.executionLayers = executionLayers;
        }

        public Set<String> getMinimalRequiredSet()         { return minimalRequiredSet; }
        public Map<String, List<String>> getAdjacencyList() { return adjacencyList; }
        public Map<String, Integer> getInDegree()           { return inDegree; }
        public List<List<String>> getExecutionLayers()      { return executionLayers; }

        @Override
        public String toString() {
            return String.format("ExecutionPlan{nodes=%d, layers=%s}",
                    minimalRequiredSet.size(), executionLayers);
        }
    }
}
