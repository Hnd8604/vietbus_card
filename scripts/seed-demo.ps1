# Bản Windows của scripts/seed-demo.sh (PowerShell 5.1 trở lên).
# Tạo dữ liệu demo: 1 tuần đi lại của 13 thẻ, chạy qua đúng luồng thật (Backend + dịch vụ desktop + thẻ JCardSim),
# nên mọi giao dịch đều có chữ ký thẻ và đối soát phải ra 0 bất thường.
#
# Cần Docker. Database PostgreSQL (docker compose) được sao lưu, data\ và cards\ được chuyển sang
# backups\<thời điểm>\, rồi seed lại từ đầu trên database trống.
# Backend phải đang TẮT; script tự bật Backend tạm để seed rồi tắt.
#
# Dùng: scripts\seed-demo.bat                 seed vào database buscard, data\ và cards\ của repo
#       scripts\seed-demo.bat -SkipBuild      dùng jar đã build sẵn
#       set SEED_DIR=D:\x & set SEED_DB=buscard_thu & set PORT=18080 & scripts\seed-demo.bat   seed vào chỗ khác (thử nghiệm)
# Hoặc gọi trực tiếp: powershell -ExecutionPolicy Bypass -File scripts\seed-demo.ps1 [-SkipBuild]
param([switch]$SkipBuild)

$ErrorActionPreference = 'Stop'
# Java ghi ra UTF-8 (xem -Dstdout.encoding bên dưới), console cũng đọc UTF-8 để tiếng Việt hiển thị đúng.
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$base = if ($env:SEED_DIR) { $env:SEED_DIR } else { $root }
$port = if ($env:PORT) { $env:PORT } else { '8080' }
$url = "http://127.0.0.1:$port"
$seedDb = if ($env:SEED_DB) { $env:SEED_DB } else { 'buscard' }
$dbUser = if ($env:BUSCARD_DB_USER) { $env:BUSCARD_DB_USER } else { 'buscard' }

$backendJar = Join-Path $root 'backend\target\backend-1.0.0-SNAPSHOT.jar'
$desktopJar = Join-Path $root 'desktop\target\vietbus-desktop.jar'
$work = Join-Path ([System.IO.Path]::GetTempPath()) ('vietbus-seed.' + [System.IO.Path]::GetRandomFileName())
$backend = $null
$failed = $false

function Test-Healthy {
    try {
        $r = Invoke-WebRequest -Uri "$url/api/health" -UseBasicParsing -TimeoutSec 2
        return $r.Content -match '"UP"'
    } catch {
        return $false
    }
}

function Show-BackendLog {
    foreach ($f in @($backendLog, $backendErr)) {
        if (Test-Path $f) { Get-Content $f -Tail 40 }
    }
}

# Gọi lệnh ngoài (docker, mvn, java). PowerShell 5.1 với ErrorActionPreference = 'Stop' biến mỗi dòng stderr
# bị chuyển hướng (2>$null, 2>&1) thành lỗi dừng script, mà docker compose in tiến trình ra stderr.
function Invoke-Native([scriptblock]$Block) {
    $saved = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & $Block } finally { $ErrorActionPreference = $saved }
}

# Chạy một câu SQL bằng psql trong container Postgres; trả về kết quả dạng văn bản.
function Invoke-Psql([string]$Db, [string]$Sql) {
    Push-Location $root
    try {
        $out = Invoke-Native { & docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -tA -U $dbUser -d $Db -c $Sql }
        if ($LASTEXITCODE -ne 0) { throw "psql thất bại: $Sql" }
        return "$out".Trim()
    } finally {
        Pop-Location
    }
}

function Start-Postgres {
    Push-Location $root
    try {
        Invoke-Native { & docker compose up -d postgres }
        if ($LASTEXITCODE -ne 0) { throw 'Không bật được PostgreSQL. Đã cài và mở Docker Desktop chưa?' }
        for ($i = 0; $i -lt 60; $i++) {
            Invoke-Native { & docker compose exec -T postgres pg_isready -q -h 127.0.0.1 -U $dbUser -d postgres 2>$null }
            if ($LASTEXITCODE -eq 0) { return }
            Start-Sleep -Seconds 1
        }
        throw 'PostgreSQL không sẵn sàng sau 60 giây (docker compose logs postgres)'
    } finally {
        Pop-Location
    }
}

if ($env:BUSCARD_DB_URL) {
    Write-Host 'Seed chỉ làm việc với PostgreSQL của docker compose: bỏ đặt BUSCARD_DB_URL rồi chạy lại.'
    exit 2
}
if ($env:SEED_DIR -and -not $env:SEED_DB) {
    Write-Host 'Đặt SEED_DIR thì phải đặt cả SEED_DB (database thử nghiệm), để không xóa database buscard.'
    exit 2
}
if ($seedDb -notmatch '^[a-z_][a-z0-9_]*$') {
    Write-Host "Tên database không hợp lệ: $seedDb (chỉ chữ thường, số, dấu gạch dưới)"
    exit 2
}

if (Test-Healthy) {
    Write-Host "Backend đang chạy ở $url. Hãy tắt Backend (và Desktop) trước khi seed, vì seed sẽ làm mới CSDL."
    exit 1
}

try {
    if (-not $SkipBuild -or -not (Test-Path $backendJar) -or -not (Test-Path $desktopJar)) {
        Write-Host '== Build common, card-applet, backend, desktop =='
        Push-Location $root
        try {
            & mvn -q -B install -DskipTests -pl common,card-applet,backend,desktop -am
            if ($LASTEXITCODE -ne 0) {
                throw 'Build thất bại. Đã chạy scripts/setup-jcardsim.sh (Git Bash) chưa?'
            }
        } finally {
            Pop-Location
        }
    }

    Write-Host '== Khởi động PostgreSQL (docker compose) =='
    Start-Postgres
    New-Item -ItemType Directory -Force -Path $base | Out-Null
    $dataDir = Join-Path $base 'data'
    $cardsDir = Join-Path $base 'cards'
    $backup = Join-Path $base ('backups\' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    if ((Invoke-Psql 'postgres' "SELECT 1 FROM pg_database WHERE datname = '$seedDb'") -eq '1') {
        New-Item -ItemType Directory -Force -Path $backup | Out-Null
        $dump = Join-Path $backup "$seedDb.sql"
        Push-Location $root
        try {
            # Gọi qua cmd để giữ nguyên byte UTF-8 của pg_dump (PowerShell 5.1 sẽ đổi mã khi chuyển hướng).
            Invoke-Native { & cmd /c "docker compose exec -T postgres pg_dump -U $dbUser --no-owner $seedDb > `"$dump`"" }
            if ($LASTEXITCODE -ne 0) { throw "Sao lưu database $seedDb thất bại" }
        } finally {
            Pop-Location
        }
        Write-Host "== Đã sao lưu database $seedDb vào $dump =="
    }
    if ((Test-Path $dataDir) -or (Test-Path $cardsDir)) {
        New-Item -ItemType Directory -Force -Path $backup | Out-Null
        foreach ($d in @($dataDir, $cardsDir)) {
            if (Test-Path $d) { Move-Item -Path $d -Destination $backup }
        }
        Write-Host "== Đã chuyển data\ và cards\ cũ sang $backup =="
    }
    Invoke-Psql 'postgres' "DROP DATABASE IF EXISTS $seedDb WITH (FORCE)" | Out-Null
    Invoke-Psql 'postgres' "CREATE DATABASE $seedDb OWNER $dbUser" | Out-Null
    New-Item -ItemType Directory -Force -Path $dataDir, $cardsDir, $work | Out-Null

    Write-Host "== Khởi động Backend tạm ở $url =="
    # Start-Process không cho ghi stdout và stderr vào cùng một tệp nên tách làm hai.
    $backendLog = Join-Path $dataDir 'seed-backend.log'
    $backendErr = Join-Path $dataDir 'seed-backend.err.log'
    $env:BUSCARD_DB_URL = "jdbc:postgresql://localhost:5432/$seedDb"
    $backend = Start-Process -FilePath 'java' -PassThru -NoNewWindow -WorkingDirectory $base `
        -RedirectStandardOutput $backendLog -RedirectStandardError $backendErr `
        -ArgumentList @('-jar', "`"$backendJar`"", '--server.address=127.0.0.1', "--server.port=$port")
    $ready = $false
    for ($i = 0; $i -lt 120; $i++) {
        if (Test-Healthy) { $ready = $true; break }
        if ($backend.HasExited) {
            Show-BackendLog
            throw 'Backend dừng khi khởi động'
        }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) {
        Show-BackendLog
        throw 'Backend không sẵn sàng'
    }

    $javaArgs = @()
    foreach ($p in 'security', 'math', 'util', 'util.concurrent.atomic', 'lang', 'nio') {
        $javaArgs += '--add-opens', "java.base/java.$p=ALL-UNNAMED"
    }
    $javaArgs += '-Djava.awt.headless=true', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-cp', $desktopJar, 'com.buscard.desktop.demo.DemoSeeder', $url, $cardsDir, $work

    # PowerShell 5.1 coi mỗi dòng stderr của lệnh ngoài là lỗi: tạm hạ ErrorActionPreference để chỉ in ra.
    $ErrorActionPreference = 'Continue'
    & java @javaArgs 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -notmatch '^getInstance of assymetric algo' }
    $seedExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($seedExit -ne 0) { throw "DemoSeeder kết thúc với mã $seedExit" }

    Write-Host '== Seed xong. Chạy hệ thống: run-all.bat -SkipBuild =='
} catch {
    Write-Host "[LỖI] $_"
    $failed = $true
} finally {
    if ($backend -and -not $backend.HasExited) {
        Write-Host '== Tắt Backend tạm =='
        # Windows không có SIGTERM: Stop-Process dừng ngay. Dữ liệu đã commit nằm an toàn trong PostgreSQL.
        Stop-Process -Id $backend.Id -Force -ErrorAction SilentlyContinue
        $backend.WaitForExit(15000) | Out-Null
    }
    if (Test-Path $work) { Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue }
    Remove-Item Env:BUSCARD_DB_URL -ErrorAction SilentlyContinue
}
if ($failed) { exit 1 }
