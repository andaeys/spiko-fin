<#
.SYNOPSIS
    Pre-PR Auto-Review Gate (Stage A) for spiko-fin.
.DESCRIPTION
    Validates Git branch/rebase hygiene, scans the diff against origin/main for
    leaked secrets and fintech anti-patterns, and runs the full Gradle verification
    gate (Ktlint, Detekt, ArchUnit, Unit/Slice/Testcontainers tests, JaCoCo >= 90%, bootJar).
.EXAMPLE
    .\scripts\pre-pr-review.ps1
    .\scripts\pre-pr-review.ps1 -AllowDirty -SkipGradle -NoFetch
#>
param(
    [switch]$SkipGradle,
    [switch]$AllowDirty,
    [switch]$NoFetch,
    [string]$BaseRef = "origin/main",
    [string]$JavaHome = ""
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
Push-Location $repoRoot

$failures = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]

function Write-Section([string]$Title) {
    Write-Host ""
    Write-Host "=== $Title ===" -ForegroundColor Cyan
}

function Add-Failure([string]$Message) {
    Write-Host "[FAIL] $Message" -ForegroundColor Red
    $failures.Add($Message)
}

function Add-Warning([string]$Message) {
    Write-Host "[WARN] $Message" -ForegroundColor Yellow
    $warnings.Add($Message)
}

function Write-Pass([string]$Message) {
    Write-Host "[PASS] $Message" -ForegroundColor Green
}

function Invoke-Git([string[]]$GitArgs) {
    $prevPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & git @GitArgs 2>&1
        $exitCode = $LASTEXITCODE
        $stdoutLines = @($output | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] })
        return [pscustomobject]@{
            ExitCode = $exitCode
            Stdout   = $stdoutLines
            AllLines = @($output | ForEach-Object { $_.ToString() })
        }
    } finally {
        $ErrorActionPreference = $prevPreference
    }
}

function Test-IsJava21([string]$CandidateHome) {
    if (-not $CandidateHome) { return $false }
    $javaExe = Join-Path $CandidateHome "bin\java.exe"
    if (-not (Test-Path $javaExe)) { return $false }
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $firstLine = & $javaExe -version 2>&1 | Select-Object -First 1
        if ($null -eq $firstLine) { return $false }
        return ($firstLine.ToString() -match '"21\.')
    } finally {
        $ErrorActionPreference = $prevPref
    }
}

try {
    Write-Host "spiko-fin Pre-PR Auto-Review Gate (Stage A)" -ForegroundColor Magenta

    # 1. Git Branch & Working Tree Hygiene
    Write-Section "1. Git Branch & Rebase Hygiene"

    $branchResult = Invoke-Git @("rev-parse", "--abbrev-ref", "HEAD")
    $branch = ($branchResult.Stdout -join "").Trim()
    if ($branchResult.ExitCode -ne 0 -or $branch -eq "main" -or $branch -eq "HEAD" -or -not $branch) {
        Add-Failure "Refusing to run Pre-PR check on '$branch'. Switch to a feature worktree branch."
    } else {
        Write-Pass "Active branch: $branch"
    }

    $porcelain = (Invoke-Git @("status", "--porcelain")).Stdout
    if ($porcelain.Count -gt 0) {
        if ($AllowDirty) {
            Add-Warning "Working tree has uncommitted changes (-AllowDirty specified)."
        } else {
            Add-Failure "Working tree is not clean. Commit or stash changes before shipping PR (or pass -AllowDirty for dry run)."
        }
    } else {
        Write-Pass "Working tree is clean."
    }

    if (-not $NoFetch -and $BaseRef -like "origin/*") {
        $remoteBranch = $BaseRef.Substring("origin/".Length)
        $fetchRes = Invoke-Git @("fetch", "origin", $remoteBranch)
        if ($fetchRes.ExitCode -ne 0) {
            Add-Warning "Could not fetch '$BaseRef' from origin (offline?). Comparing against local ref."
        } else {
            Write-Pass "Fetched latest $BaseRef from origin."
        }
    }

    $baseExists = (Invoke-Git @("rev-parse", "--verify", $BaseRef)).ExitCode -eq 0
    if (-not $baseExists) {
        Add-Failure "Base ref '$BaseRef' not found. Cannot verify rebase status or branch diff."
    } else {
        $revListRes = Invoke-Git @("rev-list", "--count", "HEAD..$BaseRef")
        $behindCount = 0
        $rawCount = ($revListRes.Stdout -join "").Trim()
        if ($revListRes.ExitCode -ne 0 -or -not [int]::TryParse($rawCount, [ref]$behindCount)) {
            Add-Failure "Failed to compute commit distance against '$BaseRef'."
        } elseif ($behindCount -gt 0) {
            Add-Failure "Branch '$branch' is $behindCount commit(s) behind $BaseRef. Run 'git rebase $BaseRef' before shipping PR."
        } else {
            Write-Pass "Branch is up to date with $BaseRef."
        }
    }

    # 2. Whitespace & Conflict Markers
    Write-Section "2. Diff Hygiene (Whitespace & Conflict Markers)"
    if ($baseExists) {
        $diffCheck = Invoke-Git @("diff", "--check", "$BaseRef...HEAD")
        if ($diffCheck.ExitCode -ne 0 -or $diffCheck.Stdout.Count -gt 0) {
            Add-Failure "git diff --check ($BaseRef...HEAD) reported issues:`n$($diffCheck.Stdout -join "`n")"
        } else {
            Write-Pass "git diff --check ($BaseRef...HEAD) clean."
        }
    }

    $workingDiffCheck = Invoke-Git @("diff", "--check")
    $stagedDiffCheck = Invoke-Git @("diff", "--cached", "--check")
    if ($workingDiffCheck.ExitCode -ne 0 -or $workingDiffCheck.Stdout.Count -gt 0 -or
        $stagedDiffCheck.ExitCode -ne 0 -or $stagedDiffCheck.Stdout.Count -gt 0) {
        Add-Failure "Working tree or staged index has whitespace/conflict issues."
    } else {
        Write-Pass "Working tree and staged index whitespace/conflict check clean."
    }

    # 3. Secret & Sensitive File Scan
    Write-Section "3. Secret & Sensitive File Scan"
    if ($baseExists) {
        $changedFilesRes = Invoke-Git @("diff", "--name-only", "$BaseRef...HEAD")
        if ($changedFilesRes.ExitCode -ne 0) {
            Add-Failure "Failed to list changed files against $BaseRef."
        } else {
            $forbiddenFiles = @(
                $changedFilesRes.Stdout |
                Where-Object {
                    $_ -match '(^|/)\.env($|\.)|\.(pem|key|p12|pfx|jks|keystore)$|(^|/)id_(rsa|ed25519)$' -and
                    $_ -notmatch '(^|/)\.env\.(example|sample|template)$'
                }
            )
            if ($forbiddenFiles.Count -gt 0) {
                Add-Failure "Forbidden sensitive file(s) in branch diff: $($forbiddenFiles -join ', ')"
            } else {
                Write-Pass "No forbidden secret/key files in branch diff."
            }
        }

        $fullDiffRes = Invoke-Git @("diff", "-U0", "$BaseRef...HEAD")
        if ($fullDiffRes.ExitCode -ne 0) {
            Add-Failure "Failed to read branch diff for secret scanning."
        } else {
            $secretDiff = @(
                $fullDiffRes.Stdout |
                Where-Object { $_ -cmatch '^\+[^+].*-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----' }
            )
            if ($secretDiff.Count -gt 0) {
                Add-Failure "Private key material detected in branch diff!"
            } else {
                Write-Pass "No private key headers detected in diff."
            }
        }
    }

    # 4. Fintech Anti-Pattern Diff Guard (src/main Kotlin)
    Write-Section "4. Fintech Anti-Pattern Diff Guard (src/main)"
    if ($baseExists) {
        $mainKotlinRes = Invoke-Git @("diff", "-U0", "$BaseRef...HEAD", "--", ":(glob)src/main/**/*.kt")
        if ($mainKotlinRes.ExitCode -ne 0) {
            Add-Failure "Failed to inspect src/main Kotlin diff."
        } else {
            $addedMainCodeLines = @(
                $mainKotlinRes.Stdout |
                Where-Object { $_ -cmatch '^\+[^+]' -and $_ -notmatch '^\+\s*(//|/\*|\*)' }
            )

            $strayDebug = @($addedMainCodeLines | Where-Object { $_ -cmatch '\b(println|TODO)\s*\(' })
            if ($strayDebug.Count -gt 0) {
                Add-Failure "Stray println() or TODO() found in added src/main Kotlin lines."
            } else {
                Write-Pass "No stray println() or TODO() in added src/main Kotlin lines."
            }

            $txSingleLineMissing = @(
                $addedMainCodeLines |
                Where-Object {
                    $_ -cmatch '@Transactional\b' -and
                    $_ -notmatch '@Transactional\s*\(\s*$' -and
                    $_ -notmatch 'readOnly\s*=\s*true' -and
                    $_ -notmatch 'rollbackFor\s*=\s*\[Throwable::class\]'
                }
            )
            if ($txSingleLineMissing.Count -gt 0) {
                Add-Warning "Found @Transactional without 'readOnly = true' or 'rollbackFor = [Throwable::class]' — verify write transaction rollback semantics."
            } else {
                Write-Pass "Added single-line @Transactional annotations declare readOnly=true or rollbackFor=[Throwable::class]."
            }
        }

        $domainOrDtoRes = Invoke-Git @(
            "diff", "-U0", "$BaseRef...HEAD", "--",
            ":(glob)src/main/**/domain/**/*.kt",
            ":(glob)src/main/**/*Dto*.kt"
        )
        if ($domainOrDtoRes.ExitCode -ne 0) {
            Add-Failure "Failed to inspect domain/DTO Kotlin diff."
        } else {
            $addedDomainDtoCode = @(
                $domainOrDtoRes.Stdout |
                Where-Object { $_ -cmatch '^\+[^+]' -and $_ -notmatch '^\+\s*(//|/\*|\*)' }
            )
            $floatingMoney = @($addedDomainDtoCode | Where-Object { $_ -cmatch ':\s*(Double|Float)\b' })
            if ($floatingMoney.Count -gt 0) {
                Add-Warning "Floating-point type (Double/Float) found in domain/DTO diff — verify it is NOT used for money, price, fee, or units."
            } else {
                Write-Pass "No Double/Float types detected in added domain/DTO lines."
            }
        }
    }

    # 5. Full Gradle Quality Gate (Tier 2)
    Write-Section "5. Full Gradle Quality Gate (Tier 2)"
    if ($SkipGradle) {
        Add-Warning "Gradle verification skipped (-SkipGradle specified)."
    } else {
        $resolvedJavaHome = ""
        if ($JavaHome) {
            if (Test-Path (Join-Path $JavaHome "bin\java.exe")) {
                $resolvedJavaHome = $JavaHome
            } else {
                Add-Failure "Specified -JavaHome '$JavaHome' does not contain bin\java.exe."
            }
        } elseif (Test-IsJava21 $env:JAVA_HOME) {
            $resolvedJavaHome = $env:JAVA_HOME
        } else {
            $jdkSearchRoots = @(
                "$env:USERPROFILE\.jdks",
                "C:\Program Files\Eclipse Adoptium",
                "C:\Program Files\Java",
                "C:\Program Files\Microsoft",
                "C:\Program Files\Zulu",
                "C:\Program Files\Amazon Corretto"
            )
            foreach ($root in $jdkSearchRoots) {
                if (-not (Test-Path $root)) { continue }
                $candidates = Get-ChildItem -Path $root -Directory -ErrorAction SilentlyContinue |
                    Sort-Object Name -Descending
                foreach ($candidate in $candidates) {
                    if (Test-IsJava21 $candidate.FullName) {
                        $resolvedJavaHome = $candidate.FullName
                        break
                    }
                }
                if ($resolvedJavaHome) { break }
            }
        }

        if ($resolvedJavaHome) {
            $env:JAVA_HOME = $resolvedJavaHome
            $env:PATH = "$(Join-Path $resolvedJavaHome 'bin');$env:PATH"
            Write-Pass "Using JDK 21: $resolvedJavaHome"
        } elseif (-not $JavaHome) {
            Add-Warning "Could not auto-detect JDK 21; falling back to existing JAVA_HOME='$env:JAVA_HOME'."
        }

        if ($failures.Count -eq 0) {
            Write-Host "Running: .\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar" -ForegroundColor Gray
            $prevPreference = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            try {
                & .\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar
                $gradleExit = $LASTEXITCODE
            } finally {
                $ErrorActionPreference = $prevPreference
            }
            if ($gradleExit -ne 0) {
                Add-Failure "Gradle verification gate failed with exit code $gradleExit."
            } else {
                Write-Pass "Gradle full gate passed (Ktlint, Detekt, ArchUnit, Tests, JaCoCo >= 90%, bootJar)."
            }
        }
    }

    # Summary
    Write-Section "Pre-PR Auto-Review Summary"
    if ($warnings.Count -gt 0) {
        Write-Host "Warnings ($($warnings.Count)):" -ForegroundColor Yellow
        foreach ($w in $warnings) { Write-Host "  - $w" -ForegroundColor Yellow }
    }

    if ($failures.Count -gt 0) {
        Write-Host "FAILED with $($failures.Count) blocking issue(s):" -ForegroundColor Red
        foreach ($f in $failures) { Write-Host "  - $f" -ForegroundColor Red }
        exit 1
    }

    Write-Host "ALL STAGE A CHECKS PASSED!" -ForegroundColor Green
    Write-Host "Next Steps:" -ForegroundColor Cyan
    Write-Host "  1. Run Stage B: Independent AI Diff Review over 'git diff $BaseRef...HEAD'"
    Write-Host "  2. Push branch: git push -u origin $branch"
    Write-Host "  3. Open GitHub PR -> wait for CI / verify -> Human approves & merges on GitHub"
    exit 0
} finally {
    Pop-Location
}
