[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^ragas_eval_[a-z0-9_]+$')][string]$DatabaseName,
    [Parameter(Mandatory = $true)][string]$OutputDirectory,
    [string]$SourceDatabase = 'dental_clinic',
    [string]$BenchmarkPath,
    [string]$ChatModelOverride,
    [string]$PythonExecutable = 'python',
    [string]$MavenExecutable = 'mvn.cmd',
    [string]$PostgresBin = 'C:/Program Files/PostgreSQL/18/bin',
    [ValidateRange(1, 50)][int]$Limit = 50,
    [switch]$CollectOnly,
    [switch]$ScoreOnly
)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$backend = Join-Path $repo 'backend'
$benchmark = if ([string]::IsNullOrWhiteSpace($BenchmarkPath)) {
    Join-Path $PSScriptRoot 'benchmark.json'
} elseif ([IO.Path]::IsPathRooted($BenchmarkPath)) {
    [IO.Path]::GetFullPath($BenchmarkPath)
} else { [IO.Path]::GetFullPath((Join-Path $repo $BenchmarkPath)) }
if (-not (Test-Path -LiteralPath $benchmark -PathType Leaf)) { throw 'Benchmark file does not exist.' }
$output = if ([IO.Path]::IsPathRooted($OutputDirectory)) {
    [IO.Path]::GetFullPath($OutputDirectory)
} else { [IO.Path]::GetFullPath((Join-Path $repo $OutputDirectory)) }
if ($CollectOnly -and $ScoreOnly) { throw 'Choose either CollectOnly or ScoreOnly.' }
New-Item -ItemType Directory -Force -Path $output | Out-Null
$env:PYTHONIOENCODING = 'utf-8'
$env:RAGAS_DO_NOT_TRACK = 'true'
if ([string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) {
    $env:GEMINI_API_KEY = [Environment]::GetEnvironmentVariable('GEMINI_API_KEY', 'User')
}
if ([string]::IsNullOrWhiteSpace($env:GEMINI_API_KEY)) { throw 'Set GEMINI_API_KEY in the environment.' }
if (-not $ScoreOnly) {
    if ([string]::IsNullOrWhiteSpace($env:DB_PASSWORD)) { throw 'Set DB_PASSWORD for local PostgreSQL.' }
    $env:DB_USERNAME = if ($env:DB_USERNAME) { $env:DB_USERNAME } else { 'postgres' }
    $env:PGPASSWORD = $env:DB_PASSWORD
    $psql = Join-Path $PostgresBin 'psql.exe'
    $exists = & $psql -h localhost -U $env:DB_USERNAME -d postgres -Atc "select count(*) from pg_database where datname='$DatabaseName'"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot connect to PostgreSQL.' }
    if ($exists.Trim() -eq '0') {
        $snapshot = Join-Path $output 'snapshot.dump'
        & (Join-Path $PostgresBin 'pg_dump.exe') -h localhost -U $env:DB_USERNAME -d $SourceDatabase -Fc --no-owner --file $snapshot
        if ($LASTEXITCODE -ne 0) { throw 'Source snapshot failed.' }
        & (Join-Path $PostgresBin 'createdb.exe') -h localhost -U $env:DB_USERNAME -T template0 -E UTF8 $DatabaseName
        if ($LASTEXITCODE -ne 0) { throw 'Could not create the evaluation copy.' }
        & (Join-Path $PostgresBin 'pg_restore.exe') -h localhost -U $env:DB_USERNAME -d $DatabaseName --no-owner --no-privileges $snapshot
        if ($LASTEXITCODE -ne 0) { throw 'Evaluation database restore failed.' }
    }
    $env:DB_URL = "jdbc:postgresql://localhost:5432/$DatabaseName"
    $env:AI_ENABLED = 'true'
    $env:AI_RAG_SYNC_CRON = '-'
    $randomBytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($randomBytes)
    $random.Dispose()
    $env:JWT_SECRET = [Convert]::ToBase64String($randomBytes)
    if ($ChatModelOverride) { $env:GEMINI_CHAT_MODEL = $ChatModelOverride }
    if (-not $env:JAVA_HOME) { throw 'Set JAVA_HOME to a Java 21 installation.' }
    Push-Location $backend
    try {
        $env:EVAL_GIT_HEAD = (& git rev-parse HEAD).Trim()
        & $MavenExecutable -q -DskipTests compile dependency:build-classpath '-Dmdep.outputFile=target/ragas-classpath.txt'
        if ($LASTEXITCODE -ne 0) { throw 'Backend compilation failed.' }
        $classpath = (Get-Content target/ragas-classpath.txt -Raw).Trim()
        & (Join-Path $env:JAVA_HOME 'bin/javac.exe') -proc:none -encoding UTF-8 -cp "target/classes;$classpath" -d target/ragas-evaluation (Join-Path $PSScriptRoot 'CollectRagasSamples.java')
        if ($LASTEXITCODE -ne 0) { throw 'Collector compilation failed.' }
        & (Join-Path $env:JAVA_HOME 'bin/java.exe') -cp "target/ragas-evaluation;target/classes;$classpath" CollectRagasSamples $benchmark $output $Limit
        if ($LASTEXITCODE -ne 0) { throw 'Collection failed. Existing samples remain available for resume.' }
    } finally { Pop-Location }
}
if (-not $CollectOnly) {
    & $PythonExecutable (Join-Path $PSScriptRoot 'evaluate.py') --run-dir $output --limit $Limit --workers 2
    if ($LASTEXITCODE -ne 0) { throw 'Scoring stopped. Existing metric checkpoints are preserved.' }
}
