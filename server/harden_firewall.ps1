<#
Restricts inbound access to the PCRemote server port to the home LAN only.

Must be run from an elevated (Administrator) PowerShell window - modifying
firewall rules requires privileges this project otherwise never needs, and
running it through the WSL-to-Windows process bridge fails with Access
Denied regardless of the invoking account (see README, WSL/Windows gotchas).

What it does:
  1. The auto-created Windows Firewall rules for the Python interpreter
     default to allowing inbound on BOTH Private and Public network
     profiles - meaning the server's port would be reachable by anyone else
     on any public/untrusted Wi-Fi this machine ever joins, not just at
     home. This restricts those rules to Private only.
  2. Adds a dedicated rule for the server's port specifically, restricted to
     the home subnet, as a second layer independent of the token check.

Edit $HomeSubnet below if your home LAN isn't 192.168.1.0/24.
#>

$HomeSubnet = "192.168.1.0/24"
$ServerPort = 5757

Write-Output "--- Restricting existing Python app rules to the Private profile ---"
Get-NetFirewallRule -DisplayName "Python" | Set-NetFirewallRule -Profile Private
Get-NetFirewallRule -DisplayName "Python" | Select-Object DisplayName, Profile

Write-Output "--- Removing any pre-existing PCRemote-specific rule (idempotent) ---"
Get-NetFirewallRule -DisplayName "PCRemote server (LAN only)" -ErrorAction SilentlyContinue | Remove-NetFirewallRule

Write-Output "--- Adding a tightly-scoped rule for the PCRemote server port ---"
$pythonwPath = (Get-Command pythonw -ErrorAction SilentlyContinue).Source
if (-not $pythonwPath) {
    Write-Error "pythonw not found on PATH - install Python or adjust this script."
    exit 1
}

New-NetFirewallRule `
  -DisplayName "PCRemote server (LAN only)" `
  -Direction Inbound `
  -Action Allow `
  -Protocol TCP `
  -LocalPort $ServerPort `
  -Profile Private `
  -RemoteAddress $HomeSubnet `
  -Program $pythonwPath | Out-Null

Get-NetFirewallRule -DisplayName "PCRemote server (LAN only)" | Select-Object DisplayName, Direction, Action, Profile
Get-NetFirewallRule -DisplayName "PCRemote server (LAN only)" | Get-NetFirewallAddressFilter | Select-Object RemoteAddress
