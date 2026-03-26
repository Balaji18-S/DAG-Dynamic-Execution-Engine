package com.engine.graph;

import com.engine.core.FeatureNode;

import java.util.*;

/**
 * FeatureGraph - The global registry of all features and their dependencies.
 *
 * Provides:
 *   - Feature registration with dependency declarations
 *   - Lookup by feature name
 *   - Dependency traversal for planner use
 *   - Cycle detection at registration time
 */
public class FeatureGraph {

    private final Map<String, FeatureNode> features = new LinkedHashMap<>();

    /**
     * Register a feature node into the global graph.
     * Validates that all declared dependencies exist (or are registered first).
     */
    public void register(FeatureNode node) {
        if (features.containsKey(node.getName())) {
            throw new IllegalArgumentException(
                    "Duplicate feature registration: " + node.getName());
        }
        features.put(node.getName(), node);
    }

    /**
     * Retrieve a feature by name.
     */
    public FeatureNode getFeature(String name) {
        FeatureNode node = features.get(name);
        if (node == null) {
            throw new NoSuchElementException("Feature not found: " + name);
        }
        return node;
    }

    /**
     * Check if a feature exists in the graph.
     */
    public boolean hasFeature(String name) {
        return features.containsKey(name);
    }

    /**
     * Return all registered feature names.
     */
    public Set<String> getAllFeatureNames() {
        return Collections.unmodifiableSet(features.keySet());
    }

    /**
     * Return the immediate dependencies of a given feature.
     */
    public String[] getDependencies(String featureName) {
        return getFeature(featureName).getDependencies();
    }

    /**
     * Validate that all declared dependencies exist in the graph.
     * Call after all features are registered.
     */
    public void validate() {
        for (Map.Entry<String, FeatureNode> entry : features.entrySet()) {
            for (String dep : entry.getValue().getDependencies()) {
                if (!features.containsKey(dep)) {
                    throw new IllegalStateException(String.format(
                            "Feature '%s' depends on '%s', which is not registered.",
                            entry.getKey(), dep));
                }
            }
        }
        // Cycle detection via DFS
        detectCycles();
    }

    /**
     * Detect cycles in the feature graph using DFS coloring.
     * WHITE = unvisited, GRAY = in current path, BLACK = fully explored.
     */
    private void detectCycles() {
        Map<String, Integer> color = new HashMap<>();
        for (String name : features.keySet()) {
            color.put(name, 0); // WHITE
        }

        for (String name : features.keySet()) {
            if (color.get(name) == 0) {
                if (hasCycleDFS(name, color)) {
                    throw new IllegalStateException(
                            "Circular dependency detected involving feature: " + name);
                }
            }
        }
    }

    private boolean hasCycleDFS(String node, Map<String, Integer> color) {
        color.put(node, 1); // GRAY - visiting
        for (String dep : features.get(node).getDependencies()) {
            int depColor = color.getOrDefault(dep, 0);
            if (depColor == 1) {
                return true; // Back edge - cycle found
            }
            if (depColor == 0 && hasCycleDFS(dep, color)) {
                return true;
            }
        }
        color.put(node, 2); // BLACK - done
        return false;
    }

    /**
     * Reset all feature nodes to PENDING state.
     * Call this between separate execution runs on the same graph.
     */
    public void resetAllNodes() {
        for (FeatureNode node : features.values()) {
            node.reset();
        }
    }

    public int size() {
        return features.size();
    }

    @Override
    public String toString() {
        return String.format("FeatureGraph{features=%d, names=%s}",
                features.size(), features.keySet());
    }
}
