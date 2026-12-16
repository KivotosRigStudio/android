param(
    [Parameter(Mandatory)][string]$EditorPath
)
$ErrorActionPreference = 'Stop'
$editor = Get-Item -LiteralPath $EditorPath
$android = Join-Path $editor.DirectoryName 'Data/PlaybackEngines/AndroidPlayer'
$project = (Get-Item -LiteralPath (Join-Path $PSScriptRoot '../unity-player')).FullName
$export = Join-Path $PSScriptRoot 'unity-export'
$gradle = Join-Path $android 'Tools/gradle/lib/gradle-gradle-cli-main-9.3.1.jar'
$java = Join-Path $android 'OpenJDK/bin/java.exe'
$publish = Join-Path $PSScriptRoot 'publish-unity.gradle'
$priorExport = $env:KIVOTOS_UNITY_EXPORT
$priorSdk = $env:ANDROID_HOME
try {
    $env:KIVOTOS_UNITY_EXPORT = $export
    $env:ANDROID_HOME = Join-Path $android 'SDK'
    $log = Join-Path $PSScriptRoot 'unity-export.log'
    $arguments = @('-batchmode', '-quit', '-projectPath', ('"' + $project + '"'),
        '-buildTarget', 'Android', '-executeMethod', 'Kivotos.Editor.AndroidExport.Build',
        '-logFile', ('"' + $log + '"'))
    $process = Start-Process -FilePath $editor.FullName -ArgumentList $arguments -WindowStyle Hidden -PassThru
    $process.WaitForExit()
    if ($process.ExitCode) { throw "Unity export failed. See $log" }

    & $java -classpath $gradle org.gradle.launcher.GradleMain -p $export -I $publish :unityLibrary:publishStudioPlayerPublicationToStudioRepository
    if ($LASTEXITCODE) { throw "Unity player publication failed ($LASTEXITCODE)" }
    Get-Item -LiteralPath (Join-Path $export 'host-maven/io/github/kivotos/player/unity-player/0.5/unity-player-0.5.aar')
} finally {
    $env:ANDROID_HOME = $priorSdk
    $env:KIVOTOS_UNITY_EXPORT = $priorExport
}
