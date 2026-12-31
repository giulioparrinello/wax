<#
  Builds Wax without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
  -Sdk: a folder with jdk\ (JDK 17) and android\ (build-tools 34.0.0, platforms\android-28).
  The images come from render\encode.py --android android\assets
#>
param(
    [Parameter(Mandatory)][string]$Sdk,
    [string]$Out = "$env:TEMP\wax-build",
    # Keep this key: with a different one, updates do not install over the old version. Created if missing.
    [string]$KeyStore,
    [string]$KeyPass = 'wax-local'
)
$ErrorActionPreference = 'Continue'
$Here = $PSScriptRoot
$Root = Split-Path $Here
if (-not $KeyStore) { $KeyStore = "$Here\wax.keystore" }      # not as a default above: there the folder can still be empty
$BT   = "$Sdk\android\build-tools\34.0.0"
$Jar  = "$Sdk\android\platforms\android-28\android.jar"
$env:JAVA_HOME = "$Sdk\jdk"
$env:Path = "$Sdk\jdk\bin;$env:Path"

function Step($name, [scriptblock]$cmd) {
    Write-Host "== $name"
    & $cmd
    if ($LASTEXITCODE -ne 0) { Write-Host "FAILED: $name"; exit 1 }
}
foreach ($p in @("$BT\aapt2.exe", $Jar, "$Sdk\jdk\bin\javac.exe", "$Here\assets\arm.bin")) {
    if (-not (Test-Path $p)) { Write-Host "Missing $p"; exit 1 }
}
if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
New-Item -ItemType Directory -Force "$Out\gen", "$Out\classes", "$Out\dex", "$Out\assets" | Out-Null
# all in one folder: aapt2 on Windows mistakes subfolders of assets
Copy-Item "$Here\assets\*", "$Root\shaders\*", "$Root\web\options.json", "$Root\web\sky.png", "$Root\web\rain.png", "$Root\web\phone.html", "$Root\web\sounds\*.ogg", "$Root\web\fonts\Archivo.ttf", "$Root\web\fonts\OFL.txt" "$Out\assets"

Step 'resources' { & "$BT\aapt2.exe" compile --dir "$Here\res" -o "$Out\res.zip" }
Step 'link' {
    & "$BT\aapt2.exe" link -I $Jar --manifest "$Here\AndroidManifest.xml" --min-sdk-version 24 --target-sdk-version 28 -0 ogg `
        -A "$Out\assets" --java "$Out\gen" -o "$Out\unsigned.apk" "$Out\res.zip"
}
$src = @(Get-ChildItem -Recurse "$Here\src", "$Out\gen" -Filter *.java | ForEach-Object { $_.FullName })
Step 'javac' {
    & "$Sdk\jdk\bin\javac.exe" -source 8 -target 8 -encoding UTF-8 -Xlint:-options -nowarn `
        -bootclasspath "$Jar;$BT\core-lambda-stubs.jar" -d "$Out\classes" $src
}
Step 'jar' { & "$Sdk\jdk\bin\jar.exe" cf "$Out\classes.jar" -C "$Out\classes" . }
Step 'd8' { & "$BT\d8.bat" --release --min-api 24 --lib $Jar --output "$Out\dex" "$Out\classes.jar" }
Push-Location "$Out\dex"
Step 'dex into apk' { & "$BT\aapt.exe" add "$Out\unsigned.apk" classes.dex | Out-Null }
Pop-Location
Step 'zipalign' { & "$BT\zipalign.exe" -f -p 4 "$Out\unsigned.apk" "$Out\aligned.apk" }
if (-not (Test-Path $KeyStore)) {
    Step 'new signing key' {
        & "$Sdk\jdk\bin\keytool.exe" -genkeypair -keystore $KeyStore -storepass $KeyPass -keypass $KeyPass `
            -alias wax -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Wax' | Out-Null
    }
}
Step 'sign' { & "$BT\apksigner.bat" sign --ks $KeyStore --ks-pass "pass:$KeyPass" --key-pass "pass:$KeyPass" --out "$Root\apk\wax.apk" "$Out\aligned.apk" }
$size = [math]::Round((Get-Item "$Root\apk\wax.apk").Length / 1MB, 1)
Write-Host "OK: $Root\apk\wax.apk ($size MB)"
