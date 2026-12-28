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

  ; 4. Install & start DUO Secure Desktop Helper Service (enables viewing & unlocking Windows Login/Lock Screen from Android)
  nsExec::ExecToLog 'powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "New-Item -ItemType Directory -Path \"C:\ProgramData\DUO\" -Force | Out-Null; sc.exe stop DUOSecureDesktopSvc | Out-Null; Start-Sleep -Milliseconds 400; Copy-Item -Path \"$INSTDIR\resources\secure-desktop\duo-secure-desktop.exe\" -Destination \"C:\ProgramData\DUO\duo-secure-desktop.exe\" -Force; sc.exe delete DUOSecureDesktopSvc | Out-Null; Start-Sleep -Milliseconds 300; sc.exe create DUOSecureDesktopSvc binPath= \"\\\"C:\ProgramData\DUO\duo-secure-desktop.exe\\\" --service\" start= auto DisplayName= \"DUO Secure Desktop Helper\" | Out-Null; sc.exe failure DUOSecureDesktopSvc reset= 86400 actions= restart/3000/restart/3000/restart/5000 | Out-Null; sc.exe start DUOSecureDesktopSvc | Out-Null"'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'sc.exe stop DUOSecureDesktopSvc'
  nsExec::ExecToLog 'sc.exe delete DUOSecureDesktopSvc'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Iroh P2P QUIC (UDP 19849)"'
!macroend
