package com.engine.registry;

import java.util.*;

/**
 * ModelRegistry - Maps model IDs to the top-level features they require.
 *
 * Each model declares which features it needs for inference.
 * Multiple models may share features -- the planner handles deduplication.
 */
public class ModelRegistry {

    private final Map<String, List<String>> modelFeatures = new LinkedHashMap<>();

    /**
     * Register a model with its required top-level feature names.
     */
    public void registerModel(String modelId, String... featureNames) {
        if (modelFeatures.containsKey(modelId)) {
            throw new IllegalArgumentException("Duplicate model registration: " + modelId);
        }
        modelFeatures.put(modelId, Arrays.asList(featureNames));
    }

    /**
     * Get the required feature names for a model.
     */
    public List<String> getRequiredFeatures(String modelId) {
        List<String> features = modelFeatures.get(modelId);
        if (features == null) {
            throw new NoSuchElementException("Model not found: " + modelId);
        }
        return Collections.unmodifiableList(features);
    }

    /**
     * Check if a model is registered.
     */
    public boolean hasModel(String modelId) {
        return modelFeatures.containsKey(modelId);
    }

    /**
     * Get all registered model IDs.
     */
    public Set<String> getAllModelIds() {
        return Collections.unmodifiableSet(modelFeatures.keySet());
    }

    @Override
    public String toString() {
        return String.format("ModelRegistry{models=%d, ids=%s}",
                modelFeatures.size(), modelFeatures.keySet());
    }
}
