param(
    [ValidateRange(0, 65535)]
    [int] $Port = 0
)

$ErrorActionPreference = 'Stop'
$workflowClock = [System.Diagnostics.Stopwatch]::StartNew()
$javaProcess = $null
$httpClient = $null
$workflowFailure = $null
$cleanupFailure = $null
$maximumSeconds = 180

function Test-TcpPortAvailable {
    param([Parameter(Mandatory)][int] $CandidatePort)

    $listener = $null
    try {
        $listener = [System.Net.Sockets.TcpListener]::new(
            [System.Net.IPAddress]::Any,
            $CandidatePort
        )
        $listener.Start()
        return $true
    }
    catch {
        return $false
    }
    finally {
        if ($null -ne $listener) {
            $listener.Stop()
        }
    }
}

try {
    $projectRoot = Split-Path -Parent $PSScriptRoot
    $maven = Get-Command mvn -ErrorAction Stop
    $java = Get-Command java -ErrorAction Stop

    $mavenRepository = Join-Path $projectRoot '.m2-repository'
    Write-Host 'Building from a clean state and running the Maven test suite: mvn clean package'
    Push-Location $projectRoot
    try {
        & mvn "-Dmaven.repo.local=$mavenRepository" clean package
        if ($LASTEXITCODE -ne 0) {
            throw "Maven clean package failed with exit code $LASTEXITCODE."
        }
    }
    finally {
        Pop-Location
    }

    if ($workflowClock.Elapsed.TotalSeconds -gt $maximumSeconds) {
        throw "The workflow exceeded the $maximumSeconds-second limit during the Maven build."
    }

    $jarCandidates = @(
        Get-ChildItem -LiteralPath (Join-Path $projectRoot 'target') -Filter 'bond-pricing-engine-*.jar' -File |
            Where-Object { $_.Name -notlike '*-original.jar' }
    )
    if ($jarCandidates.Count -ne 1) {
        throw "Expected one packaged application JAR, found $($jarCandidates.Count)."
    }
    $applicationJar = $jarCandidates[0].FullName

    $applicationPort = 0
    if ($Port -ne 0) {
        if (Test-TcpPortAvailable -CandidatePort $Port) {
            $applicationPort = $Port
        }
        else {
            Write-Host "Port $Port is occupied; using an OS-assigned port instead. No other process will be stopped."
        }
    }

    $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $java.Source
    $startInfo.WorkingDirectory = $projectRoot
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $quotedJarPath = '"' + $applicationJar.Replace('"', '\"') + '"'
    $startInfo.Arguments = "-jar $quotedJarPath --server.port=$applicationPort"

    $javaProcess = [System.Diagnostics.Process]::new()
    $javaProcess.StartInfo = $startInfo
    if (-not $javaProcess.Start()) {
        throw 'Could not start the packaged Spring Boot application.'
    }

    $stdoutTask = $javaProcess.StandardOutput.ReadLineAsync()
    $stderrTask = $javaProcess.StandardError.ReadLineAsync()
    $assignedPort = $null
    while ($null -eq $assignedPort) {
        if ($null -ne $stdoutTask -and $stdoutTask.Wait(100)) {
            $line = $stdoutTask.GetAwaiter().GetResult()
            if ($null -ne $line) {
                Write-Host $line
                if ($line -match 'Tomcat started on port\s+(\d+)') {
                    $assignedPort = [int] $Matches[1]
                }
                $stdoutTask = $javaProcess.StandardOutput.ReadLineAsync()
            }
            else {
                $stdoutTask = $null
            }
        }

        if ($null -ne $stderrTask -and $stderrTask.Wait(1)) {
            $line = $stderrTask.GetAwaiter().GetResult()
            if ($null -ne $line) {
                Write-Host $line
                $stderrTask = $javaProcess.StandardError.ReadLineAsync()
            }
            else {
                $stderrTask = $null
            }
        }

        if ($javaProcess.HasExited) {
            throw "The application exited before Tomcat started (exit code $($javaProcess.ExitCode))."
        }
        if ($workflowClock.Elapsed.TotalSeconds -gt $maximumSeconds) {
            throw "The workflow exceeded the $maximumSeconds-second limit while starting the application."
        }
    }

    Write-Host "Application is listening on port $assignedPort."
    $samplePath = Join-Path $projectRoot 'tests/sample_request.json'
    $sampleJson = [System.IO.File]::ReadAllText($samplePath)
    $requestUri = "http://127.0.0.1:$assignedPort/api/v1/bonds/price?yield=0.06"
    Add-Type -AssemblyName System.Net.Http
    $httpClient = [System.Net.Http.HttpClient]::new()
    $remainingSeconds = [Math]::Max(1, $maximumSeconds - [int] $workflowClock.Elapsed.TotalSeconds)
    $httpClient.Timeout = [TimeSpan]::FromSeconds($remainingSeconds)
    $content = [System.Net.Http.StringContent]::new(
        $sampleJson,
        [System.Text.Encoding]::UTF8,
        'application/json'
    )
    try {
        $response = $httpClient.PostAsync($requestUri, $content).GetAwaiter().GetResult()
        $responseBody = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        if (-not $response.IsSuccessStatusCode) {
            throw "Sample request failed with HTTP $([int] $response.StatusCode): $responseBody"
        }

        $numericJsonPattern = '^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?$'
        $price = 0.0
        $isNumericJson = $responseBody.Trim() -match $numericJsonPattern
        $parsedPrice = $isNumericJson -and [double]::TryParse(
            $responseBody.Trim(),
            [System.Globalization.NumberStyles]::Float,
            [System.Globalization.CultureInfo]::InvariantCulture,
            [ref] $price
        )
        if (-not $parsedPrice -or [double]::IsNaN($price) -or [double]::IsInfinity($price) -or $price -le 0) {
            throw "Expected a finite positive JSON numeric price, received: $responseBody"
        }

        Write-Host "Sample request: POST $requestUri"
        Write-Host "Sample response: HTTP $([int] $response.StatusCode) $responseBody"
    }
    finally {
        if ($null -ne $response) { $response.Dispose() }
        $content.Dispose()
    }
}
catch {
    $workflowFailure = $_
}
finally {
    if ($null -ne $javaProcess) {
        try {
            if (-not $javaProcess.HasExited) {
                $javaProcess.Kill()
                $javaProcess.WaitForExit()
            }
        }
        catch {
            $cleanupFailure = $_
        }
        finally {
            $javaProcess.Dispose()
        }
    }
    if ($null -ne $httpClient) {
        $httpClient.Dispose()
    }
    $workflowClock.Stop()
}

$elapsed = [Math]::Round($workflowClock.Elapsed.TotalSeconds, 2)
Write-Host "Total workflow elapsed: $elapsed seconds."

if ($null -ne $cleanupFailure) {
    throw "Could not cleanly stop the application process started by this script: $($cleanupFailure.Exception.Message)"
}
if ($workflowClock.Elapsed.TotalSeconds -gt $maximumSeconds) {
    throw "The complete workflow took $elapsed seconds, exceeding the $maximumSeconds-second limit."
}
if ($null -ne $workflowFailure) {
    throw $workflowFailure
}

Write-Host 'Workflow completed successfully within 180 seconds.'
