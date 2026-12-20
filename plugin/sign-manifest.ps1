#Requires -Version 7.0
param([Parameter(Mandatory)][string]$Zip, [int]$Minimum=1210009)
$ErrorActionPreference='Stop'
$path=(Resolve-Path -LiteralPath $Zip).Path
$zipFile=[IO.Compression.ZipFile]::OpenRead($path)
try {
    $reader=[IO.StreamReader]::new($zipFile.GetEntry('plugin.json').Open())
    $meta=$reader.ReadToEnd() | ConvertFrom-Json
    $reader.Dispose()
} finally { $zipFile.Dispose() }
$info=Get-Item -LiteralPath $path
if ($meta.id -cne 'tun' -or $meta.api -ne 1 -or $meta.abi -cne 'arm64-v8a' -or
    $info.Name -cne "AGH-Mihomo-$($meta.version)-arm64.zip" -or
    $meta.version -notmatch '^\d{1,5}\.\d{1,5}\.\d{1,5}$' -or $info.Length -gt 48MB) { throw 'Unsupported plugin' }
$m=[ordered]@{id='tun';name='Mihomo';version=$meta.version;api=1;abi='arm64-v8a';core=$meta.core;file=$info.Name;
    sha256=(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant();size=$info.Length;minModuleVersionCode=$Minimum}
$payload=[Text.Encoding]::UTF8.GetBytes(($m.Values -join [char]10))
$rsa=[security.cryptography.RSACng]::new([security.cryptography.CngKey]::Open('Ceromis.AdGuard.Tun.Manifest.v1'))
try {
    $public=[Convert]::ToBase64String($rsa.ExportSubjectPublicKeyInfo())
    $source=Join-Path $PSScriptRoot '../app/app/src/main/java/com/adguardhome/android/TunManifest.kt'
    if (!(Get-Content -LiteralPath $source -Raw).Contains($public)) {throw 'Signing key does not match verifier'}
    $m.signature=[Convert]::ToBase64String($rsa.SignData($payload,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1))
} finally { $rsa.Dispose() }
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'manifest.json'), ($m | ConvertTo-Json).Replace([string][char]13,"") + [char]10)
