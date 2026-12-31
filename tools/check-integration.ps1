param([string]$Target = 'develop', [switch]$Publish, [string]$BuildRecord,
      [string]$Manifest = (Join-Path $PSScriptRoot '../../../协作.md'))
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot
$plan = Get-Content -LiteralPath $Manifest -Encoding UTF8
$releaseCheck = $Publish -or $BuildRecord
function Read-IntegrationGit {
    $result = & git -C $repo -c core.quotePath=false @args
    if ($LASTEXITCODE) { throw "Git 查询失败 $args" }
    $result
}
function Resolve-IntegrationCommit([string]$ref) {
    Read-IntegrationGit rev-parse --verify --end-of-options "$ref^{commit}"
}
$commit = Resolve-IntegrationCommit $Target
$develop = Resolve-IntegrationCommit 'refs/heads/develop'
$issues = [Collections.Generic.List[string]]::new()
$deliveries = @{}
$shared = @{}
$branches = @{}
Write-Host "检查 $Target → $commit"
if (Read-IntegrationGit status --porcelain) { $issues.Add('当前工作树有未提交修改') }
if ((Read-IntegrationGit merge-base $develop $commit) -ne $develop) { $issues.Add('未完整继承当前 develop') }

# The active table is the only list of tasks for this release.
$start = [array]::IndexOf($plan, '## 当前任务')
$end = [array]::IndexOf($plan, '## 协作约定')
if ($start -lt 0 -or $end -le $start) { throw '找不到当前任务表' }
$lines = @($plan[($start+1)..($end-1)] | Where-Object { $_.Trim() })
if ($lines.Count -lt 3 -or $lines[0] -ne '| 任务 | 负责人 | 分支 | 基线 | 交付 | 状态 | 范围与验收 | 关键检查 |' -or $lines[1] -ne '|---|---|---|---|---|---|---|---|') { throw '任务表为空或表头已变更' }
foreach ($line in ($lines | Select-Object -Skip 2)) {
    $fields = $line.Trim().Trim('|').Split('|').Trim()
    if ($fields.Count -ne 8 -or $fields -contains '') { throw "任务行格式有误 $line" }
    $name, $owner, $branch, $base, $sha, $state, $scope, $checks = $fields
    if ($state -in '暂缓','独立') { Write-Host "[$state] $name  $scope"; continue }
    if ($branches.ContainsKey($branch)) { throw "分支重复登记 $branch" }
    $branches[$branch] = $true
    if ($state -eq '开发中' -and !$releaseCheck) { Write-Warning "[开发中] $name 尚未交付"; continue }
    if ($state -notin '待集成','已集成','续作中' -or $sha -notmatch '^[a-f0-9]{8,40}$') {
        $issues.Add("$name 尚未交付或状态有误 ($state)"); continue
    }
    $tip = Resolve-IntegrationCommit "refs/heads/$branch"
    $delivery = Resolve-IntegrationCommit $sha
    $from = Resolve-IntegrationCommit $base
    if ((Read-IntegrationGit merge-base $from $delivery) -ne $from) { $issues.Add("$name 基线不属于交付历史") }
    $tree = Read-IntegrationGit for-each-ref '--format=%(worktreepath)' "refs/heads/$branch"
    if (!$tree -or !(Test-Path -LiteralPath $tree)) { throw "$name 找不到工作树 $branch" }
    $dirty = @(Read-IntegrationGit -C $tree status --porcelain)
    if ($state -eq '续作中' -and !$releaseCheck) {
        Write-Warning "$name 只核对已验 $sha，续作未验，禁止联合打包。分支 $tip，未提交 $($dirty.Count) 项"
    } else {
        if ($tip -ne $delivery) { $issues.Add("$name 交付后分支有变化，登记 $sha，实际 $tip") }
        if ($dirty) { $issues.Add("$name 有未提交修改 $tree") }
    }
    $missing = Read-IntegrationGit rev-list --count "$commit..$delivery"
    if ([int]$missing) {
        $patches = @(Read-IntegrationGit cherry $commit $delivery)
        if ($patches.Count -and !($patches -match '^\+')) {
            $issues.Add("$name 补丁等效，但 $sha 不是祖先，需核对合并结果")
        } else { $issues.Add("$name 缺 $missing 个提交，需包含 $sha") }
    }
    else { Write-Host "[包含] $name $sha" }
    if ($releaseCheck -and $state -ne '已集成') { $issues.Add("$name $state，待主集成确认") }
    if ($checks -ne '-') {
        foreach ($check in $checks.Split('；')) {
            $path, $literal = $check -split '=', 2
            if (!$path -or !$literal) { throw "关键检查格式有误 $check" }
            & git -C $repo grep -F -q -e $literal $commit -- $path
            if ($LASTEXITCODE) { $issues.Add("$name 缺少关键内容 $check") }
        }
    }
    # Compare only work since divergence. Earlier changes shared by both tips are inherited.
    foreach ($other in $deliveries.Keys) {
        $common = Read-IntegrationGit merge-base $delivery $other
        if ($common -eq $delivery -or $common -eq $other) { continue }
        $paths = @(Read-IntegrationGit diff --name-only $common $other)
        foreach ($path in (Read-IntegrationGit diff --name-only $common $delivery)) {
            if ($paths -ccontains $path) { $shared[$path] += @($deliveries[$other], $name) }
        }
    }
    $deliveries[$delivery] = $name
}
if (!$deliveries.Count) { $issues.Add('没有纳入本轮的交付') }
foreach ($path in ($shared.Keys | Sort-Object)) {
    Write-Host "[共同修改] $path  $(($shared[$path] | Sort-Object -Unique) -join '、')"
}
if ($releaseCheck) {
    if ($commit -ne $develop -or $plan -cnotcontains "联合已验 $commit") { $issues.Add('目标必须与已验记录及 develop 一致') }
    if ($Publish -and $commit -ne (Resolve-IntegrationCommit HEAD)) { $issues.Add('打包工作树 HEAD 不一致') }
}
if ($BuildRecord) {
    $record = Get-Content -LiteralPath $BuildRecord -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($record.integrationVerified -isnot [bool] -or !$record.integrationVerified) { $issues.Add('构建记录未标明已通过联合检查') }
    if ($record.source.commit -ne $commit -or $record.source.dirty -isnot [bool] -or $record.source.dirty) { $issues.Add('构建记录的提交不一致或源码不干净') }
    $apk = Join-Path (Split-Path (Resolve-Path -LiteralPath $BuildRecord).Path) $record.apk.file
    if (!(Test-Path -LiteralPath $apk -PathType Leaf) -or (Get-FileHash -LiteralPath $apk).Hash -ne $record.apk.sha256) { $issues.Add('APK 缺失或 SHA-256 不一致') }
}
if ($issues.Count) { throw ("集成检查未通过" + [Environment]::NewLine + ($issues -join [Environment]::NewLine)) }
Write-Host "集成检查通过，共 $($branches.Count) 项。"
