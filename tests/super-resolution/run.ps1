$ErrorActionPreference = 'Stop'
# Compile with :app:compileAppDebugUnitTestKotlin first. Use the desktop JNI runtime
# only for this host test; the app uses the Android AAR at the same pinned version.
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$stage = Join-Path $env:LOCALAPPDATA 'CodexBuildTools/super-resolution-tests'
$classes = Join-Path $stage 'io/legado/app/help/manga'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
Copy-Item (Join-Path $repo 'app/build/tmp/kotlin-classes/appDebug/io/legado/app/help/manga/SuperResolutionTiles*.class') $classes -Force
Copy-Item (Join-Path $repo 'app/build/tmp/kotlin-classes/appDebug/io/legado/app/help/manga/SuperResolutionModel*.class') $classes -Force
Copy-Item (Join-Path $repo 'app/build/tmp/kotlin-classes/appDebugUnitTest/io/legado/app/help/manga/SuperResolutionTest*.class') $classes -Force
$runtimeJar = Join-Path $stage 'onnxruntime-1.22.0.jar'
if (!(Test-Path -LiteralPath $runtimeJar)) {
    Invoke-WebRequest -Uri 'https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.22.0/onnxruntime-1.22.0.jar' -OutFile $runtimeJar
}
if ((Get-FileHash -LiteralPath $runtimeJar -Algorithm SHA256).Hash -ne '41BB3B51B6A2E489CD39F538D5A1C74E4333845AB1CCAD63E752B6F19EBEEE45') {
    throw 'Desktop ONNX Runtime checksum mismatch'
}
$cache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
$jars = @(
    $runtimeJar
    Get-ChildItem (Join-Path $cache 'junit/junit/4.13.2') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
    Get-ChildItem (Join-Path $cache 'org.hamcrest/hamcrest-core') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
    Get-ChildItem (Join-Path $cache 'org.jetbrains.kotlin/kotlin-stdlib') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
)
$jdk17 = Get-ChildItem -LiteralPath (Join-Path $env:LOCALAPPDATA 'CodexBuildTools/jdk17') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
$javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } elseif ($jdk17) { Join-Path $jdk17.FullName 'bin/java.exe' } else { 'java.exe' }
$model = Join-Path $repo 'app/src/main/assets/super_resolution/realesr-animevideov3-x2.onnx'
& $javaBin "-Dsr.model=$model" -cp ((@($stage) + $jars) -join [IO.Path]::PathSeparator) org.junit.runner.JUnitCore io.legado.app.help.manga.SuperResolutionTest
if ($LASTEXITCODE -ne 0) { throw 'Super resolution regression tests failed' }
