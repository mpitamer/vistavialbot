# Vista Vial - vigilante del bot en Windows.
#
# Arranca el bot sin ventana y, si se detiene por cualquier motivo, lo vuelve a arrancar a los 30 segundos.
# Lo ejecuta la tarea programada "Vista Vial", que se instala con: windows\servicio.ps1 instalar
# No hace falta abrirlo a mano. Deja constancia de cada arranque y parada en logs\vigilante.log; los registros del
# propio bot siguen en logs\vistavialbot.log.

param(
    # Carpeta del bot (la que contiene vistavialbot.jar). Por defecto, la carpeta superior a la de este script.
    [string]$Carpeta = (Split-Path -Parent $PSScriptRoot),
    # Espera antes de volver a arrancar el bot tras una parada.
    [int]$EsperaSegundos = 30,
    # Número máximo de arranques (0 = sin límite). Solo para pruebas.
    [int]$MaxArranques = 0
)

$ErrorActionPreference = 'Stop'
$jar = Join-Path $Carpeta 'vistavialbot.jar'
$logs = Join-Path $Carpeta 'logs'
New-Item -ItemType Directory -Force -Path $logs | Out-Null
$registro = Join-Path $logs 'vigilante.log'

function Write-Registro([string]$Texto) {
    $linea = '{0:yyyy-MM-dd HH:mm:ss} {1}' -f (Get-Date), $Texto
    Add-Content -Path $registro -Value $linea -Encoding UTF8
}

# Java incluido en la carpeta (paquete portable) o, si no, el del sistema; como en run.bat.
function Find-Java {
    $incluido = Join-Path $Carpeta 'runtime\bin\java.exe'
    if (Test-Path $incluido) { return $incluido }
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        return Join-Path $env:JAVA_HOME 'bin\java.exe'
    }
    $sistema = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($sistema) { return $sistema.Source }
    return $null
}

# Si el registro del vigilante crece demasiado (años de funcionamiento), se guarda el anterior y se empieza otro.
if ((Test-Path $registro) -and (Get-Item $registro).Length -gt 1MB) {
    Move-Item -Force $registro (Join-Path $logs 'vigilante.anterior.log')
}

Write-Registro "Vigilante en marcha (carpeta: $Carpeta)."
$arranques = 0
while ($true) {
    $java = Find-Java
    if (-not $java) {
        Write-Registro 'No se encuentra Java: instala Java 21 o superior, o usa el paquete portable. Reintento en 5 min.'
        Start-Sleep -Seconds 300
        continue
    }
    if (-not (Test-Path $jar)) {
        Write-Registro "No se encuentra $jar. Reintento en 5 min."
        Start-Sleep -Seconds 300
        continue
    }
    $arranques++
    Write-Registro "Arrancando el bot (arranque $arranques, $java)."
    $inicio = Get-Date
    # La ruta completa del jar en la línea de órdenes permite a servicio.ps1 reconocer este proceso al detenerlo.
    $errores = Join-Path $logs 'vigilante-errores.log'
    $proceso = Start-Process -FilePath $java -WorkingDirectory $Carpeta -NoNewWindow -PassThru -Wait `
        -ArgumentList @('-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-jar', "`"$jar`"") `
        -RedirectStandardError $errores
    # Start-Process sobrescribe el fichero en cada arranque: lo que el bot escribió se pasa al registro.
    $salida = Get-Content -Path $errores -Raw -ErrorAction SilentlyContinue
    if ($salida) { Write-Registro ("Salida de errores del arranque {0}:`r`n{1}" -f $arranques, $salida.TrimEnd()) }
    $minutos = [int]((Get-Date) - $inicio).TotalMinutes
    Write-Registro ("El bot se ha detenido (código {0}, tras {1} min). Se vuelve a arrancar en {2} s." -f `
        $proceso.ExitCode, $minutos, $EsperaSegundos)
    if ($MaxArranques -gt 0 -and $arranques -ge $MaxArranques) { break }
    Start-Sleep -Seconds $EsperaSegundos
}
