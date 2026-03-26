# =============================================================
#  run.ps1 - Start the entire DAG Execution Dashboard in one go
#  Usage:  .\run.ps1
# =============================================================

$projectRoot = $PSScriptRoot

Write-Host ""
Write-Host "  DAG Execution Dashboard" -ForegroundColor Cyan
Write-Host "  ========================" -ForegroundColor Cyan
Write-Host ""

# 1. Flask backend
Write-Host "  [1/2] Starting Flask backend  (port 8000)..." -ForegroundColor Yellow
Start-Process powershell -ArgumentList @("-NoExit", "-Command", "cd '$projectRoot'; python dashboard_server.py")

Start-Sleep -Seconds 2

# 2. React / Vite dev server
Write-Host "  [2/2] Starting React dashboard (port 5173)..." -ForegroundColor Yellow
$dashboardPath = Join-Path $projectRoot "dashboard"
Start-Process powershell -ArgumentList @("-NoExit", "-Command", "cd '$dashboardPath'; npm run dev")

Start-Sleep -Seconds 3

# 3. Open browser
Write-Host ""
Write-Host "  Opening dashboard in browser..." -ForegroundColor Green
Start-Process "http://localhost:5173"

Write-Host ""
Write-Host "  All services started!" -ForegroundColor Green
Write-Host ""
Write-Host "    Dashboard  ->  http://localhost:5173" -ForegroundColor White
Write-Host "    API        ->  http://localhost:8000" -ForegroundColor White
Write-Host "    Metrics    ->  http://localhost:8000/api/metrics" -ForegroundColor White
Write-Host "    Spans      ->  http://localhost:8000/api/spans" -ForegroundColor White
Write-Host ""
Write-Host "  Close the two terminal windows to stop the servers." -ForegroundColor DarkGray
Write-Host ""
