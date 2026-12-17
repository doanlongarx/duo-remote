!macro customInstall
  ; 1. Open Windows Defender Firewall cleanly for DUO LAN / Wi-Fi Direct / Mesh
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (TCP)" dir=in action=allow protocol=TCP localport=19840,19845 profile=any'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (UDP)" dir=in action=allow protocol=UDP localport=19842 profile=any'

  ; 2. Install signed Windows Indirect Virtual Display Driver (spacedesk-style Monitor #2/#3/#N)
  nsExec::ExecToLog 'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$INSTDIR\resources\vdd\install-vdd.ps1" -Action install -Count 2'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
!macroend
