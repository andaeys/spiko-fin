<#
.SYNOPSIS
    Pre-PR Auto-Review Gate (Stage A) for spiko-fin.
.DESCRIPTION
    Validates Git branch/rebase hygiene, scans the diff against origin/main for
    leaked secrets and fintech anti-patterns, and runs the full Gradle verification
    gate (Ktlint, Detekt, ArchUnit, Unit/Slice/Testcontainers tests, JaCoCo >= 90%, bootJar).
.EXAMPLE
    .\scripts\pre-pr-review.ps1
    .\scripts\pre-pr-review.ps1 -AllowDirty -SkipGradle
#>
param(
    [switch]$SkipGradle,
    [switch]$AllowDirty,
    [string]$BaseRef = "origin/main",
    [string]$JavaHome = ""
)

$ErrorActionPreference = "Stop"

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

Write-Host "spiko-fin Pre-PR Auto-Review Gate (Stage A)" -ForegroundColor Magenta

# 1. Git Branch & Working Tree Hygiene
Write-Section "1. Git Branch & Rebase Hygiene"

$branch = ((Invoke-Git @("rev-parse", "--abbrev-ref", "HEAD")).Stdout -join "").Trim()
if ($branch -eq "main" -or $branch -eq "HEAD") {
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

$baseExists = (Invoke-Git @("rev-parse", "--verify", $BaseRef)).ExitCode -eq 0
if (-not $baseExists) {
    Add-Warning "Base ref '$BaseRef' not found locally. Skipping rebase/diff-range checks."
} else {
    $behindCount = [int](((Invoke-Git @("rev-list", "--count", "HEAD..$BaseRef")).Stdout -join "").Trim())
    if ($behindCount -gt 0) {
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
        Add-Failure "git diff --check reported issues:`n$($diffCheck.Stdout -join "`n")"
    } else {
        Write-Pass "git diff --check ($BaseRef...HEAD) clean."
    }
}
$workingDiffCheck = Invoke-Git @("diff", "--check")
if ($workingDiffCheck.ExitCode -ne 0 -or $workingDiffCheck.Stdout.Count -gt 0) {
    Add-Failure "Unstaged working tree has whitespace/conflict issues:`n$($workingDiffCheck.Stdout -join "`n")"
} else {
    Write-Pass "Working tree whitespace/conflict check clean."
}

# 3. Secret & Sensitive File Scan
Write-Section "3. Secret & Sensitive File Scan"
if ($baseExists) {
    $changedFiles = (Invoke-Git @("diff", "--name-only", "$BaseRef...HEAD")).Stdout
    $forbiddenFiles = @($changedFiles | Where-Object { $_ -match '(^|/)\.env($|\.)|\.(pem|key)$' })
    if ($forbiddenFiles.Count -gt 0) {
        Add-Failure "Forbidden sensitive file(s) in branch diff: $($forbiddenFiles -join ', ')"
    } else {
        Write-Pass "No forbidden .env / .pem / .key files in branch diff."
    }

    $secretDiff = @(
        (Invoke-Git @("diff", "-U0", "$BaseRef...HEAD", "--", ".", ":!scripts/pre-pr-review.ps1", ":!.github/workflows/ci.yml")).Stdout |
        Where-Object { $_ -match '^\+.*BEGIN [A-Z0-9 ]*PRIVATE KEY' }
    )
    if ($secretDiff.Count -gt 0) {
        Add-Failure "Private key material detected in branch diff!"
    } else {
        Write-Pass "No private key headers detected in diff."
    }
}

# 4. Fintech Anti-Pattern Diff Guard (src/main Kotlin)
Write-Section "4. Fintech Anti-Pattern Diff Guard (src/main)"
if ($baseExists) {
    $addedMainKotlin = @(
        (Invoke-Git @("diff", "-U0", "$BaseRef...HEAD", "--", "src/main/*.kt", "src/main/**/*.kt")).Stdout |
        Where-Object { $_ -match '^\+[^+]' }
    )

    $strayDebug = @($addedMainKotlin | Where-Object { $_ -match '\b(println|TODO)\s*\(' })
    if ($strayDebug.Count -gt 0) {
        Add-Failure "Stray println() or TODO() found in added src/main Kotlin lines."
    } else {
        Write-Pass "No stray println() or TODO() in added src/main Kotlin lines."
    }

    $addedDomainOrDto = @(
        (Invoke-Git @("diff", "-U0", "$BaseRef...HEAD", "--", "src/main/**/domain/**/*.kt", "src/main/**/*Dto*.kt")).Stdout |
        Where-Object { $_ -match '^\+[^+]' }
    )
    $floatingMoney = @($addedDomainOrDto | Where-Object { $_ -match ':\s*(Double|Float)\b' })
    if ($floatingMoney.Count -gt 0) {
        Add-Warning "Floating-point type (Double/Float) found in domain/DTO diff — verify it is NOT used for money, price, fee, or units."
    } else {
        Write-Pass "No Double/Float types detected in added domain/DTO lines."
    }

    $txMissingRollback = @($addedMainKotlin | Where-Object {
        $_ -match '@Transactional\b' -and
        $_ -notmatch 'readOnly\s*=\s*true' -and
        $_ -notmatch 'rollbackFor\s*=\s*\[Throwable::class\]'
    })
    if ($txMissingRollback.Count -gt 0) {
        Add-Warning "Found @Transactional without 'readOnly = true' or 'rollbackFor = [Throwable::class]' — verify write transaction rollback semantics."
    } else {
        Write-Pass "All added @Transactional annotations declare readOnly=true or rollbackFor=[Throwable::class]."
    }
}

# 5. Full Gradle Quality Gate (Tier 2)
Write-Section "5. Full Gradle Quality Gate (Tier 2)"
if ($SkipGradle) {
    Add-Warning "Gradle verification skipped (-SkipGradle specified)."
} else {
    $resolvedJavaHome = $JavaHome
    if (-not $resolvedJavaHome -and $env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
        $prevPref = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $verLine = (& (Join-Path $env:JAVA_HOME "bin\java.exe") -version 2>&1 | Select-Object -First 1).ToString()
        $ErrorActionPreference = $prevPref
        if ($verLine -match '"21\.') {
            $resolvedJavaHome = $env:JAVA_HOME
        }
    }

    if (-not $resolvedJavaHome) {
        $jdkSearchRoots = @(
            "$env:USERPROFILE\.jdks",
            "C:\Program Files\Eclipse Adoptium",
            "C:\Program Files\Java",
            "C:\Program Files\Microsoft",
            "C:\Program Files\Zulu",
            "C:\Program Files\Amazon Corretto"
        )
        foreach ($root in $jdkSearchRoots) {
            if (Test-Path $root) {
                $candidate = Get-ChildItem -Path $root -Directory -ErrorAction SilentlyContinue |
                    Where-Object { $_.Name -match '21' -and (Test-Path (Join-Path $_.FullName "bin\java.exe")) } |
                    Sort-Object Name -Descending |
                    Select-Object -First 1
                if ($candidate) {
                    $resolvedJavaHome = $candidate.FullName
                    break
                }
            }
        }
    }

    if ($resolvedJavaHome) {
        $env:JAVA_HOME = $resolvedJavaHome
        $env:PATH = "$(Join-Path $resolvedJavaHome 'bin');$env:PATH"
        Write-Pass "Using JDK 21: $resolvedJavaHome"
    } else {
        Add-Warning "Could not auto-detect JDK 21; falling back to existing JAVA_HOME='$env:JAVA_HOME'."
    }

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
