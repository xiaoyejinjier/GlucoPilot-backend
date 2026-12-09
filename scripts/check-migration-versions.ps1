# 迁移版本号查重（推之前跑一次，10 行 SQL 不用起 Maven）
#
# 为什么需要它：Flyway 遇到两个同号迁移会直接拒绝启动（Found more than one
# migration with version N），而这个错误只在「两个分支各自新增了同号迁移、合并到
# main 之后」才出现——本地单测、自己的分支都是绿的，CI 才红。
# 本仓到 2026-12-09 为止已经因为撞号红过 4 次（V24/V37/V78/V122/V123/V128）。
#
# 用法：
#   pwsh -File scripts/check-migration-versions.ps1
#   # 有重复时退出码 1，可以直接挂到 pre-push hook

$ErrorActionPreference = 'Stop'
$dir = Join-Path $PSScriptRoot '..\glucopilot-business\src\main\resources\db\migration'

$files = Get-ChildItem -Path $dir -Filter 'V*.sql' -File
$dups = $files |
    ForEach-Object {
        if ($_.Name -match '^V(\d+)__') {
            [pscustomobject]@{ Version = [int]$matches[1]; Name = $_.Name }
        }
    } |
    Group-Object Version |
    Where-Object { $_.Count -gt 1 }

if ($dups.Count -eq 0) {
    $max = ($files | ForEach-Object { if ($_.Name -match '^V(\d+)__') { [int]$matches[1] } } | Measure-Object -Maximum).Maximum
    Write-Host "OK：$($files.Count) 个迁移文件，无重复版本号（最大 V$max）"
    exit 0
}

Write-Host '重复的迁移版本号（Flyway 会拒绝启动）：'
foreach ($d in $dups) {
    Write-Host ("  V{0}：" -f $d.Name)
    $d.Group | ForEach-Object { Write-Host ("    - {0}" -f $_.Name) }
}
Write-Host ''
Write-Host '处理方式：保留已经应用到数据库的那一个，把未应用的那个改成当前最大号 +1'
Write-Host '（可查 flyway_schema_history 确认哪个真的应用过；已发布到 main 的迁移号不要再改）'
exit 1
