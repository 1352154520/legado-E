param([string[]]$ArchivePaths = @())
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$javaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { 'C:\Program Files\Android\Android Studio\jbr\bin' }
$output = Join-Path ([IO.Path]::GetTempPath()) ('legado-zip64-classes-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $output | Out-Null
try {
    $sources = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'stubs') -Recurse -Filter '*.java' | ForEach-Object FullName)
    $zipSource = Join-Path $repo 'modules/book/src/main/java/me/ag2s/epublib/util/zip'
    $sources += @('AndroidZipEntry.java', 'AndroidZipFile.java', 'ZipConstants.java', 'ZipException.java') | ForEach-Object { Join-Path $zipSource $_ }
    $sources += Join-Path $PSScriptRoot 'Zip64Regression.java'
    $epubSources = Join-Path $repo 'modules/book/src/main/java'
    $gradleCache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
    $supportJars = @(
        Get-ChildItem -LiteralPath (Join-Path $gradleCache 'net.sf.kxml/kxml2') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
        Get-ChildItem -LiteralPath (Join-Path $gradleCache 'org.jetbrains.kotlin/kotlin-stdlib') -Recurse -Filter '*.jar' | Select-Object -First 1 -ExpandProperty FullName
    )
    $classpath = $supportJars -join [IO.Path]::PathSeparator
    & (Join-Path $javaBin 'javac.exe') -encoding UTF-8 -cp $classpath -sourcepath $epubSources -d $output @sources
    if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
    $heap = if ($ArchivePaths.Count) { '-Xmx512m' } else { '-Xmx128m' }
    & (Join-Path $javaBin 'java.exe') $heap -cp ($output + [IO.Path]::PathSeparator + $classpath) Zip64Regression @ArchivePaths
    if ($LASTEXITCODE -ne 0) { throw 'Regression tests failed' }
} finally {
    # Only remove the uniquely created test output under the OS temporary directory.
    if ([IO.Path]::GetFullPath($output).StartsWith([IO.Path]::GetFullPath([IO.Path]::GetTempPath()))) {
        Remove-Item -LiteralPath $output -Recurse -Force
    }
}
