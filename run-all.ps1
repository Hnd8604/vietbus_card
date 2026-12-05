# Bản Windows của run-all.sh (PowerShell 5.1 trở lên). Chạy bằng run-all.bat hoặc:
#   powershell -ExecutionPolicy Bypass -File run-all.ps1 [tùy chọn]
#
# Chạy toàn bộ hệ thống bằng một lệnh: build → PostgreSQL (docker compose) → Backend (nền) → Desktop.
# Đóng Desktop hoặc Ctrl+C thì Backend và PostgreSQL cũng tắt (dữ liệu vẫn giữ trong volume Docker).
# Đặt BUSCARD_DB_URL để dùng một PostgreSQL có sẵn thay cho docker compose.
#
# Dùng: run-all.bat                  build lại rồi chạy tất cả (cổng 8080)
#       run-all.bat -SkipBuild       dùng jar đã build sẵn
#       run-all.bat -Seed            làm mới CSDL và cards\ bằng dữ liệu demo (scripts\seed-demo.ps1) rồi chạy
#       run-all.bat -KeepDb          khi thoát vẫn để PostgreSQL chạy
#       run-all.bat -BackendOnly     chỉ PostgreSQL + Backend, Ctrl+C để tắt (kịch bản cần tắt riêng Backend)
#       run-all.bat -DesktopOnly     chỉ mở Desktop, nối tới Backend ở BACKEND_URL (mặc định cổng PORT)
#       run-all.bat -Stop            tắt mọi Desktop, Backend VietBus và PostgreSQL đang chạy
#       set PORT=9090 & run-all.bat  đổi cổng Backend
param(
    [switch]$SkipBuild,
    [switch]$Seed,
    [switch]$KeepDb,
    [switch]$BackendOnly,
    [switch]$DesktopOnly,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$root = $PSScriptRoot
Set-Location $root
$port = if ($env:PORT) { $env:PORT } else { '8080' }
$url = "http://localhost:$port"
$dbUser = if ($env:BUSCARD_DB_USER) { $env:BUSCARD_DB_USER } else { 'buscard' }
$backendJar = Join-Path $root 'backend\target\backend-1.0.0-SNAPSHOT.jar'
$desktopJar = Join-Path $root 'desktop\target\vietbus-desktop.jar'
$logDir = Join-Path $root 'data'
# Mỗi cổng một tệp log, để hai Backend chạy song song không ghi đè log của nhau.
$logName = if ($port -eq '8080') { 'backend' } else { "backend-$port" }
$backendLog = Join-Path $logDir "$logName.log"
$backendErr = Join-Path $logDir "$logName.err.log"

$backend = $null        # tiến trình Backend do script này bật
$dbStarted = $false     # script này đã bật PostgreSQL của docker compose
$backendReused = $false # dùng lại Backend chạy sẵn: khi đó không tắt CSDL mà Backend đó đang dùng
$failed = $false

if ($BackendOnly -and $DesktopOnly) { Write-Host 'Chọn một trong -BackendOnly và -DesktopOnly'; exit 2 }
if ($DesktopOnly -and $Seed) { Write-Host '-Seed cần bật Backend, không dùng cùng -DesktopOnly'; exit 2 }

# Gọi lệnh ngoài (docker, mvn, java). PowerShell 5.1 với ErrorActionPreference = 'Stop' biến mỗi dòng stderr
# bị chuyển hướng (2>$null, 2>&1) thành lỗi dừng script, mà docker compose in tiến trình ra stderr.
function Invoke-Native([scriptblock]$Block) {
    $saved = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & $Block } finally { $ErrorActionPreference = $saved }
}

function Test-Healthy {
    try {
        $r = Invoke-WebRequest -Uri "$url/api/health" -UseBasicParsing -TimeoutSec 2
        return $r.Content -match '"UP"'
    } catch {
        return $false
    }
}

function Test-Docker { return [bool](Get-Command docker -ErrorAction SilentlyContinue) }

function Start-Postgres {
    if (-not (Test-Docker)) {
        throw 'Không tìm thấy docker. Cài Docker Desktop hoặc đặt BUSCARD_DB_URL trỏ tới một PostgreSQL có sẵn.'
    }
    Invoke-Native { & docker compose up -d postgres }
    if ($LASTEXITCODE -ne 0) { throw 'Không bật được PostgreSQL. Docker Desktop đã mở chưa?' }
    # Hỏi qua TCP: lần chạy đầu, image khởi tạo CSDL bằng một server tạm chỉ nghe socket nội bộ rồi khởi động lại.
    for ($i = 0; $i -lt 60; $i++) {
        Invoke-Native { & docker compose exec -T postgres pg_isready -q -h 127.0.0.1 -U $dbUser -d postgres 2>$null }
        if ($LASTEXITCODE -eq 0) { return }
        Start-Sleep -Seconds 1
    }
    throw 'PostgreSQL không sẵn sàng sau 60 giây (docker compose logs postgres)'
}

function Stop-Postgres {
    if (-not $env:BUSCARD_DB_URL -and (Test-Docker)) {
        Write-Host '== Tắt PostgreSQL (dữ liệu vẫn giữ trong volume) =='
        Invoke-Native { & docker compose stop postgres 2>&1 | Out-Null }
        if ($LASTEXITCODE -ne 0) { Write-Host 'Không tắt được PostgreSQL: chạy docker compose stop postgres' }
    }
}

# Các tiến trình java của VietBus, nhận ra qua tên jar trong dòng lệnh.
function Get-VietBusJava([string]$Pattern) {
    Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'" |
        Where-Object { $_.CommandLine -match $Pattern }
}

function Show-BackendLog {
    foreach ($f in @($backendLog, $backendErr)) {
        if (Test-Path $f) { Get-Content $f -Tail 40 }
    }
}

if ($Stop) {
    foreach ($item in @(@('Desktop', 'vietbus-desktop\.jar'), @('Backend', 'backend-1\.0\.0-SNAPSHOT\.jar'))) {
        $procs = @(Get-VietBusJava $item[1])
        if ($procs.Count -gt 0) {
            Write-Host "== Tắt $($item[0]) ($(($procs | ForEach-Object { $_.ProcessId }) -join ', ')) =="
            foreach ($p in $procs) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
        }
    }
    Stop-Postgres
    Write-Host 'Đã dừng tất cả.'
    exit 0
}

try {
    if (-not (Test-Path (Join-Path $env:USERPROFILE '.m2\repository\com\licel\jcardsim\3.0.5-vietbus'))) {
        throw 'Chưa cài jcardsim đã vá: mở Git Bash ở thư mục dự án và chạy scripts/setup-jcardsim.sh (một lần, cần mạng).'
    }

    if (-not $SkipBuild -or -not (Test-Path $backendJar) -or -not (Test-Path $desktopJar)) {
        Write-Host '== Build common, card-applet, backend, desktop =='
        Invoke-Native { & mvn -q -B install -DskipTests -pl common,card-applet,backend,desktop -am }
        if ($LASTEXITCODE -ne 0) { throw 'Build thất bại' }
    }

    if (-not $DesktopOnly) {
        if ($Seed) {
            Invoke-Native { & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root 'scripts\seed-demo.ps1') -SkipBuild }
            if ($LASTEXITCODE -ne 0) { throw 'Seed thất bại' }
        }

        if (-not $env:BUSCARD_DB_URL) {
            Write-Host '== Khởi động PostgreSQL (docker compose) =='
            Start-Postgres
            $dbStarted = $true
        }

        if (Test-Healthy) {
            Write-Host "== Backend đã chạy sẵn ở $url, dùng luôn (khi thoát sẽ không tắt Backend đó và PostgreSQL) =="
            $backendReused = $true
        } else {
            New-Item -ItemType Directory -Force -Path $logDir | Out-Null
            Write-Host "== Khởi động Backend ở $url (log: $backendLog) =="
            # Start-Process không cho ghi stdout và stderr vào cùng một tệp nên tách làm hai.
            $backend = Start-Process -FilePath 'java' -PassThru -NoNewWindow -WorkingDirectory $root `
                -RedirectStandardOutput $backendLog -RedirectStandardError $backendErr `
                -ArgumentList @('-jar', "`"$backendJar`"", "--server.port=$port")
            $ready = $false
            for ($i = 0; $i -lt 120; $i++) {
                if (Test-Healthy) { $ready = $true; break }
                if ($backend.HasExited) { Show-BackendLog; throw 'Backend dừng khi khởi động' }
                Start-Sleep -Seconds 1
            }
            if (-not $ready) { Show-BackendLog; throw 'Backend không sẵn sàng sau 120 giây' }
        }
    }

    if ($BackendOnly) {
        if (-not $backendReused) {
            Write-Host "== Backend sẵn sàng ở $url. Ctrl+C để tắt Backend và PostgreSQL =="
            # Hiện log mới trong cửa sổ này cho tới khi Backend dừng hoặc bấm Ctrl+C.
            $seen = (Get-Content $backendLog -ErrorAction SilentlyContinue | Measure-Object -Line).Lines
            while (-not $backend.HasExited) {
                $lines = @(Get-Content $backendLog -ErrorAction SilentlyContinue)
                if ($lines.Count -gt $seen) { $lines[$seen..($lines.Count - 1)] | ForEach-Object { Write-Host $_ } }
                $seen = $lines.Count
                Start-Sleep -Seconds 1
            }
        }
    } else {
        Write-Host '== Mở Desktop (đăng nhập admin / kiosk / terminal) =='
        $javaArgs = @()
        foreach ($p in 'security', 'math', 'util', 'util.concurrent.atomic', 'lang', 'nio') {
            $javaArgs += '--add-opens', "java.base/java.$p=ALL-UNNAMED"
        }
        $javaArgs += '-jar', $desktopJar
        # Chạy tất cả thì Desktop luôn nối tới Backend vừa bật; -DesktopOnly thì cho đổi bằng BACKEND_URL.
        $savedUrl = $env:BACKEND_URL
        if (-not $DesktopOnly -or -not $env:BACKEND_URL) { $env:BACKEND_URL = $url }
        try {
            Invoke-Native { & java @javaArgs }
        } finally {
            $env:BACKEND_URL = $savedUrl
        }
    }
} catch {
    Write-Host "[LỖI] $_"
    $failed = $true
} finally {
    # Khối finally cũng chạy khi bấm Ctrl+C.
    if ($backend -and -not $backend.HasExited) {
        Write-Host '== Tắt Backend =='
        Stop-Process -Id $backend.Id -Force -ErrorAction SilentlyContinue
        $backend.WaitForExit(15000) | Out-Null
    }
    if ($dbStarted -and -not $KeepDb -and -not $backendReused) { Stop-Postgres }
}
if ($failed) { exit 1 }
