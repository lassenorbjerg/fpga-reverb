$names = 'Bell','Chiptune','Organ','Piano'
New-Item -ItemType Directory -Force vivado/bitstreams | Out-Null
$names | ForEach-Object {
  Start-Process cmd -ArgumentList "/c vivado -mode batch -nojournal -log vivado/bitstreams/$_.log -source scripts/build_all.tcl -tclargs $_" -NoNewWindow -PassThru
} | Wait-Process


generated/100msStutter.v generated/125msStutter250msComb.v generated/250msStutter250msComb.v generated/250msStutter500msComb.v generated/500msStutter250msComb.v
