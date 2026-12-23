# Stick Rissa: piccolo server locale, funziona con il PowerShell gia' presente in Windows.
# Serve solo i file del gioco elencati qui sotto, nient'altro del PC.
param([int]$Port = 8080, [switch]$NoBrowser)
$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot 'gioco'
$files = @{
  '/'                     = @('index.html', 'text/html; charset=utf-8')
  '/index.html'           = @('index.html', 'text/html; charset=utf-8')
  '/sw.js'                = @('sw.js', 'text/javascript; charset=utf-8')
  '/manifest.webmanifest' = @('manifest.webmanifest', 'application/manifest+json')
  '/icon-192.png'         = @('icon-192.png', 'image/png')
  '/icon-512.png'         = @('icon-512.png', 'image/png')
}
if (-not (Test-Path (Join-Path $root 'index.html'))) {
  Write-Host 'Manca la cartella "gioco". Estrai prima tutto lo zip, poi riprova.' -ForegroundColor Red
  exit 1
}

# prima porta libera tra $Port e $Port+9
$listener = $null
for ($p = $Port; $p -lt $Port + 10; $p++) {
  try {
    $l = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Any, $p)
    $l.ExclusiveAddressUse = $true
    $l.Start(); $listener = $l; $Port = $p; break
  } catch { }
}
if (-not $listener) { Write-Host 'Nessuna porta libera.' -ForegroundColor Red; exit 1 }

# indirizzo del PC nella rete di casa (la connessione UDP non spedisce nulla)
$ip = 'localhost'
try {
  $u = New-Object System.Net.Sockets.UdpClient
  $u.Connect('8.8.8.8', 53)
  $ip = $u.Client.LocalEndPoint.Address.ToString()
  $u.Close()
} catch { }
$url = "http://${ip}:$Port/"

Write-Host ''
Write-Host '  STICK RISSA - server acceso' -ForegroundColor Green
Write-Host ''
Write-Host "  Apri qui (PC e telefoni sullo stesso Wi-Fi):  $url" -ForegroundColor Yellow
Write-Host '  Se Windows chiede il permesso, premi "Consenti" sulle reti private.'
Write-Host '  Per spegnere: chiudi questa finestra.'
Write-Host ''
if (-not $NoBrowser) { try { Start-Process $url } catch { } }

function Send-Reply($client, [string]$request) {
  $status = '404 Not Found'; $type = 'text/plain; charset=utf-8'
  $body = [Text.Encoding]::UTF8.GetBytes('Non trovato')
  $parts = ($request -split "`r?`n")[0] -split ' '
  $method = $parts[0]
  if ($method -ne 'GET' -and $method -ne 'HEAD') {
    $status = '405 Method Not Allowed'
  } elseif ($parts.Count -ge 2) {
    $path = ($parts[1] -split '\?')[0]
    if ($files.ContainsKey($path)) {
      $status = '200 OK'; $type = $files[$path][1]
      $body = [IO.File]::ReadAllBytes((Join-Path $root $files[$path][0]))
    }
  }
  $head = "HTTP/1.1 $status`r`nContent-Type: $type`r`nContent-Length: $($body.Length)`r`nCache-Control: no-cache`r`nX-Content-Type-Options: nosniff`r`nConnection: close`r`n`r`n"
  $h = [Text.Encoding]::ASCII.GetBytes($head)
  $s = $client.GetStream()
  $s.Write($h, 0, $h.Length)
  if ($method -ne 'HEAD') { $s.Write($body, 0, $body.Length) }
  $s.Flush()
}

# I browser aprono anche connessioni vuote: restano in lista senza bloccare le altre.
$pending = New-Object System.Collections.ArrayList
$buf = New-Object byte[] 8192
try {
  while ($true) {
    while ($listener.Pending()) {
      $c = $listener.AcceptTcpClient(); $c.SendTimeout = 5000
      [void]$pending.Add(@{ c = $c; text = ''; t = [DateTime]::UtcNow })
    }
    foreach ($x in @($pending)) {
      $done = $false
      try {
        if ($x.c.Client.Available -gt 0) {
          $n = $x.c.GetStream().Read($buf, 0, $buf.Length)
          $x.text += [Text.Encoding]::ASCII.GetString($buf, 0, $n)
        }
        if ($x.text.Contains("`r`n`r`n")) { Send-Reply $x.c $x.text; $done = $true }
        elseif ($x.text.Length -gt 32768 -or ([DateTime]::UtcNow - $x.t).TotalSeconds -gt 10) { $done = $true }
      } catch { $done = $true }
      if ($done) { $x.c.Close(); $pending.Remove($x) }
    }
    Start-Sleep -Milliseconds 15
  }
} finally { $listener.Stop() }
