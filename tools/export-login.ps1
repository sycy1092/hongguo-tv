# 把电脑版已登录的会话导成一段可粘贴的码，供手机版「从电脑导入登录」使用。
#
# 用法（在装了电脑版的这台机器上）：
#   powershell -ExecutionPolicy Bypass -File tools\export-login.ps1            # 打印到屏幕
#   powershell -ExecutionPolicy Bypass -File tools\export-login.ps1 -Clipboard # 直接进剪贴板
#
# 说明：
#   * 只读电脑版的账号存储（%APPDATA%\红果桌面\account-session.dpapi），
#     解密用 Windows DPAPI（当前用户），不落任何明文文件。
#   * 生成的码里就是登录态（cookie/token），等同密码：不要发到群里、不要贴到公开地方。
#   * 码用 URL-safe Base64，避免粘贴时被输入法或聊天工具改坏。
param(
    [string]$Session = (Join-Path $env:APPDATA '红果桌面\account-session.dpapi'),
    [switch]$Clipboard
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $Session)) {
    throw "找不到电脑版登录态：$Session（先在电脑版登录一次）"
}

$bytes = [System.IO.File]::ReadAllBytes($Session)
if ($bytes.Length -lt 16 -or [System.Text.Encoding]::ASCII.GetString($bytes[0..3]) -ne 'HGV1') {
    throw "文件格式不认识（不是电脑版的 HGV1 账号存储）"
}

Add-Type -AssemblyName System.Security
$blob = $bytes[4..($bytes.Length - 1)]
$plain = [System.Security.Cryptography.ProtectedData]::Unprotect($blob, $null, 'CurrentUser')
$data = [System.Text.Encoding]::UTF8.GetString($plain) | ConvertFrom-Json

if (-not $data.cookie -and -not $data.token) {
    throw "电脑版当前没有登录（cookie 和 token 都是空的）"
}

$payload = [ordered]@{
    v      = 1
    cookie = [string]$data.cookie
    token  = [string]$data.token
    uid    = [string]$data.uid
    name   = [string]$data.user_name
}
$json = ($payload | ConvertTo-Json -Compress)
$rawBytes = [System.Text.Encoding]::UTF8.GetBytes($json)
# 先 gzip 再 base64：登录码从 ~1200 字符压到 ~640，粘贴/手抄都短一半。
$buffer = New-Object System.IO.MemoryStream
$gzip = New-Object System.IO.Compression.GZipStream($buffer, [System.IO.Compression.CompressionMode]::Compress)
$gzip.Write($rawBytes, 0, $rawBytes.Length)
$gzip.Close()
$code = [Convert]::ToBase64String($buffer.ToArray())
$code = $code.Replace('+', '-').Replace('/', '_').TrimEnd('=')

if ($Clipboard) {
    Set-Clipboard -Value $code
    Write-Host "登录码已复制到剪贴板（$($code.Length) 个字符）。到手机版 → 我的 → 从电脑导入登录，粘贴即可。"
} else {
    Write-Output $code
}
