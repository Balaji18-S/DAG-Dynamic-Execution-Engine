---
description: Start and Manage the DAG Feature Execution System
---
# DAG Feature Execution System Workflow

This workflow provides automated steps to run, test, and interact with all components of the High-Performance DAG Feature Execution System.

## Step 1: Start the Interactive Web Dashboard & Python Engine
This step will launch both the Python Flask Backend API (port 8000) and the React Interface (port 5173), and then automatically load them in your web browser.

// turbo-all
```powershell
Write-Host "Starting the DAG Dashboard script..." -ForegroundColor Cyan
.\run.ps1
```

## Step 2: Compile and Build the Java Execution Engine
The Java engine runs as a standalone parallel pipeline with OpenTelemetry built-in. This step compiles the system using the internal Maven Wrapper.

// turbo-all
```powershell
cd java-engine
$env:JAVA_HOME = "C:\Program Files\Java\jdk-24"
.\mvnw clean package
```

## Step 3: Run the Java Execution Engine Demo
Once compiled, this step will execute all three benchmark engines (Layer-By-Layer, CompletableFuture, and Instrumented) using the generated target JAR.

// turbo-all
```powershell
cd java-engine
$env:JAVA_HOME = "C:\Program Files\Java\jdk-24"
java -jar target\feature-execution-engine-1.0.0.jar
```

## Step 4: Run the Python Command-Line Benchmarks
If you do not need the UI and just want to run the core Python Orchestrator against the DAG components, you can run the primary script.

// turbo-all
```powershell
python main.py
```
