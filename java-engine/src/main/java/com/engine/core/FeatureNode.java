package com.engine.core;

import java.util.Map;
import java.util.function.Function;

/**
 * FeatureNode - Represents a single computational unit in the DAG.
 *
 * Each feature has:
 *   - A unique name (identifier)
 *   - A list of dependency feature names
 *   - A compute() method that takes resolved dependency results and produces output
 *   - A mutable state tracking its lifecycle (PENDING -> RUNNING -> COMPLETED | FAILED)
 *
 * Thread Safety:
 *   - State fields are volatile for visibility across threads.
 *   - The compute() method is synchronized to prevent duplicate concurrent execution.
 *   - reset() must be called between separate execution runs on the same node.
 */
public class FeatureNode {

    public enum State {
        PENDING, RUNNING, COMPLETED, FAILED, CANCELLED
    }

    private final String name;
    private final String[] dependencies;
    private final Function<Map<String, Object>, Object> computeFunc;
    private volatile State state;
    private volatile Object result;
    private volatile String error;

    public FeatureNode(String name,
                       String[] dependencies,
                       Function<Map<String, Object>, Object> computeFunc) {
        this.name = name;
        this.dependencies = dependencies != null ? dependencies : new String[0];
        this.computeFunc = computeFunc;
        this.state = State.PENDING;
        this.result = null;
        this.error = null;
    }

    /**
     * Execute the compute function with the provided context of resolved dependencies.
     *
     * Synchronized to prevent concurrent duplicate execution. If the feature
     * was already computed, the cached result is returned immediately.
     */
    public synchronized Object compute(Map<String, Object> resolvedDeps) {
        // If already completed, return the cached result (compute-once guarantee)
        if (this.state == State.COMPLETED && this.result != null) {
            return this.result;
        }

        this.state = State.RUNNING;
        try {
            this.result = computeFunc.apply(resolvedDeps);
            this.state = State.COMPLETED;
            return this.result;
        } catch (Exception e) {
            this.state = State.FAILED;
            this.error = e.getMessage();
            throw e;
        }
    }

    /**
     * Reset this node to PENDING state for a fresh execution run.
     * Must be called between separate execution rounds on the same graph.
     */
    public synchronized void reset() {
        this.state = State.PENDING;
        this.result = null;
        this.error = null;
    }

    // ---- Getters ----

    public String getName()           { return name; }
    public String[] getDependencies() { return dependencies; }
    public State getState()           { return state; }
    public Object getResult()         { return result; }
    public String getError()          { return error; }

    public void setState(State state) { this.state = state; }

    public boolean isRoot() {
        return dependencies.length == 0;
    }

    @Override
    public String toString() {
        return String.format("FeatureNode{name='%s', state=%s, deps=%d}",
                name, state, dependencies.length);
    }
}
