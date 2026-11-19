[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"

function Read-SecretValue([string]$Prompt) {
    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

Write-Host "配置 CallPulse 发版所需的用户级环境变量。"
Write-Host "输入内容不会回显，也不会写入命令历史。留空将取消。"
Write-Host ""

$token = Read-SecretValue "GITEE_TOKEN"
$storePassword = Read-SecretValue "RELEASE_STORE_PASSWORD"
$keyAlias = Read-Host -Prompt "RELEASE_KEY_ALIAS"
$keyPassword = Read-SecretValue "RELEASE_KEY_PASSWORD"

$values = [ordered]@{
    GITEE_TOKEN = $token
    RELEASE_STORE_PASSWORD = $storePassword
    RELEASE_KEY_ALIAS = $keyAlias
    RELEASE_KEY_PASSWORD = $keyPassword
}

foreach ($entry in $values.GetEnumerator()) {
    if ([string]::IsNullOrWhiteSpace($entry.Value)) {
        throw "未填写 $($entry.Key)，已取消，未修改任何环境变量。"
    }
}

foreach ($entry in $values.GetEnumerator()) {
    [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, "User")
    Write-Host "已设置 $($entry.Key)"
}

Write-Host ""
Write-Host "完成。请完全退出并重新打开 OpenCode，新会话才能读到这些变量。"
Write-Host "然后执行："
Write-Host '  .\scripts\release.ps1 -VersionName 1.3.0 -VersionCode 4 -ReleaseNotes "..."'
