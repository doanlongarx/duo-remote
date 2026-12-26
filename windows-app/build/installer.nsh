!macro customInstall
  ; 1. Open Windows Defender Firewall cleanly for DUO LAN / Wi-Fi Direct / Mesh / Iroh P2P QUIC
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Iroh P2P QUIC (UDP 19849)"'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (TCP)" dir=in action=allow protocol=TCP localport=19840,19845 profile=any'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (UDP)" dir=in action=allow protocol=UDP localport=19842 profile=any'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Iroh P2P QUIC (UDP 19849)" dir=in action=allow protocol=UDP localport=19849 profile=any'

  ; 2. Auto-optimize Windows RDP 60fps + GPU Hardware H.264 (NVENC/QSV/VCE) on Windows Pro/Enterprise
  nsExec::ExecToLog 'powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "Set-ItemProperty -Path \"HKLM:\SYSTEM\CurrentControlSet\Control\Terminal Server\WinStations\" -Name \"DWMFRAMEINTERVAL\" -Value 15 -Type DWord -Force; New-Item -Path \"HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services\" -Force | Out-Null; Set-ItemProperty -Path \"HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services\" -Name \"AVCHardwareEncodePreferred\" -Value 1 -Type DWord -Force; Set-ItemProperty -Path \"HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services\" -Name \"bEnumerateHWBeforeSW\" -Value 1 -Type DWord -Force; Set-ItemProperty -Path \"HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services\" -Name \"fEnableVirtualizedGraphics\" -Value 1 -Type DWord -Force; Set-ItemProperty -Path \"HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services\" -Name \"AVC444ModePreferred\" -Value 0 -Type DWord -Force"'

  ; 3. Install signed Windows Indirect Virtual Display Driver (spacedesk-style Monitor #2/#3/#N)
  nsExec::ExecToLog 'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$INSTDIR\resources\vdd\install-vdd.ps1" -Action install -Count 2'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Iroh P2P QUIC (UDP 19849)"'
!macroend
