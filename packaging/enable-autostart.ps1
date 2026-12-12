param(
    [string]$Launcher = (Join-Path $env:LOCALAPPDATA 'ArgusAcademy\ArgusAcademy.exe')
)
$ErrorActionPreference = 'Stop'
$Launcher = (Resolve-Path -LiteralPath $Launcher).Path
$action = New-ScheduledTaskAction -Execute $Launcher -Argument '--background'
$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName 'Argus Academy' -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force | Out-Null
Start-Process -FilePath $Launcher
