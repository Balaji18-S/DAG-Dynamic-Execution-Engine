package com.engine;

import com.engine.core.FeatureNode;
import com.engine.execution.ExecutionEngine;
import com.engine.execution.InstrumentedExecutionEngine;
import com.engine.execution.ParallelExecutionEngine;
import com.engine.graph.FeatureGraph;
import com.engine.observability.ObservabilityConfig;
import com.engine.observability.ObservableFeatureExecutor;
import com.engine.registry.ModelRegistry;

import java.util.*;

/**
 * Main - Entry point demonstrating both execution engines:
 *
 *   1. ExecutionEngine          - Layer-by-layer parallel execution
 *   2. ParallelExecutionEngine  - CompletableFuture dependency-driven execution
 *
 * Both engines solve the same problem but with different concurrency models:
 *
 *   Layer-based:  Synchronization barrier between layers.
 *                 F1,F2 run in parallel -> barrier -> F3 runs -> barrier -> F4,F5
 *
 *   Future-based: Each feature fires the INSTANT its dependencies complete.
 *                 F3 starts as soon as F1 completes, even if F2 is still running.
 *                 This yields higher throughput on deep, unbalanced graphs.
 */
public class Main {

    // Shared graph reference -- reset between demos
    private static FeatureGraph currentGraph;

    public static void main(String[] args) {
        // ================================================================
        // 1. Build the Feature Graph (global registry)
        // ================================================================
        currentGraph = buildFeatureGraph();
        currentGraph.validate();
        System.out.println("[Setup] Feature graph validated: " + currentGraph);

        // ================================================================
        // 2. Build the Model Registry
        // ================================================================
        ModelRegistry registry = buildModelRegistry();
        System.out.println("[Setup] Model registry: " + registry);

        // ================================================================
        // 3. Request payload
        // ================================================================
        Map<String, Object> payload = new HashMap<>();
        payload.put("user_id", "user_42");
        payload.put("item_id", "item_007");

        List<String> allModels = List.of(
                "M1_similarity_ranker",
                "M2_collaborative_ranker",
                "M3_hybrid_ranker"
        );

        // ================================================================
        // 4. Run with LAYER-BASED engine
        // ================================================================
        System.out.println("\n" + "#".repeat(70));
        System.out.println("  ENGINE 1: Layer-by-Layer Execution (ExecutionEngine)");
        System.out.println("#".repeat(70));

        ExecutionEngine layerEngine = new ExecutionEngine(currentGraph, registry, 4);

        runDemo(layerEngine, null, null, "Demo 1: Single Model (M1)",
                List.of("M1_similarity_ranker"), payload);
        runDemo(layerEngine, null, null, "Demo 2: Multi-Model (M1 + M2)",
                List.of("M1_similarity_ranker", "M2_collaborative_ranker"), payload);
        runDemo(layerEngine, null, null, "Demo 3: Hybrid (M3)",
                List.of("M3_hybrid_ranker"), payload);
        runDemo(layerEngine, null, null, "Demo 4: All Models",
                allModels, payload);

        // ================================================================
        // 5. Run with PARALLEL (CompletableFuture) engine
        // ================================================================
        // Reset all node states for the next engine run
        currentGraph.resetAllNodes();

        System.out.println("\n" + "#".repeat(70));
        System.out.println("  ENGINE 2: CompletableFuture Parallel Execution");
        System.out.println("#".repeat(70));

        ParallelExecutionEngine parallelEngine = new ParallelExecutionEngine(currentGraph, registry, 4);

        runDemo(null, parallelEngine, null, "Demo 5: Single Model (M1)",
                List.of("M1_similarity_ranker"), payload);
        runDemo(null, parallelEngine, null, "Demo 6: Multi-Model (M1 + M2)",
                List.of("M1_similarity_ranker", "M2_collaborative_ranker"), payload);
        runDemo(null, parallelEngine, null, "Demo 7: Hybrid (M3)",
                List.of("M3_hybrid_ranker"), payload);
        runDemo(null, parallelEngine, null, "Demo 8: All Models",
                allModels, payload);

        // ================================================================
        // 6. Run with INSTRUMENTED engine
        // ================================================================
        // Reset all node states for the next engine run
        currentGraph.resetAllNodes();

        System.out.println("\n" + "#".repeat(70));
        System.out.println("  ENGINE 3: Instrumented Layer-by-Layer Execution");
        System.out.println("#".repeat(70));

        ObservabilityConfig obsConfig = new ObservabilityConfig();
        ObservableFeatureExecutor obsExecutor = new ObservableFeatureExecutor(obsConfig.registry(), obsConfig.tracer());
        InstrumentedExecutionEngine instrumentedEngine = new InstrumentedExecutionEngine(currentGraph, registry, 4, obsExecutor, obsConfig.registry());

        runDemo(null, null, instrumentedEngine, "Demo 9: Single Model (M1) [Instrumented]",
                List.of("M1_similarity_ranker"), payload);
        runDemo(null, null, instrumentedEngine, "Demo 10: Multi-Model (M1 + M2) [Instrumented]",
                List.of("M1_similarity_ranker", "M2_collaborative_ranker"), payload);
        runDemo(null, null, instrumentedEngine, "Demo 11: Hybrid (M3) [Instrumented]",
                List.of("M3_hybrid_ranker"), payload);
        runDemo(null, null, instrumentedEngine, "Demo 12: All Models [Instrumented]",
                allModels, payload);

        System.out.println("\n" + "=".repeat(70));
        System.out.println("  ALL DEMOS COMPLETED SUCCESSFULLY");
        System.out.println("=".repeat(70));
    }

    // ================================================================
    // Demo runner (works with either engine)
    // ================================================================

    private static void runDemo(ExecutionEngine layerEngine,
                                ParallelExecutionEngine parallelEngine,
                                InstrumentedExecutionEngine instrumentedEngine,
                                String label,
                                List<String> modelIds,
                                Map<String, Object> payload) {
        System.out.println("\n" + "-".repeat(60));
        System.out.println("  " + label);
        System.out.println("  Models: " + modelIds);
        System.out.println("-".repeat(60));

        // Reset all node states before each demo (clean slate)
        currentGraph.resetAllNodes();

        if (layerEngine != null) {
            Map<String, ExecutionEngine.ModelResult> results =
                    layerEngine.execute(modelIds, payload);
            for (ExecutionEngine.ModelResult mr : results.values()) {
                printModelResult(mr.getModelId(), mr.getStatus(),
                        mr.getFeatures(), mr.getError());
            }
        } else if (parallelEngine != null) {
            Map<String, ParallelExecutionEngine.ModelResult> results =
                    parallelEngine.execute(modelIds, payload);
            for (ParallelExecutionEngine.ModelResult mr : results.values()) {
                printModelResult(mr.getModelId(), mr.getStatus(),
                        mr.getFeatures(), mr.getError());
            }
        } else if (instrumentedEngine != null) {
            Map<String, ExecutionEngine.ModelResult> results =
                    instrumentedEngine.execute(modelIds, payload);
            for (ExecutionEngine.ModelResult mr : results.values()) {
                printModelResult(mr.getModelId(), mr.getStatus(),
                        mr.getFeatures(), mr.getError());
            }
        }
    }

    private static void printModelResult(String modelId, String status,
                                          Map<String, Object> features, String error) {
        String tag = status.equals("SUCCESS") ? "[PASS]" : "[FAIL]";
        System.out.printf("\n  %s  Model  : %s%n", tag, modelId);
        System.out.printf("         Status : %s%n", status);
        if (features != null && !features.isEmpty()) {
            for (Map.Entry<String, Object> e : features.entrySet()) {
                String val;
                if (e.getValue() instanceof double[]) {
                    val = Arrays.toString((double[]) e.getValue());
                } else {
                    val = String.valueOf(e.getValue());
                }
                System.out.printf("         Feature '%s': %s%n", e.getKey(), val);
            }
        }
        if (error != null) {
            System.out.printf("         Error  : %s%n", error);
        }
    }

    // ================================================================
    // Feature Graph Builder
    // ================================================================

    private static FeatureGraph buildFeatureGraph() {
        FeatureGraph graph = new FeatureGraph();

        // Root features (no dependencies)
        graph.register(new FeatureNode("raw_user_data", new String[]{}, ctx -> {
            String userId = (String) ctx.getOrDefault("user_id", "unknown");
            Map<String, Object> result = new HashMap<>();
            result.put("user_id", userId);
            result.put("age", 28);
            result.put("country", "IN");
            return result;
        }));

        graph.register(new FeatureNode("raw_item_data", new String[]{}, ctx -> {
            String itemId = (String) ctx.getOrDefault("item_id", "unknown");
            Map<String, Object> result = new HashMap<>();
            result.put("item_id", itemId);
            result.put("category", "electronics");
            result.put("price", 999);
            return result;
        }));

        graph.register(new FeatureNode("user_purchase_history", new String[]{}, ctx -> {
            return Arrays.asList("item_001", "item_042", "item_117");
        }));

        // Derived features
        graph.register(new FeatureNode("user_embedding",
                new String[]{"raw_user_data"}, ctx -> {
            Object raw = ctx.get("raw_user_data");
            double val = Math.abs(raw.hashCode() % 100) / 100.0;
            double[] embedding = new double[8];
            Arrays.fill(embedding, val);
            return embedding;
        }));

        graph.register(new FeatureNode("item_embedding",
                new String[]{"raw_item_data"}, ctx -> {
            Object raw = ctx.get("raw_item_data");
            double val = Math.abs(raw.hashCode() % 100) / 100.0;
            double[] embedding = new double[8];
            Arrays.fill(embedding, val);
            return embedding;
        }));

        graph.register(new FeatureNode("similarity_score",
                new String[]{"user_embedding", "item_embedding"}, ctx -> {
            double[] u = (double[]) ctx.get("user_embedding");
            double[] i = (double[]) ctx.get("item_embedding");
            double score = 0.0;
            for (int k = 0; k < u.length; k++) {
                score += u[k] * i[k];
            }
            return score;
        }));

        graph.register(new FeatureNode("collaborative_score",
                new String[]{"user_purchase_history"}, ctx -> {
            List<?> history = (List<?>) ctx.get("user_purchase_history");
            return history.size() * 0.15;
        }));

        return graph;
    }

    // ================================================================
    // Model Registry Builder
    // ================================================================

    private static ModelRegistry buildModelRegistry() {
        ModelRegistry registry = new ModelRegistry();
        registry.registerModel("M1_similarity_ranker", "similarity_score");
        registry.registerModel("M2_collaborative_ranker", "collaborative_score");
        registry.registerModel("M3_hybrid_ranker", "similarity_score", "collaborative_score");
        return registry;
    }
}
