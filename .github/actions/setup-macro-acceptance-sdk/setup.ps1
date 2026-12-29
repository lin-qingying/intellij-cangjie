param(
    [Parameter(Mandatory)][string] $ArchiveDirectory,
    [Parameter(Mandatory)][string] $InstallDirectory
)
$ErrorActionPreference = 'Stop'

# 真实宏验收固定官方 Windows SDK 身份，缓存也必须重新验 SHA，不能将缺少组件算成跳过。
if (-not $IsWindows) { throw '真实 Windows 宏验收要求 Windows runner。' }
$sdk = Get-Content -LiteralPath "$PSScriptRoot/sdk.json" -Encoding UTF8 | ConvertFrom-Json
if ($sdk.sha256 -notmatch '^[a-f0-9]{64}$') { throw 'SDK manifest SHA-256 非法。' }
New-Item -ItemType Directory -Path $ArchiveDirectory -Force | Out-Null
$archive = Join-Path $ArchiveDirectory $sdk.package
$candidate = $archive
if (-not (Test-Path -LiteralPath $archive -PathType Leaf)) {
    $candidate = "$archive.download"
    Invoke-WebRequest -Uri $sdk.url -OutFile $candidate
}
$actualSha = (Get-FileHash -LiteralPath $candidate -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actualSha -ne $sdk.sha256) { throw "SDK 摘要不匹配：expected=$($sdk.sha256), actual=$actualSha" }
if ($candidate -ne $archive) { Move-Item -LiteralPath $candidate -Destination $archive }
if ((Test-Path -LiteralPath $InstallDirectory) -and (Get-ChildItem -LiteralPath $InstallDirectory -Force | Select-Object -First 1)) {
    throw "SDK 安装目录必须为空：$InstallDirectory"
}
Expand-Archive -LiteralPath $archive -DestinationPath $InstallDirectory
$sdkHome = (Resolve-Path -LiteralPath (Join-Path $InstallDirectory $sdk.home)).Path
foreach ($relative in @('bin/cjc.exe', 'tools/bin/LSPMacroServer.exe', 'tools/bin/cjpm.exe', "$($sdk.stdlib)/std/std.core.cjo", $sdk.macroRuntime)) {
    if (-not (Test-Path -LiteralPath (Join-Path $sdkHome $relative) -PathType Leaf)) { throw "SDK 缺少组件：$relative" }
}
$compilerOutput = & (Join-Path $sdkHome 'bin/cjc.exe') --version 2>&1
if ($LASTEXITCODE -ne 0) { throw "SDK 编译器启动失败：$compilerOutput" }
$compilerIdentity = [regex]::Match(($compilerOutput -join "\n"), 'Cangjie Compiler:\s*([0-9]+\.[0-9]+\.[0-9]+)')
if (-not $compilerIdentity.Success -or $compilerIdentity.Groups[1].Value -ne $sdk.version) { throw "SDK 编译器版本不匹配：$compilerOutput" }

# 仅向当前 CI job 导出测试输入，不修改用户或系统环境。
$environmentLines = @(
    "CANGJIE_HOME=$sdkHome",
    "CANGJIE_SDK_VERSION=$($sdk.version)",
    "CANGJIE_SDK_SHA256=$actualSha"
)
$environmentLines | Out-File -LiteralPath $env:GITHUB_ENV -Encoding utf8 -Append
Write-Host "真实 Windows SDK 验收通过：version=$($sdk.version), sha256=$actualSha, home=$sdkHome"
