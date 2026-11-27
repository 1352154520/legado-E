$ErrorActionPreference = 'Stop'
# Run after :app:compileAppDebugUnitTestKotlin. Stage compiled classes to avoid
# Gradle's Windows test-worker classpath issue with a Chinese workspace path.
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$stage = Join-Path $env:LOCALAPPDATA 'CodexBuildTools/backup-retention-tests'
$classes = Join-Path $stage 'io/legado/app/help/storage'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
Copy-Item (Join-Path $repo 'app/build/tmp/kotlin-classes/appDebug/io/legado/app/help/storage/BackupRetention*.class') $classes -Force
Copy-Item (Join-Path $repo 'app/build/tmp/kotlin-classes/appDebugUnitTest/io/legado/app/help/storage/BackupRetentionTest*.class') $classes -Force
$cache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
$jars = @(
    Get-ChildItem (Join-Path $cache 'junit/junit/4.13.2') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
    Get-ChildItem (Join-Path $cache 'org.hamcrest/hamcrest-core') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
    Get-ChildItem (Join-Path $cache 'org.jetbrains.kotlin/kotlin-stdlib') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
)
$javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'C:/Program Files/Android/Android Studio/jbr/bin/java.exe' }
& $javaBin -cp ((@($stage) + $jars) -join [IO.Path]::PathSeparator) org.junit.runner.JUnitCore io.legado.app.help.storage.BackupRetentionTest
if ($LASTEXITCODE -ne 0) { throw 'Backup retention tests failed' }
