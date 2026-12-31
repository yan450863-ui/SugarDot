$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
[Windows.Forms.Application]::EnableVisualStyles()

$ink = [Drawing.Color]::FromArgb(32, 43, 63)
$muted = [Drawing.Color]::FromArgb(82, 97, 118)
$blue = [Drawing.Color]::FromArgb(41, 86, 188)
$paper = [Drawing.Color]::FromArgb(243, 246, 252)
$form = [Windows.Forms.Form]::new()
$form.Text = 'SugarDot · 手机配对'
$form.StartPosition = 'CenterScreen'
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false
$form.BackColor = $paper
$form.ForeColor = $ink
$form.Font = [Drawing.Font]::new('Microsoft YaHei UI', 10)
$form.ClientSize = [Drawing.Size]::new(492, 612)
$strong = [Drawing.Font]::new($form.Font, [Drawing.FontStyle]::Bold)
$heading = [Drawing.Font]::new($form.Font.FontFamily, 14, [Drawing.FontStyle]::Bold)
$tips = [Windows.Forms.ToolTip]::new()

function Add-PairControl($parent, $type, $label, $left, $top, $width, $height) {
    $item = New-Object "System.Windows.Forms.$type"
    $item.SetBounds($left, $top, $width, $height)
    $item.Text = $label
    if ($type -eq 'Button') {
        $item.FlatStyle = 'Flat'
        $item.FlatAppearance.BorderSize = 0
        $item.BackColor = $paper
        $item.ForeColor = $blue
        $item.Cursor = [Windows.Forms.Cursors]::Hand
    } elseif ($type -eq 'Label') {
        $item.UseMnemonic = $false
        $item.TextAlign = 'MiddleLeft'
    }
    $parent.Controls.Add($item)
    return $item
}

$tabs = Add-PairControl $form TabControl '' 16 14 460 582
$tabs.SizeMode = 'Fixed'
$tabs.ItemSize = [Drawing.Size]::new(222, 38)
$mine = [Windows.Forms.TabPage]::new('我的设备')
$add = [Windows.Forms.TabPage]::new('添加手机')
foreach ($page in @($mine, $add)) {
    $page.BackColor = [Drawing.Color]::White
    [void]$tabs.TabPages.Add($page)
}
$tabs.SelectedTab = $mine
$title = Add-PairControl $mine Label '正在读取设备…' 20 12 410 36
$title.Font = $heading
$devices = Add-PairControl $mine ListBox '' 22 60 408 101
$devices.AccessibleName = '已配对手机和连接状态'
$devices.BorderStyle = 'None'
$devices.BackColor = $paper
$devices.IntegralHeight = $false
$devices.HorizontalScrollbar = $true
$empty = Add-PairControl $mine Label '用手机上的糖点扫码，连接这台电脑。' 22 60 408 45
$empty.TextAlign = 'MiddleCenter'
$addFirst = Add-PairControl $mine Button '添加手机' 151 116 150 40
$addFirst.BackColor = $blue
$addFirst.ForeColor = [Drawing.Color]::White
$addFirst.Add_Click({ $tabs.SelectedTab = $add })
$summary = Add-PairControl $mine Label '' 22 164 408 52
$summary.ForeColor = $ink
$actions = Add-PairControl $mine FlowLayoutPanel '' 22 216 418 126
$actions.WrapContents = $true
$actions.AutoScroll = $true
$folders = Add-PairControl $actions Button '全部文件夹' 0 0 132 35
$tips.SetToolTip($folders, '开启可浏览本机磁盘，关闭仍可打开默认文件夹及子目录的文件。')
$folders.Add_Click({ Send-PairChange 'folders' ($script:snapshot.allFolders -notcontains (Get-PairDevice)) })
$terminal = Add-PairControl $actions Button '开启 SSH' 0 0 132 35
$tips.SetToolTip($terminal, '手机 PowerShell · 自动使用配对信息，关闭即断开终端')
$remote = Add-PairControl $actions Button '允许远程协作' 0 0 132 35
$tips.SetToolTip($remote, '仅限此设备。开启后请在局域网连接一次，跨网时自动使用加密中继。')
$remote.Add_Click({
    $enable = $script:snapshot.remote -notcontains (Get-PairDevice)
    $question = if ($enable) { '允许这台手机通过加密中继使用已授权功能？开启后请先在局域网重新连接一次。' } else { '' }
    Send-PairChange 'remote' $enable '' $question '允许远程协作'
})
$share = Add-PairControl $actions Button '共享对话' 0 0 132 35
$allShare = Add-PairControl $actions Button '共享全部对话' 0 0 132 35
$codexSessions = Add-PairControl $actions Button '共享全部对话' 0 0 132 35
$codexSessions.Add_Click({
    $enable = $script:snapshot.sharedAll -notcontains (Get-PairDevice)
    $question = if ($enable) { '允许这台手机查看并续聊所有项目的未归档 Codex 对话？' } else { '' }
    Send-PairChange 'sessions' $enable '' $question '共享全部对话'
})
$completeShare = Add-PairControl $actions Button '补全共享' 0 0 132 35
$tips.SetToolTip($completeShare, '为原有对话共享补上权限切换，文件授权不变')
$files = Add-PairControl $actions Button '文件共享' 0 0 132 35
$tips.SetToolTip($files, '同时控制浏览、预览、下载和上传，保留原目录范围。旧设备仅浏览时，关闭再开启可允许收发。')
$files.Add_Click({ Send-PairChange 'files' ($script:snapshot.previews -notcontains (Get-PairDevice)) })
$coop = Add-PairControl $actions Button '允许协作' 0 0 132 35
$disconnect = Add-PairControl $actions Button '断开' 0 0 132 35
$remove = Add-PairControl $actions Button '移除' 0 0 132 35
$remove.ForeColor = [Drawing.Color]::FromArgb(174, 49, 55)
$remove.BackColor = [Drawing.Color]::FromArgb(255, 241, 241)
$context = Add-PairControl $mine Panel '' 22 345 408 122
$context.BackColor = $paper
$folderTitle = Add-PairControl $context Label '默认项目文件夹' 12 5 252 28
$folderTitle.Font = $strong
$choose = Add-PairControl $context Button '切换文件夹' 280 3 120 32
$folder = Add-PairControl $context Label '' 12 35 384 26
$folder.AutoEllipsis = $true
$folderHint = Add-PairControl $context Label '' 12 62 384 55
$folderHint.ForeColor = $muted
$status = Add-PairControl $mine Label '' 22 472 408 52
$status.ForeColor = $blue

$addTitle = Add-PairControl $add Label '只给自己的手机扫码' 20 8 412 36
$addTitle.Font = $heading
$addHint = Add-PairControl $add Label '' 22 46 408 50
$addHint.ForeColor = $muted
$warning = Add-PairControl $add Label '重要  扫码即可获得访问权限。请勿截图、转发或向他人展示二维码。' 22 101 408 58
$warning.BackColor = [Drawing.Color]::FromArgb(255, 243, 219)
$warning.ForeColor = [Drawing.Color]::FromArgb(135, 68, 12)
$warning.Padding = [Windows.Forms.Padding]::new(10, 0, 10, 0)
$warning.Font = $strong
$picture = Add-PairControl $add PictureBox '' 70 162 312 312
$picture.SizeMode = 'CenterImage'
$picture.AccessibleName = '本人手机配对二维码，五分钟内有效'
$pairStatus = Add-PairControl $add Label '正在读取配对信息…' 22 477 272 52
$pairStatus.ForeColor = $muted
$refresh = Add-PairControl $add Button '刷新配对码' 302 484 128 38
$refresh.Enabled = $false
$refresh.Add_Click({ [Console]::WriteLine('refresh') })

$script:snapshot = $null
$script:updating = $false
$script:expires = 0
$script:noticeUntil = [DateTime]::MinValue
$actions.Visible = $false
$context.Visible = $false
$devices.Visible = $false
$empty.Visible = $false
$addFirst.Visible = $false

function Get-PairDevice {
    $index = $devices.SelectedIndex
    if ($index -ge 0 -and $index -lt $script:snapshot.devices.Count) {
        return $script:snapshot.devices[$index]
    }
}

function Get-PairLabel($id) {
    $model = $script:snapshot.names.$id
    if (!$model) { $model = '手机' }
    return "$model · $($id.Substring([Math]::Max(0,$id.Length-6)).ToUpperInvariant())"
}

function Update-PairDevice {
    if ($script:updating -or !$script:snapshot) { return }
    $state = $script:snapshot
    $device = Get-PairDevice
    $desktop = !$state.filesOnly -and !$state.coopOnly
    $dsh = $desktop -and !$state.fixedRoot
    $controlled = $state.controls -contains $device
    $cooperating = $state.cooperation -contains $device
    $all = $state.sharedAll -contains $device
    $sharing = $all -or $state.shared -contains $device
    $actions.Visible = [bool]$device
    $preview = $state.previews -contains $device
    $files.Visible = $desktop -and ($state.fixedRoot -or $sharing)
    $files.Enabled = [bool]$state.filesEnabled
    $files.Text = if (!$state.filesEnabled) { '首页已关闭共享' } elseif (!$preview) { '文件共享：关' } elseif ($state.uploads -contains $device) { '文件共享：开' } else { '文件共享：只读' }
    $folders.Visible = $desktop -and $preview
    $folders.Text = if ($state.allFolders -contains $device) { '全部文件夹：开' } else { '全部文件夹：关' }
    $remote.Text = if ($state.remote -contains $device) { '关闭远程协作' } else { '允许远程协作' }
    $terminal.Visible = $desktop
    $terminal.Text = if ($state.terminals -contains $device) { '关闭 SSH' } else { '开启 SSH' }
    $share.Visible = $desktop
    $allShare.Visible = $dsh -or ($desktop -and $controlled)
    $codexSessions.Visible = $desktop -and $state.fixedRoot
    $codexSessions.Text = if ($all) { '仅共享项目对话' } else { '共享全部对话' }
    $completeShare.Visible = $dsh -and $sharing -and !$controlled
    $coop.Visible = $desktop
    $disconnect.Visible = $dsh -and $state.online -contains $device
    $coop.Text = if ($cooperating) { '停用协作' } else { '允许协作' }
    $context.Top = if (!$device) { 247 } elseif ($desktop) { 345 } else { 302 }
    if (!$device) {
        $summary.Text = '已配对的手机可直接重连，无需重复扫码。'
        return
    }
    if ($state.coopOnly -or $state.filesOnly) {
        $summary.Text = $addHint.Text
        return
    }
    $features = @()
    if ($dsh) {
        $share.Text = if ($sharing) { '停止共享' } else { '共享对话' }
        $allShare.Text = '共享全部对话'
        $allShare.Visible = !$all
        if ($all) { $features += '全部未归档对话' }
        elseif ($sharing) { $features += '项目对话' }
        else { $features += '未共享对话' }

        if ($controlled) { $features += '切换权限' }
    } else {
        $share.Text = if ($controlled) { '只读' } else { '允许手机审批' }
        $allShare.Text = if ($state.full -contains $device) { '撤销完全访问' } else { '允许完全访问' }
        $features += if ($all) { '全部未归档对话' } else { '项目对话' }
        if (!$controlled) { $features += '只读，修改需先允许手机审批' }
        else {
            $features += '手机审批'
            if ($state.full -contains $device) { $features += '可切换至完全访问' }
        }
    }
    if ($preview) {
        $features += if ($state.uploads -contains $device) { '文件共享' } else { '文件只读' }
        if ($state.allFolders -contains $device) { $features += '可浏览本机磁盘' } else { $features += '仅默认文件夹' }
    }
    if ($state.terminals -contains $device) { $features = @('SSH 已开启') + $features }
    if ($cooperating) { $features += '协作' }
    if ($state.remote -contains $device) { $features = @('远程协作已开启') + $features }
    $summary.Text = $features -join ' · '
}
$devices.Add_SelectedIndexChanged({ Update-PairDevice })

# Keep the action bound to the selected phone and project while a confirmation is open.
function Send-PairChange($action, $enable, $scope = '', $question = '', $caption = '') {
    $device = Get-PairDevice
    $root = $script:snapshot.root
    if (!$device) { return }
    if ($question -and [Windows.Forms.MessageBox]::Show($form, $question, $caption, 'YesNo', 'Warning', 'Button2') -ne 'Yes') { return }
    if ($device -ne (Get-PairDevice) -or $root -ne $script:snapshot.root) { return }
    $request = @{ username = $device; directory = $root; enable = [bool]$enable }
    if ($scope) { $request.scope = $scope }
    [Console]::WriteLine($action + ':' + ($request | ConvertTo-Json -Compress))
}
$share.Add_Click({
    $device = Get-PairDevice
    $state = $script:snapshot
    if (!$device -or $state.filesOnly -or $state.coopOnly) { return }
    if ($state.fixedRoot) {
        $enable = $state.controls -notcontains $device
        $question = if ($enable) { '允许该手机切换权限、审批命令和文件变更？获批命令可能越过项目沙箱，手机也可能切换至完全访问。仅允许自己的手机。' } else { '' }
        Send-PairChange 'control' $enable '' $question '允许手机审批'
    } elseif ($state.sharedAll -contains $device) {
        Send-PairChange 'desktop' $false 'all' "停止向 $(Get-PairLabel $device) 共享全部 DSH 对话并断开连接？" '停止共享'
    } else {
        Send-PairChange 'desktop' ($state.shared -notcontains $device) 'root'
    }
})
$allShare.Add_Click({
    $device = Get-PairDevice
    $state = $script:snapshot
    if (!$device -or $state.filesOnly -or $state.coopOnly) { return }
    if ($state.fixedRoot) {
        if ($state.controls -notcontains $device) { return }
        $enable = $state.full -notcontains $device
        $question = if ($enable) { "允许 $(Get-PairLabel $device) 在手机确认后让 Codex 完全访问电脑？可访问项目外文件、联网及执行命令，无需逐次批准。只允许自己的手机。" } else { '' }
        Send-PairChange 'full' $enable '' $question '完全访问电脑'
    } else {
        Send-PairChange 'desktop' $true 'all' "允许 $(Get-PairLabel $device) 查看并续聊所有项目的未归档 DSH 对话？内容可能含敏感信息。仅授权自己的手机。" '共享全部对话'
    }
})
$completeShare.Add_Click({
    $scope = if ($script:snapshot.sharedAll -contains (Get-PairDevice)) { 'all' } else { 'root' }
    Send-PairChange 'desktop' $true $scope '允许这台手机切换权限？已共享的对话和文件范围保持不变。' '补全共享'
})
$terminal.Add_Click({
    $device = Get-PairDevice
    $enable = $script:snapshot.terminals -notcontains $device
    $question = if ($enable) { "允许 $(Get-PairLabel $device) 通过内置 SSH 使用 PowerShell？手机将以当前 Windows 用户身份执行命令，能访问项目外的文件。仅对自己的手机开启。" } else { '' }
    Send-PairChange 'terminal' $enable '' $question '开启 SSH · 手机 PowerShell'
})
$coop.Add_Click({
    $enable = $script:snapshot.cooperation -notcontains (Get-PairDevice)
    $question = if ($enable) { '允许手机交换协作消息，并在已有权限内新建电脑任务？不会增加文件和系统权限。' } else { '' }
    Send-PairChange 'coop' $enable '' $question '允许协作'
})
$disconnect.Add_Click({
    $device = Get-PairDevice
    if ($device -and [Windows.Forms.MessageBox]::Show($form, "断开 $(Get-PairLabel $device) 的当前连接？保留配对和共享设置，可重新连接。", '断开', 'YesNo') -eq 'Yes') {
        [Console]::WriteLine('disconnect:' + $device)
    }
})
$remove.Add_Click({
    $device = Get-PairDevice
    if ($device -and [Windows.Forms.MessageBox]::Show($form, "断开 $(Get-PairLabel $device) 并撤销访问？下次连接需要重新扫码。", '移除设备', 'YesNo', 'Warning', 'Button2') -eq 'Yes') {
        [Console]::WriteLine('remove:' + $device)
    }
})
$choose.Add_Click({
    $picker = [Windows.Forms.FolderBrowserDialog]::new()
    try {
        $picker.SelectedPath = $script:snapshot.root
        $picker.Description = '选择一个默认项目文件夹。切换会断开当前连接，保留配对和各设备的共享设置，已授权的手机将改用新目录。'
        if ($picker.ShowDialog($form) -eq 'OK' -and $picker.SelectedPath -ne $script:snapshot.root) {
            [Console]::WriteLine('folder:' + $picker.SelectedPath)
        }
    } finally { $picker.Dispose() }
})

function Clear-PairImage {
    $bitmap = $picture.Image
    $picture.Image = $null
    if ($bitmap) { $bitmap.Dispose() }
    $script:expires = 0
}
function Update-PairImage {
    $state = $script:snapshot
    if (!$state -or $tabs.SelectedTab -ne $add) { Clear-PairImage; return }
    $refresh.Enabled = [bool]$state.host
    if (!$state.host -or !$state.qr) {
        Clear-PairImage
        $pairStatus.Text = if ($state.status) { $state.status } elseif ($state.networkStatus) { $state.networkStatus } else { '暂无配对码，请刷新' }
        return
    }
    $seconds = [Math]::Ceiling(($state.expires - [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) / 1000)
    if ($seconds -le 0) { Clear-PairImage; $pairStatus.Text = '配对码已过期，请刷新'; return }
    if ($script:expires -ne $state.expires) {
        Clear-PairImage
        $stream = [IO.MemoryStream]::new([Convert]::FromBase64String($state.qr))
        try {
            $image = [Drawing.Image]::FromStream($stream)
            try {
                $picture.SizeMode = if ($image.Width -gt $picture.Width -or $image.Height -gt $picture.Height) { 'Zoom' } else { 'CenterImage' }
                $picture.Image = [Drawing.Bitmap]::new($image)
            } finally { $image.Dispose() }
        } finally { $stream.Dispose() }
        $script:expires = $state.expires
    }
    $pairStatus.Text = '手机打开糖点扫码  ·  {0}:{1:00}' -f [Math]::Floor($seconds / 60), ($seconds % 60)
}
$tabs.Add_SelectedIndexChanged({
    Update-PairImage
    if ($tabs.SelectedTab -eq $add -and $script:snapshot.host -and !$picture.Image -and
        $script:snapshot.status -ne '正在配对…') { [Console]::WriteLine('refresh') }
})

function Set-PairSnapshot($state) {
    $previous = Get-PairDevice
    $script:snapshot = $state
    $desktop = !$state.coopOnly -and !$state.filesOnly
    $choose.Visible = $desktop -and !$state.fixedRoot
    $context.Visible = !$state.coopOnly
    $folder.Text = $state.root
    $tips.SetToolTip($folder, $state.root)
    $folderTitle.Text = if ($desktop) { '默认项目文件夹' } else { '共享文件夹' }
    if ($state.coopOnly) {
        $mode = '跨设备协作'
        $addHint.Text = '只可收发协作消息，不共享电脑文件或远程对话。'
    } elseif ($state.toolsEnabled -and !$state.filesEnabled) {
        $mode = '电脑工具'
        $addHint.Text = '可使用电脑工具，文件共享已关闭。'
        $folderHint.Text = '处理结果保存在 SugarDot-Output。'
    } elseif ($state.toolsEnabled) {
        $mode = '文件共享和电脑工具'
        $addHint.Text = '可收发文件、打包软件、处理视频和调用已配置的本机模型。'
        $folderHint.Text = '手机传入的文件放在 SugarDot-Inbox，处理结果放在 SugarDot-Output。'
    } elseif ($state.filesOnly) {
        $mode = '文件共享'
        $addHint.Text = '可查找和取回共享文件夹里的文件，也可向电脑发送文件。'
        $folderHint.Text = '手机传入的文件放在 SugarDot-Inbox。此连接不共享桌面对话或终端。'
    } elseif ($state.fixedRoot) {
        $mode = 'Codex'
        $addHint.Text = '新手机可续聊、浏览本机磁盘、传文件和切换权限。仅配对自己的手机。'
        $folderHint.Text = '远程文件从这里打开。关闭「全部文件夹」后仍可浏览此目录及子目录。'
    } else {
        $mode = 'DSH NEXT'
        $addHint.Text = '新手机可续聊默认项目、浏览本机磁盘、传文件和切换权限。仅配对自己的手机。'
        $folderHint.Text = '关闭「全部文件夹」仅限此目录及子目录。切换目录保留配对和共享选项。'
    }
    if ($desktop -and !$state.filesEnabled) {
        $addHint.Text = '首页已关闭文件共享。仅配对自己的手机。'
        $folderHint.Text = '默认项目不变，重新开启文件共享后按设备原授权访问。'
    }
    $form.Text = "SugarDot · $mode"
    $count = $state.devices.Count
    $title.Text = if ($count) { "$mode  ·  已配对 $count 台" } else { "$mode  ·  还没有设备" }
    $devices.Visible = $count -gt 0
    $empty.Visible = $count -eq 0
    $addFirst.Visible = $count -eq 0
    $script:updating = $true
    $devices.BeginUpdate()
    try {
        $devices.Items.Clear()
        foreach ($name in $state.devices) {
            $presence = if ($state.online -contains $name) { '● 在线' } elseif ($state.filesOnly) { '○ 待连接' } else { '○ 离线' }
            [void]$devices.Items.Add("  $presence       $(Get-PairLabel $name)")
        }
        $target = if ($state.requestedDevice) { $state.requestedDevice } else { $previous }
        $index = [Array]::IndexOf([object[]]$state.devices, $target)
        if ($count) { $devices.SelectedIndex = [Math]::Max(0, $index) }
    } finally { $devices.EndUpdate(); $script:updating = $false }
    Update-PairDevice
    if ($state.requestedDevice) { $tabs.SelectedTab = $mine }
    if ($state.activate) { $form.WindowState = 'Normal'; $form.Activate() }
    if ($state.status) {
        $status.Text = $state.status
        $script:noticeUntil = [DateTime]::UtcNow.AddSeconds($(if ($state.requestedDevice) { 30 } else { 5 }))
    }
    Update-PairImage
}

Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Text;
using System.Threading.Tasks;
public static class PairInput {
    static readonly StreamReader reader = new StreamReader(Console.OpenStandardInput(), Encoding.UTF8);
    public static Task<string> Next() { return Task.Run(() => reader.ReadLine()); }
}
'@
$script:line = [PairInput]::Next()
$timer = [Windows.Forms.Timer]::new()
$timer.Interval = 250
$timer.Add_Tick({
    if ($script:line.IsCompleted) {
        $text = $script:line.Result
        if (!$text) { $form.Close(); return }
        $script:line = [PairInput]::Next()
        Set-PairSnapshot ($text | ConvertFrom-Json)
    }
    if ($picture.Image) { Update-PairImage }
    if ($script:snapshot -and [DateTime]::UtcNow -ge $script:noticeUntil) {
        $status.Text = if (!$script:snapshot.host) { $script:snapshot.networkStatus } else { '' }
    }
})
$timer.Start()
$form.Add_Shown({ $form.Activate(); [Console]::WriteLine('ready') })
try { [Windows.Forms.Application]::Run($form) }
finally {
    $timer.Dispose()
    Clear-PairImage
    $tips.Dispose()
    $form.Dispose()
    $strong.Dispose()
    $heading.Dispose()
}
