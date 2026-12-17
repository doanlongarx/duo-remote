!macro customInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (TCP)" dir=in action=allow protocol=TCP localport=19840,19845 profile=any'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="DUO Remote Desktop Hub (UDP)" dir=in action=allow protocol=UDP localport=19842 profile=any'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (TCP)"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="DUO Remote Desktop Hub (UDP)"'
!macroend
