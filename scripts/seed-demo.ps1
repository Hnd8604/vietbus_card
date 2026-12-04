# Bản Windows của scripts/seed-demo.sh (PowerShell 5.1 trở lên).
# Tạo dữ liệu demo: 1 tuần đi lại của 13 thẻ, chạy qua đúng luồng thật (Backend + dịch vụ desktop + thẻ JCardSim),
# nên mọi giao dịch đều có chữ ký thẻ và đối soát phải ra 0 bất thường.
#
# Dữ liệu hiện có trong data\ và cards\ được chuyển sang backups\<thời điểm>\ rồi seed lại từ đầu.
# Backend phải đang TẮT (H2 khóa file); script tự bật Backend tạm để seed rồi tắt.
#
# Dùng: scripts\seed-demo.bat                 seed vào data\ và cards\ của repo
#       scripts\seed-demo.bat -SkipBuild      dùng jar đã build sẵn
#       set SEED_DIR=D:\x & set PORT=18080 & scripts\seed-demo.bat   seed vào thư mục khác (thử nghiệm)
# Hoặc gọi trực tiếp: powershell -ExecutionPolicy Bypass -File scripts\seed-demo.ps1 [-SkipBuild]
param([switch]$SkipBuild)

$ErrorActionPreference = 'Stop'
# Java ghi ra UTF-8 (xem -Dstdout.encoding bên dưới), console cũng đọc UTF-8 để tiếng Việt hiển thị đúng.
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$base = if ($env:SEED_DIR) { $env:SEED_DIR } else { $root }
$port = if ($env:PORT) { $env:PORT } else { '8080' }
$url = "http://127.0.0.1:$port"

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

if (Test-Healthy) {
    Write-Host "Backend đang chạy ở $url. Hãy tắt Backend (và Desktop) trước khi seed, vì seed sẽ làm mới data\."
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

    New-Item -ItemType Directory -Force -Path $base | Out-Null
    $dataDir = Join-Path $base 'data'
    $cardsDir = Join-Path $base 'cards'
    if ((Test-Path $dataDir) -or (Test-Path $cardsDir)) {
        $backup = Join-Path $base ('backups\' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
        New-Item -ItemType Directory -Force -Path $backup | Out-Null
        foreach ($d in @($dataDir, $cardsDir)) {
            if (Test-Path $d) { Move-Item -Path $d -Destination $backup }
        }
        Write-Host "== Đã chuyển dữ liệu cũ sang $backup =="
    }
    New-Item -ItemType Directory -Force -Path $dataDir, $cardsDir, $work | Out-Null

    Write-Host "== Khởi động Backend tạm ở $url =="
    # Start-Process không cho ghi stdout và stderr vào cùng một tệp nên tách làm hai.
    $backendLog = Join-Path $dataDir 'seed-backend.log'
    $backendErr = Join-Path $dataDir 'seed-backend.err.log'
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

    Write-Host '== Seed xong. Chạy hệ thống: run-backend.bat rồi run-desktop.bat =='
} catch {
    Write-Host "[LỖI] $_"
    $failed = $true
} finally {
    if ($backend -and -not $backend.HasExited) {
        Write-Host '== Tắt Backend tạm =='
        # Windows không có SIGTERM: Stop-Process dừng ngay, nên chờ H2 ghi xong dữ liệu đã commit (trễ ghi khoảng 1 giây).
        Start-Sleep -Seconds 3
        Stop-Process -Id $backend.Id -Force -ErrorAction SilentlyContinue
        $backend.WaitForExit(15000) | Out-Null
    }
    if (Test-Path $work) { Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue }
}
if ($failed) { exit 1 }
