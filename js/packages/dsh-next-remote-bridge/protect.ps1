param([ValidateSet('read','write')][string]$Mode)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$data = [Convert]::FromBase64String([Console]::In.ReadToEnd())
$scope = [Security.Cryptography.DataProtectionScope]::CurrentUser
if ($Mode -eq 'write') {
    $result = [Security.Cryptography.ProtectedData]::Protect($data, $null, $scope)
} else {
    $result = [Security.Cryptography.ProtectedData]::Unprotect($data, $null, $scope)
}
[Console]::Write([Convert]::ToBase64String($result))