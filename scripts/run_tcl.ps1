$names = '100msStutter','125msStutter250msComb','250msStutter250msComb','250msStutter500msComb','500msStutter250msComb'
New-Item -ItemType Directory -Force vivado/bitstreams | Out-Null
$names | ForEach-Object {
  Start-Process cmd -ArgumentList "/c vivado -mode batch -nojournal -log vivado/bitstreams/$_.log -source scripts/build_all.tcl -tclargs $_" -NoNewWindow -PassThru
} | Wait-Process


