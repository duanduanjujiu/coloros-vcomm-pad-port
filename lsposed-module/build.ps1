param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$BuildTools = $env:BUILD_TOOLS,
    [string]$AndroidJar = $env:ANDROID_JAR
)
$ErrorActionPreference = 'Stop'
if (-not $Jdk) { throw 'Set JAVA_HOME (JDK 11+) or pass -Jdk' }
if (-not $BuildTools) { throw 'Set BUILD_TOOLS (Android build-tools dir) or pass -BuildTools' }
if (-not $AndroidJar) { throw 'Set ANDROID_JAR (android.jar) or pass -AndroidJar' }
$mod = Split-Path -Parent $MyInvocation.MyCommand.Path
$classes = Join-Path $mod 'classes'
$dexOut  = Join-Path $mod 'dex_out'
New-Item -ItemType Directory -Force -Path $classes, $dexOut | Out-Null
$ks = Join-Path $mod 'debug.keystore'
if (-not (Test-Path $ks)) {
    & "$Jdk\bin\keytool.exe" -genkeypair -keystore $ks -storepass android -keypass android -alias k -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=debug'
    if ($LASTEXITCODE -ne 0) { exit 1 }
}
# compile
$src = Join-Path $mod 'src\com\mcode\onetfeat\Hook.java'
$srcDetail = Join-Path $mod 'src\com\mcode\onetfeat\HostDetail.java'
$srcControl = Join-Path $mod 'src\com\mcode\onetfeat\LinkerOnetControl.java'
# the module needs the Xposed API jar (de.robv.android.xposed.*) on the classpath.
# Download api82.jar or provide -XposedApi.
if (-not $env:XPOSED_API) { throw 'Set XPOSED_API to XposedBridgeApi jar (e.g. api-82.jar)' }
if (Test-Path (Join-Path $classes 'com')) { Remove-Item -Recurse -Force (Join-Path $classes 'com') }
& "$Jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$classes;$env:XPOSED_API;$AndroidJar" -d $classes $src $srcDetail $srcControl
if ($LASTEXITCODE -ne 0) { exit 1 }
& "$Jdk\bin\jar.exe" cf (Join-Path $mod 'mod.jar') -C $classes com/mcode
if ($LASTEXITCODE -ne 0) { exit 1 }
# prepare base apk from AndroidManifest.xml + assets/xposed_init (binary xml required; use aapt2)
$unsigned = Join-Path $mod 'unsigned.apk'
& "$BuildTools\aapt2.exe" link -o $unsigned -I $AndroidJar --manifest (Join-Path $mod 'AndroidManifest.xml') -A (Join-Path $mod 'assets') --min-sdk-version 28 --target-sdk-version 28
if ($LASTEXITCODE -ne 0) { exit 1 }
& "$BuildTools\d8.bat" --lib $AndroidJar --min-api 28 --output $dexOut (Join-Path $mod 'mod.jar')
if ($LASTEXITCODE -ne 0) { exit 1 }
python (Join-Path $mod 'adddex.py')
if ($LASTEXITCODE -ne 0) { exit 1 }
& "$BuildTools\zipalign.exe" -f 4 (Join-Path $mod 'unsigned2.apk') (Join-Path $mod 'aligned.apk')
if ($LASTEXITCODE -ne 0) { exit 1 }
& "$BuildTools\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --ks-key-alias k --out (Join-Path $mod 'onetfeat.apk') (Join-Path $mod 'aligned.apk')
if ($LASTEXITCODE -ne 0) { exit 1 }
'BUILD OK'
