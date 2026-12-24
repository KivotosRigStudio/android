#requires -Version 7.0
param(
    [ValidateSet('All','Player','Host','Prepare')][string]$Step='All',
    [ValidateSet('arm64-v8a','x86_64','universal')][string]$Abi='arm64-v8a',
    [Parameter(Mandatory)][string]$Editor,
    [Parameter(Mandatory)][string]$Sdk,
    [string]$Gradle,
    [switch]$Offline
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$legacy=Split-Path $root
$pc=Join-Path $root 'KivotosNative'
$out=Join-Path $root 'builds\Android'
$player=Join-Path $out 'Player'
$hostProject=Join-Path $root 'Android'
$android=Join-Path (Split-Path $Editor) 'Data\PlaybackEngines\AndroidPlayer'
$export=Join-Path $out 'UnityExport'
$log=Join-Path $out 'Unity.log'
$priorHome=$env:ANDROID_HOME
$priorJava=$env:JAVA_HOME
$priorExport=$env:KIVOTOS_UNITY_EXPORT
$priorAbi=$env:KIVOTOS_ABI
$priorCache=$env:GRADLE_RO_DEP_CACHE
$extra=@()
if($Offline){$extra+='--offline'}
function Copy-StudioSource([string]$From,[string]$To) {
    $src=Get-Item -LiteralPath $From
    if(!(Test-Path -LiteralPath $To) -or (Get-Item -LiteralPath $To).LastWriteTimeUtc -ne $src.LastWriteTimeUtc){
        Copy-Item -LiteralPath $From -Destination $To -Force
    }
}
try {
    $env:JAVA_HOME=Join-Path $android 'OpenJDK'
    $env:KIVOTOS_UNITY_EXPORT=$export
    $env:KIVOTOS_ABI=$Abi
    if($Step -ne 'Host'){
        foreach($path in $Editor,"$android\SDK\platforms\android-36\android.jar","$android\NDK\source.properties","$env:JAVA_HOME\bin\java.exe"){
            if(!(Test-Path -LiteralPath $path)){throw "缺少构建组件 $path"}
        }
        foreach($dir in 'Assets\Shared','Assets\Resources','Assets\Editor','Packages','ProjectSettings'){
            New-Item -ItemType Directory -Path "$player\$dir" -Force | Out-Null
        }
        Copy-StudioSource "$pc\ProjectSettings\ProjectVersion.txt" "$player\ProjectSettings\ProjectVersion.txt"
        $manifest=Get-Content -LiteralPath "$pc\Packages\manifest.json" -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
        foreach($module in 'androidjni','unitywebrequest','unitywebrequestaudio'){
            $manifest.dependencies["com.unity.modules.$module"]='1.0.0'
        }
        $manifest | ConvertTo-Json | Set-Content -LiteralPath "$player\Packages\manifest.json" -Encoding utf8
        @('-define:KRS_MOBILE','-unsafe') | Set-Content -LiteralPath "$player\Assets\csc.rsp" -Encoding utf8
        foreach($name in 'StudioPlayer','StudioLibrary','RigCast','NativeMotion','NativeFollower','NativeAudio','NativeActionAudio','MotionCues','DynamicStrand','MouthAtlas','AnimatedTint','TrainRoofDay','StudioCue','FrameOutput'){
            Copy-StudioSource "$pc\Assets\Scripts\$name.cs" "$player\Assets\Shared\$name.cs"
        }
        foreach($file in Get-ChildItem "$pc\Assets\Shaders" -Filter '*.shader'){
            Copy-StudioSource $file.FullName "$player\Assets\Resources\$($file.Name)"
        }
        Copy-StudioSource "$pc\Assets\Editor\NativePipeline.cs" "$player\Assets\Editor\NativePipeline.cs"
        Copy-StudioSource "$legacy\unity-player\Assets\link.xml" "$player\Assets\link.xml"
        foreach($file in Get-ChildItem "$hostProject\Unity" -Recurse -File){
            $to=Join-Path "$player\Assets" ([IO.Path]::GetRelativePath("$hostProject\Unity",$file.FullName))
            New-Item -ItemType Directory -Path (Split-Path $to) -Force | Out-Null
            Copy-StudioSource $file.FullName $to
        }
        if($Step -eq 'Prepare'){return}
        $env:ANDROID_HOME=Join-Path $android 'SDK'
        $options=@('-batchmode','-quit','-projectPath',('"'+$player+'"'),'-buildTarget','Android',
            '-executeMethod','MobileBuild.Export','-logFile',('"'+$log+'"'))
        $process=Start-Process -FilePath $Editor -ArgumentList $options -WindowStyle Hidden -PassThru
        $process.WaitForExit()
        if($process.ExitCode){Get-Content $log -Tail 35; throw "Unity 导出失败 $log"}
        $cli=Join-Path $android 'Tools\gradle\lib\gradle-gradle-cli-main-9.3.1.jar'
        & "$env:JAVA_HOME\bin\java.exe" -classpath $cli org.gradle.launcher.GradleMain @extra -p $export -I "$legacy\android\publish-unity.gradle" :unityLibrary:publishStudioPlayerPublicationToStudioRepository
        if($LASTEXITCODE){throw "Unity AAR 构建失败 ($LASTEXITCODE)"}
        if($Step -eq 'Player'){return}
    }
    if(!$Gradle){
        $Gradle=(Get-Item "$HOME\.gradle\wrapper\dists\gradle-8.14.3-bin\*\gradle-8.14.3\bin\gradle.bat" | Select-Object -First 1).FullName
    }
    $env:ANDROID_HOME=$Sdk
    $env:GRADLE_RO_DEP_CACHE="$HOME\.gradle\caches"
    & $Gradle @extra -g "$out\Gradle" -p $hostProject "-PstudioAbi=$Abi" assembleRelease
    if($LASTEXITCODE){throw "Android 宿主构建失败 ($LASTEXITCODE)"}
    $suffix=if($Abi -eq 'arm64-v8a'){'arm64'}else{$Abi}
    $apk=Join-Path $out "KivotosRigStudio-Android-$suffix.apk"
    $file=Get-Item "$hostProject\build\outputs\apk\release\*-release.apk"
    Copy-Item -LiteralPath $file.FullName -Destination $apk -Force
    Get-Item -LiteralPath $apk | Select-Object FullName,Length
} finally {
    $env:ANDROID_HOME=$priorHome
    $env:JAVA_HOME=$priorJava
    $env:KIVOTOS_UNITY_EXPORT=$priorExport
    $env:KIVOTOS_ABI=$priorAbi
    $env:GRADLE_RO_DEP_CACHE=$priorCache
}
