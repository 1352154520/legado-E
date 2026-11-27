$ErrorActionPreference = 'Stop'
# Run :app:compileAppDebugUnitTestKotlin first. Stage classes outside the Chinese
# workspace path to avoid the Windows Gradle test-worker classpath limitation.
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$stage = Join-Path $env:LOCALAPPDATA 'CodexBuildTools/per-book-local-tests'
$patterns = @{
    'appDebug/io/legado/app/utils/ByteRangeReader*.class' = 'io/legado/app/utils'
    'appDebug/io/legado/app/data/entities/Book*.class' = 'io/legado/app/data/entities'
    'appDebug/io/legado/app/data/entities/BaseBook*.class' = 'io/legado/app/data/entities'
    'appDebug/io/legado/app/model/analyzeRule/RuleDataInterface*.class' = 'io/legado/app/model/analyzeRule'
    'appDebugUnitTest/io/legado/app/utils/ByteRangeReaderTest*.class' = 'io/legado/app/utils'
    'appDebugUnitTest/io/legado/app/help/config/PerBookReadConfigTest*.class' = 'io/legado/app/help/config'
}
foreach ($pattern in $patterns.Keys) {
    $target = Join-Path $stage $patterns[$pattern]
    New-Item -ItemType Directory -Path $target -Force | Out-Null
    Copy-Item (Join-Path $repo "app/build/tmp/kotlin-classes/$pattern") $target -Force
}
$cache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
$jars = @()
foreach ($module in @('junit/junit/4.13.2', 'org.hamcrest/hamcrest-core', 'org.jetbrains.kotlin/kotlin-stdlib', 'com.google.code.gson/gson')) {
    $jars += Get-ChildItem (Join-Path $cache $module) -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
}
$jars += Join-Path $env:LOCALAPPDATA 'Android/Sdk/platforms/android-36/android.jar'
$jdk = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'CodexBuildTools/jdk17') -Directory | Select-Object -First 1
$java = Join-Path $jdk.FullName 'bin/java.exe'
# Desktop JDK module access only; Android's java.time is not module-encapsulated.
& $java '--add-opens=java.base/java.time=ALL-UNNAMED' -cp ((@($stage) + $jars) -join [IO.Path]::PathSeparator) org.junit.runner.JUnitCore io.legado.app.utils.ByteRangeReaderTest io.legado.app.help.config.PerBookReadConfigTest
if ($LASTEXITCODE -ne 0) { throw 'Per-book settings / local byte-range tests failed' }
