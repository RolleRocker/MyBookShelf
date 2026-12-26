<#
.SYNOPSIS
Backs up the bookshelf database (books, covers, shelves, series, users) to one compressed file.

.DESCRIPTION
Runs pg_dump inside the running db container, checks that the archive can be read back, copies it
to the backup folder as bookshelf-auto-YYYYMMDD-HHMMSS.dump, and then deletes the oldest
bookshelf-auto-*.dump files beyond -Keep. Other files in the folder are never touched, and nothing
is deleted when the backup fails. The database is only read.

The dump contains the users table (password hashes), so keep the folder private.

Exit code 0 = backup saved, 1 = failed. Every run adds a line to backup.log in the backup folder.
Works in Windows PowerShell 5.1 and PowerShell 7.

Restore into an EMPTY database (this does not overwrite existing tables):
  docker cp <file> <db container>:/tmp/restore.dump
  docker exec <db container> pg_restore -U bookshelf -d <empty database> --no-owner --exit-on-error /tmp/restore.dump

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\backup_db.ps1

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\backup_db.ps1 -BackupDir D:\Backups -Keep 30
#>
[CmdletBinding()]
param(
    [string]$BackupDir = (Join-Path $env:USERPROFILE 'MyBookShelf-backups'),
    [ValidateRange(1, 1000)][int]$Keep = 14
)

$ErrorActionPreference = 'Stop'
$composeFile = Join-Path (Split-Path -Parent $PSScriptRoot) 'docker-compose.yml'
$name = 'bookshelf-auto-{0}.dump' -f (Get-Date -Format 'yyyyMMdd-HHmmss')
$inContainer = "/tmp/$name"
$partial = $null
$container = $null

function Write-Result([string]$Text) {
    $line = '{0} {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Text
    Write-Output $line
    if (Test-Path -LiteralPath $BackupDir) {
        Add-Content -LiteralPath (Join-Path $BackupDir 'backup.log') -Value $line -Encoding UTF8
    }
}

function Assert-Success([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step failed (exit code $LASTEXITCODE)" }
}

# Not Get-FileHash: Windows PowerShell started from PowerShell 7 can fail to load its module
function Get-Sha256([string]$Path) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $stream = [System.IO.File]::OpenRead($Path)
    try { return [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '') }
    finally { $stream.Dispose(); $sha.Dispose() }
}

try {
    New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

    $container = docker compose -f $composeFile ps --status running -q db
    Assert-Success 'Finding the database container (is Docker Desktop running?)'
    if (-not $container) { throw 'The database container is not running' }

    # An emptied database must not push the good backups out of the folder
    $books = docker exec $container sh -c 'psql -U $POSTGRES_USER -d $POSTGRES_DB -Atc ''SELECT count(*) FROM books'''
    Assert-Success 'Counting books'
    if ([int]$books -eq 0) { throw 'The database has no books, so no backup was made' }

    docker exec $container sh -c "pg_dump -U `$POSTGRES_USER -d `$POSTGRES_DB -Fc -f $inContainer"
    Assert-Success 'pg_dump'
    # Reads every table's data back out of the archive, so a damaged file is caught here
    docker exec $container sh -c "pg_restore -f /dev/null $inContainer"
    Assert-Success 'Reading the backup back'

    # Copied under a temporary name, so a file named .dump is always complete
    $partial = Join-Path $BackupDir "$name.partial"
    docker cp -q "${container}:$inContainer" $partial
    Assert-Success 'Copying the backup out of the container'
    $expected = (docker exec $container sha256sum $inContainer).Split(' ')[0]
    Assert-Success 'Checksum'
    if ((Get-Sha256 $partial) -ne $expected) {
        throw 'The copied file differs from the backup in the container'
    }
    Move-Item -LiteralPath $partial -Destination (Join-Path $BackupDir $name)
    $partial = $null

    # The timestamp in the name sorts by age
    $old = @(Get-ChildItem -LiteralPath $BackupDir -File |
        Where-Object { $_.Name -match '^bookshelf-auto-\d{8}-\d{6}\.dump$' } |
        Sort-Object Name -Descending | Select-Object -Skip $Keep)
    $old | Remove-Item -Confirm:$false

    $size = (Get-Item -LiteralPath (Join-Path $BackupDir $name)).Length / 1MB
    Write-Result ('OK {0}: {1} books, {2:N1} MB, {3} old backup(s) deleted' -f $name, $books, $size, $old.Count)
    $code = 0
} catch {
    Write-Result "FAILED $($_.Exception.Message)"
    $code = 1
} finally {
    if ($partial -and (Test-Path -LiteralPath $partial)) { Remove-Item -LiteralPath $partial -Confirm:$false }
    if ($container) { docker exec $container rm -f $inContainer }
}
exit $code
