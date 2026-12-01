<#
.SYNOPSIS
    SGU Tour Du Lịch — 1-Step Automated Database Import & Verification Script (Windows PowerShell)
.DESCRIPTION
    Imports the consolidated 3-schema MySQL 8.4 database (sgu_auth, sgu_catalog, sgu_order),
    provisions the 3 least-privilege service users, and verifies table counts + schema isolation.
.EXAMPLE
    .\data_seed\import-db.ps1
.EXAMPLE
    .\data_seed\import-db.ps1 -Mode docker -Container sgu-tour-mysql-1 -Password rootpass -Reset
.EXAMPLE
    .\data_seed\import-db.ps1 -Mode local -Host 127.0.0.1 -Port 3306 -User root -Password rootpass
#>
[CmdletBinding()]
param(
    [ValidateSet("docker", "local")]
    [string]$Mode = "docker",

    [ValidateSet("combined", "split")]
    [string]$Source = "combined",

    [string]$Container = "sgu-tour-mysql-1",
    [string]$HostName = "127.0.0.1",
    [int]$Port = 3306,
    [string]$User = "root",
    [string]$Password = $env:MYSQL_ROOT_PASSWORD,
    [string]$AuthPassword = $env:MYSQL_AUTH_PASSWORD,
    [string]$CatalogPassword = $env:MYSQL_CATALOG_PASSWORD,
    [string]$OrderPassword = $env:MYSQL_ORDER_PASSWORD,
    [switch]$Reset,
    [switch]$SkipUsers
)

$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectDir = Split-Path -Parent $ScriptDir
$EnvFile = Join-Path $ProjectDir ".env"

function Get-DotEnvValue([string]$FilePath, [string]$Key) {
    if (-not (Test-Path $FilePath)) { return $null }
    $line = Get-Content $FilePath | Where-Object { $_ -match "^$Key=" } | Select-Object -Last 1
    if (-not $line) { return $null }
    $val = $line.Substring($Key.Length + 1).Trim()
    return $val.Trim('"', "'")
}

if ([string]::IsNullOrEmpty($Password))        { $Password        = Get-DotEnvValue $EnvFile "MYSQL_ROOT_PASSWORD" }
if ([string]::IsNullOrEmpty($AuthPassword))    { $AuthPassword    = Get-DotEnvValue $EnvFile "MYSQL_AUTH_PASSWORD" }
if ([string]::IsNullOrEmpty($CatalogPassword)) { $CatalogPassword = Get-DotEnvValue $EnvFile "MYSQL_CATALOG_PASSWORD" }
if ([string]::IsNullOrEmpty($OrderPassword))   { $OrderPassword   = Get-DotEnvValue $EnvFile "MYSQL_ORDER_PASSWORD" }

if ([string]::IsNullOrEmpty($AuthPassword))    { $AuthPassword    = "sgu_auth_dev_pass" }
if ([string]::IsNullOrEmpty($CatalogPassword)) { $CatalogPassword = "sgu_catalog_dev_pass" }
if ([string]::IsNullOrEmpty($OrderPassword))   { $OrderPassword   = "sgu_order_dev_pass" }

function Invoke-MySqlAdmin {
    param(
        [string]$Query,
        [string]$InputFile,
        [switch]$Quiet
    )
    if ($Mode -eq "docker") {
        $dockerArgs = @("exec", "-i")
        if (-not [string]::IsNullOrEmpty($Password)) {
            $dockerArgs += @("-e", "MYSQL_PWD=$Password")
        }
        $dockerArgs += @($Container, "mysql", "--default-character-set=utf8mb4", "--protocol=tcp", "-h127.0.0.1", "-u$User")
        if ($Query) {
            $dockerArgs += @("-N", "-s", "-e", $Query)
            $out = & docker @dockerArgs 2>&1
            if ($LASTEXITCODE -ne 0) {
                if ($Quiet) { return $null }
                throw "MySQL query failed: $out"
            }
            return ($out | Out-String).Trim()
        }
        if ($InputFile) {
            Get-Content -Raw -Encoding UTF8 $InputFile | & docker @dockerArgs
            if ($LASTEXITCODE -ne 0) { throw "Failed to import $InputFile" }
        }
    } else {
        $prevPwd = $env:MYSQL_PWD
        try {
            if (-not [string]::IsNullOrEmpty($Password)) { $env:MYSQL_PWD = $Password }
            $mysqlArgs = @("--default-character-set=utf8mb4", "--protocol=tcp", "-h$HostName", "-P$Port", "-u$User")
            if ($Query) {
                $mysqlArgs += @("-N", "-s", "-e", $Query)
                $out = & mysql @mysqlArgs 2>&1
                if ($LASTEXITCODE -ne 0) {
                    if ($Quiet) { return $null }
                    throw "MySQL query failed: $out"
                }
                return ($out | Out-String).Trim()
            }
            if ($InputFile) {
                Get-Content -Raw -Encoding UTF8 $InputFile | & mysql @mysqlArgs
                if ($LASTEXITCODE -ne 0) { throw "Failed to import $InputFile" }
            }
        } finally {
            $env:MYSQL_PWD = $prevPwd
        }
    }
}

function Invoke-MySqlAsUser([string]$DbUser, [string]$DbPass, [string]$Query) {
    if ($Mode -eq "docker") {
        & docker exec -i -e "MYSQL_PWD=$DbPass" $Container mysql --default-character-set=utf8mb4 --protocol=tcp -h127.0.0.1 "-u$DbUser" -N -s -e $Query 2>$null | Out-Null
        return ($LASTEXITCODE -eq 0)
    } else {
        $prevPwd = $env:MYSQL_PWD
        try {
            $env:MYSQL_PWD = $DbPass
            & mysql --default-character-set=utf8mb4 --protocol=tcp "-h$HostName" "-P$Port" "-u$DbUser" -N -s -e $Query 2>$null | Out-Null
            return ($LASTEXITCODE -eq 0)
        } finally {
            $env:MYSQL_PWD = $prevPwd
        }
    }
}

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host " SGU Tour Du Lịch — Database Import (Mode: $Mode, Source: $Source)" -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan

if ($Mode -eq "docker") {
    $running = & docker ps --format "{{.Names}}"
    if ($running -notcontains $Container) {
        throw "Docker container '$Container' is not running."
    }
    Write-Host "[1/4] Checking MySQL readiness in container '$Container'..."
} else {
    if (-not (Get-Command mysql -ErrorAction SilentlyContinue)) {
        throw "'mysql' client not found in PATH."
    }
    Write-Host "[1/4] Checking MySQL readiness at ${HostName}:${Port}..."
}

$ready = $false
for ($i = 0; $i -lt 30; $i++) {
    $res = Invoke-MySqlAdmin -Query "SELECT 1" -Quiet
    if ($res -eq "1") { $ready = $true; break }
    Start-Sleep -Seconds 2
}
if (-not $ready) { throw "MySQL did not respond to connection test." }
Write-Host "      MySQL connection OK." -ForegroundColor Green

if ($Reset) {
    Write-Host "[*]   Resetting schemas (sgu_auth, sgu_catalog, sgu_order)..." -ForegroundColor Yellow
    Invoke-MySqlAdmin -Query "DROP DATABASE IF EXISTS sgu_auth; DROP DATABASE IF EXISTS sgu_catalog; DROP DATABASE IF EXISTS sgu_order;" | Out-Null
}

Write-Host "[2/4] Importing SQL schema & seed data..."
if ($Source -eq "combined") {
    $sqlFile = Join-Path $ScriptDir "sgu_tour_all.sql"
    if (-not (Test-Path $sqlFile)) { throw "Master SQL file not found: $sqlFile" }
    Write-Host "      -> $sqlFile"
    Invoke-MySqlAdmin -InputFile $sqlFile
} else {
    $files = @(
        (Join-Path $ScriptDir "consolidated\01_sgu_auth.sql"),
        (Join-Path $ScriptDir "consolidated\02_sgu_catalog.sql"),
        (Join-Path $ScriptDir "consolidated\03_sgu_order.sql")
    )
    foreach ($f in $files) {
        if (-not (Test-Path $f)) { throw "Consolidated SQL file not found: $f" }
        Write-Host "      -> $f"
        Invoke-MySqlAdmin -InputFile $f
    }
}
Write-Host "      SQL import completed." -ForegroundColor Green

if (-not $SkipUsers) {
    Write-Host "[3/4] Provisioning least-privilege users (sgu_auth_user, sgu_catalog_user, sgu_order_user)..."
    $aEsc = $AuthPassword.Replace("'", "''")
    $cEsc = $CatalogPassword.Replace("'", "''")
    $oEsc = $OrderPassword.Replace("'", "''")

    $userSql = @"
SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES';
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'%' IDENTIFIED BY '$aEsc';
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'localhost' IDENTIFIED BY '$aEsc';
ALTER USER 'sgu_auth_user'@'%' IDENTIFIED BY '$aEsc';
ALTER USER 'sgu_auth_user'@'localhost' IDENTIFIED BY '$aEsc';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_auth_user'@'%', 'sgu_auth_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.* TO 'sgu_auth_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.* TO 'sgu_auth_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'%' IDENTIFIED BY '$cEsc';
CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'localhost' IDENTIFIED BY '$cEsc';
ALTER USER 'sgu_catalog_user'@'%' IDENTIFIED BY '$cEsc';
ALTER USER 'sgu_catalog_user'@'localhost' IDENTIFIED BY '$cEsc';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_catalog_user'@'%', 'sgu_catalog_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_order_user'@'%' IDENTIFIED BY '$oEsc';
CREATE USER IF NOT EXISTS 'sgu_order_user'@'localhost' IDENTIFIED BY '$oEsc';
ALTER USER 'sgu_order_user'@'%' IDENTIFIED BY '$oEsc';
ALTER USER 'sgu_order_user'@'localhost' IDENTIFIED BY '$oEsc';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_order_user'@'%', 'sgu_order_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.* TO 'sgu_order_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.* TO 'sgu_order_user'@'localhost';

FLUSH PRIVILEGES;
"@
    $tmpSql = [System.IO.Path]::GetTempFileName()
    try {
        Set-Content -Path $tmpSql -Value $userSql -Encoding UTF8
        Invoke-MySqlAdmin -InputFile $tmpSql
    } finally {
        Remove-Item -Path $tmpSql -Force -ErrorAction SilentlyContinue
    }
    Write-Host "      Least-privilege users provisioned." -ForegroundColor Green
} else {
    Write-Host "[3/4] Skipping user provisioning (-SkipUsers)."
}

Write-Host "[4/4] Verifying schemas, seed records, and schema isolation..."
$authTables    = [int](Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_auth' AND table_type='BASE TABLE'")
$catalogTables = [int](Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_catalog' AND table_type='BASE TABLE'")
$orderTables   = [int](Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_order' AND table_type='BASE TABLE'")
$totalTables   = $authTables + $catalogTables + $orderTables

$usersCnt    = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_auth.users"
$guidesCnt   = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_auth.tour_guide_profile"
$toursCnt    = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_catalog.tour"
$depsCnt     = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_catalog.tour_departure"
$bookingsCnt = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_order.booking"
$invoicesCnt = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_order.invoice"
$u1InvCnt    = Invoke-MySqlAdmin -Query "SELECT COUNT(*) FROM sgu_order.invoice WHERE booking_id IN (7, 9, 11) AND status='PAID'"

Write-Host "------------------------------------------------------------------------"
Write-Host " Verification Summary:"
Write-Host "   Tables : sgu_auth=$authTables | sgu_catalog=$catalogTables | sgu_order=$orderTables | TOTAL=$totalTables"
Write-Host "   Seeds  : users=$usersCnt, guides=$guidesCnt, tours=$toursCnt, departures=$depsCnt"
Write-Host "            bookings=$bookingsCnt, invoices=$invoicesCnt, user1_demo_invoices(#7,#9,#11)=$u1InvCnt/3"

if (-not $SkipUsers) {
    $leaked = Invoke-MySqlAsUser -DbUser "sgu_order_user" -DbPass $OrderPassword -Query "SELECT COUNT(*) FROM sgu_auth.users"
    if ($leaked) {
        throw "Isolation FAIL: sgu_order_user unexpectedly accessed sgu_auth.users!"
    }
    Write-Host "   Isolation: PASS — sgu_order_user denied on sgu_auth.users" -ForegroundColor Green
}
Write-Host "------------------------------------------------------------------------"
Write-Host "DONE: SGU Tour database imported and verified successfully." -ForegroundColor Green
