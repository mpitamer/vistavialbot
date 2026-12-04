# Vista Vial - funcionamiento permanente en Windows 10/11.
#
# Instala una tarea programada que mantiene el bot en marcha aunque nadie haya iniciado sesión: arranca con el
# equipo, se vuelve a arrancar si se detiene (windows\vigilante.ps1) y se comprueba cada 5 minutos que sigue
# funcionando (por ejemplo, tras salir de la suspensión o con el inicio rápido de Windows).
#
# Uso, desde PowerShell abierto como administrador en la carpeta del bot:
#   powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 instalar      instala la tarea y arranca el bot
#   powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 estado        indica si está en marcha
#   powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 detener       detiene el bot hasta «iniciar»
#   powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 iniciar       lo vuelve a arrancar
#   powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 desinstalar   detiene el bot y quita la tarea

param(
    [Parameter(Position = 0)]
    [ValidateSet('instalar', 'desinstalar', 'iniciar', 'detener', 'estado')]
    [string]$Accion = 'estado'
)

$ErrorActionPreference = 'Stop'
$nombre = 'Vista Vial'
$carpeta = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $carpeta 'vistavialbot.jar'
$vigilante = Join-Path $PSScriptRoot 'vigilante.ps1'

function Test-Administrador {
    $identidad = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
    return $identidad.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Assert-Administrador {
    if (-not (Test-Administrador)) {
        Write-Host 'Hace falta abrir PowerShell como administrador (clic derecho > Ejecutar como administrador).' `
            -ForegroundColor Red
        exit 1
    }
}

# Procesos Java del bot, los arrancara el vigilante o run.bat (que lo arranca con la ruta relativa del jar, así
# que no se puede saber su carpeta: se considera del bot cualquier Java que ejecute vistavialbot.jar).
function Get-BotProcess {
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" | Where-Object {
        $_.CommandLine -and $_.CommandLine -like '*vistavialbot.jar*'
    }
}

function Get-Tarea {
    Get-ScheduledTask -TaskName $nombre -ErrorAction SilentlyContinue
}

function Stop-Bot {
    if (Get-Tarea) { Stop-ScheduledTask -TaskName $nombre }
    # Al detener la tarea termina el vigilante, pero no el Java que arrancó: se detiene aquí.
    Get-BotProcess | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
}

# Avisa si el equipo se suspende solo: suspendido, el bot no responde ni envía alertas.
function Show-AvisoSuspension {
    $salida = powercfg /query SCHEME_CURRENT SUB_SLEEP STANDBYIDLE 2>$null
    $ac = $salida | Select-String -Pattern '0x([0-9a-fA-F]{8})' -AllMatches | Select-Object -Last 2 | Select-Object -First 1
    if ($ac -and [Convert]::ToInt32($ac.Matches[0].Groups[1].Value, 16) -gt 0) {
        Write-Host ''
        Write-Host 'Aviso: este equipo se suspende solo tras un tiempo de inactividad. Mientras está suspendido el bot no' `
            -ForegroundColor Yellow
        Write-Host 'responde. Para evitarlo: Configuración > Sistema > Inicio/apagado y batería (o Energía) > Suspender:' `
            -ForegroundColor Yellow
        Write-Host '"Nunca" cuando esté enchufado.' -ForegroundColor Yellow
    }
}

function Show-Estado {
    $tarea = Get-Tarea
    $todos = @(Get-BotProcess)
    # El «java» del PATH puede ser un lanzador que arranca el Java real como proceso hijo: es el mismo bot.
    $ids = @($todos | ForEach-Object { $_.ProcessId })
    $procesos = @($todos | Where-Object { $ids -notcontains $_.ParentProcessId })
    if (-not $tarea) {
        Write-Host 'Tarea programada: no instalada.'
    } else {
        $info = Get-ScheduledTaskInfo -TaskName $nombre
        Write-Host ("Tarea programada: {0} (última ejecución: {1})" -f $tarea.State, $info.LastRunTime)
    }
    if ($procesos.Count -gt 1) {
        Write-Host ("Bot: ¡{0} copias en marcha (procesos {1})! Telegram solo admite una: cierra las ventanas de run.bat." `
            -f $procesos.Count, (($procesos | ForEach-Object { $_.ProcessId }) -join ', ')) -ForegroundColor Red
    } elseif ($procesos.Count -gt 0) {
        Write-Host ("Bot: en marcha (proceso {0})." -f (($procesos | ForEach-Object { $_.ProcessId }) -join ', ')) `
            -ForegroundColor Green
    } else {
        Write-Host 'Bot: detenido.' -ForegroundColor Yellow
    }
    $registro = Join-Path $carpeta 'logs\vigilante.log'
    if (Test-Path $registro) {
        Write-Host ''
        Write-Host 'Últimas líneas de logs\vigilante.log:'
        Get-Content $registro -Tail 5 -Encoding UTF8 | ForEach-Object { Write-Host "  $_" }
    }
}

switch ($Accion) {
    'instalar' {
        Assert-Administrador
        if (-not (Test-Path $jar)) {
            Write-Host "No se encuentra $jar." -ForegroundColor Red
            exit 1
        }
        if (-not (Test-Path (Join-Path $carpeta 'config\application.properties'))) {
            Write-Host 'Falta config\application.properties con el token del bot.' -ForegroundColor Red
            exit 1
        }
        if (@(Get-BotProcess).Count -gt 0 -and -not (Get-Tarea)) {
            Write-Host 'El bot ya está en marcha en una ventana (run.bat). Ciérrala y vuelve a ejecutar la instalación:' `
                -ForegroundColor Red
            Write-Host 'Telegram no admite dos copias del mismo bot a la vez.' -ForegroundColor Red
            exit 1
        }
        Stop-Bot
        $accionTarea = New-ScheduledTaskAction -Execute 'powershell.exe' -WorkingDirectory $carpeta `
            -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$vigilante`""
        # Al arrancar el equipo y, además, cada 5 minutos: si el vigilante ya está en marcha no se abre otro.
        $alArrancar = New-ScheduledTaskTrigger -AtStartup
        $cadaCinco = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
            -RepetitionInterval (New-TimeSpan -Minutes 5)
        # Con la cuenta actual, sin guardar su contraseña y aunque nadie haya iniciado sesión.
        $usuario = [Security.Principal.WindowsIdentity]::GetCurrent().Name
        $principal = New-ScheduledTaskPrincipal -UserId $usuario -LogonType S4U -RunLevel Limited
        $ajustes = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
            -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew `
            -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1)
        Register-ScheduledTask -TaskName $nombre -Description 'Bot de Telegram Vista Vial (cámaras e incidencias de tráfico).' `
            -Action $accionTarea -Trigger @($alArrancar, $cadaCinco) -Principal $principal -Settings $ajustes -Force | Out-Null
        Start-ScheduledTask -TaskName $nombre
        Write-Host 'Tarea "Vista Vial" instalada. El bot se está arrancando sin ventana.' -ForegroundColor Green
        Write-Host 'Funcionará siempre que el equipo esté encendido, aunque nadie inicie sesión.'
        Start-Sleep -Seconds 20
        Show-Estado
        Show-AvisoSuspension
    }
    'desinstalar' {
        Assert-Administrador
        Stop-Bot
        if (Get-Tarea) { Unregister-ScheduledTask -TaskName $nombre -Confirm:$false }
        Write-Host 'Tarea "Vista Vial" eliminada y bot detenido. Puedes seguir usándolo con run.bat.' -ForegroundColor Green
    }
    'detener' {
        Assert-Administrador
        # Se deshabilita la tarea: si no, la comprobación de cada 5 minutos lo volvería a arrancar.
        if (Get-Tarea) { Disable-ScheduledTask -TaskName $nombre | Out-Null }
        Stop-Bot
        Write-Host 'Bot detenido. No volverá a arrancar (ni al reiniciar el equipo) hasta: servicio.ps1 iniciar' `
            -ForegroundColor Yellow
    }
    'iniciar' {
        Assert-Administrador
        if (-not (Get-Tarea)) {
            Write-Host 'La tarea no está instalada: usa servicio.ps1 instalar' -ForegroundColor Red
            exit 1
        }
        Enable-ScheduledTask -TaskName $nombre | Out-Null
        Start-ScheduledTask -TaskName $nombre
        Start-Sleep -Seconds 20
        Show-Estado
    }
    'estado' {
        Show-Estado
    }
}
