#Requires -Version 7.0
param([Parameter(Mandatory)][string]$SigningKey,[string]$AndroidSdk=$env:ANDROID_HOME,[switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'Prepare-MultilingualModel.ps1')
if ((Get-ChildItem -Directory (Join-Path $PSScriptRoot "src/main/assets/models") | Where-Object Name -ne "sensevoice")) { throw "Unexpected additional recognition model" }
& (Join-Path $PSScriptRoot '.sdk/tools/Package-Plugin.ps1') -ProjectRoot $PSScriptRoot -SigningKey $SigningKey -AndroidSdk $AndroidSdk -SkipBuild:$SkipBuild
