# Vista Vial - regenera src/main/resources/municipios.tsv (lista de municipios para «/cerca Getafe»).
#
# Descarga la relación oficial de municipios del INE y, de Wikidata (dominio público), sus coordenadas, habitantes y
# nombres en otras lenguas; después los combina. Conviene hacerlo una vez al año, cuando el INE publica la relación
# del 1 de enero (cambia el año en $Anio). Desde la carpeta del proyecto:
#   powershell -ExecutionPolicy Bypass -File tools\municipios\descargar.ps1
# Necesita Python 3.

param(
    # Carpeta de trabajo para las descargas: por defecto, una nueva en cada ejecución, para no mezclar nunca ficheros de
    # una ejecución anterior.
    [string]$Dir = (Join-Path $env:TEMP ('vistavial-municipios-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))),
    # Año de la relación de municipios del INE (dos cifras).
    [string]$Anio = '26'
)
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = 'Tls12'
New-Item -ItemType Directory -Force -Path $Dir | Out-Null
# Si se indica una carpeta ya usada, se borran los resultados intermedios de antes.
Remove-Item -Path (Join-Path $Dir '*.csv'), (Join-Path $Dir 'ine.tsv') -ErrorAction SilentlyContinue
$proyecto = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

$xlsx = Join-Path $Dir "diccionario$Anio.xlsx"
Invoke-WebRequest -Uri "https://www.ine.es/daco/daco42/codmun/diccionario$Anio.xlsx" -OutFile $xlsx `
    -UserAgent 'Mozilla/5.0' -UseBasicParsing -TimeoutSec 60
python -I (Join-Path $PSScriptRoot 'leer_ine.py') $xlsx (Join-Path $Dir 'ine.tsv')
if ($LASTEXITCODE -ne 0) { throw "No se pudo leer la relación del INE (código $LASTEXITCODE)" }

function Invoke-Sparql([string]$Query, [string]$File) {
    for ($i = 1; $i -le 3; $i++) {
        try {
            $r = Invoke-WebRequest -Uri 'https://query.wikidata.org/sparql' -Method Post -Body @{ query = $Query } `
                -Headers @{ Accept = 'text/csv' } -UserAgent 'VistaVial-data-script/1.0' -UseBasicParsing -TimeoutSec 120
            [IO.File]::WriteAllBytes((Join-Path $Dir $File), $r.RawContentStream.ToArray())
            Write-Host "$File : $($r.RawContentLength) bytes"
            return
        } catch {
            Write-Host "$File intento $i : $($_.Exception.Message)"
            Start-Sleep -Seconds 10
        }
    }
    throw "No se pudo descargar $File"
}

Invoke-Sparql @'
SELECT ?m ?ine ?coord WHERE {
  ?m wdt:P772 ?ine ; wdt:P625 ?coord . FILTER(STRLEN(?ine) = 5)
}
'@ 'base.csv'

Invoke-Sparql @'
SELECT ?m ?lang ?label WHERE {
  ?m wdt:P772 ?ine ; rdfs:label ?label . FILTER(STRLEN(?ine) = 5)
  BIND(LANG(?label) AS ?lang)
  FILTER(?lang IN ("es", "ca", "eu", "gl", "oc", "ast", "an"))
}
'@ 'labels.csv'

Invoke-Sparql @'
SELECT ?m ?official WHERE {
  ?m wdt:P772 ?ine ; wdt:P1448 ?official . FILTER(STRLEN(?ine) = 5)
}
'@ 'official.csv'

Invoke-Sparql @'
SELECT ?m WHERE {
  ?m wdt:P772 ?ine ; wdt:P576 ?end . FILTER(STRLEN(?ine) = 5)
}
'@ 'dissolved.csv'

Invoke-Sparql @'
SELECT ?m (MAX(?p) AS ?population) WHERE {
  ?m wdt:P772 ?ine ; wdt:P1082 ?p . FILTER(STRLEN(?ine) = 5)
} GROUP BY ?m
'@ 'population.csv'

$destino = Join-Path $proyecto 'src\main\resources\municipios.tsv'
# generar.py comprueba la lista antes de sustituir el fichero: si falla, el anterior queda intacto.
python -I (Join-Path $PSScriptRoot 'generar.py') $Dir $destino
if ($LASTEXITCODE -ne 0) { throw "La lista no se ha actualizado: generar.py terminó con el código $LASTEXITCODE" }
Write-Host "Lista actualizada: $destino. Revisa los cambios y pasa las pruebas (mvn verify)."
