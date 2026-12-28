$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
[Windows.Forms.Application]::EnableVisualStyles()
$form = [Windows.Forms.Form]::new()
$form.Text = 'SugarDot · 连接手机'
$form.StartPosition = 'CenterScreen'
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false
$form.BackColor = 'White'
$form.Font = [Drawing.Font]::new('Microsoft YaHei UI', 10)
$form.ClientSize = [Drawing.Size]::new(460, 625)
function Add-PairControl($type, $label, $left, $top, $width, $height) {
    $control = New-Object "System.Windows.Forms.$type"
    $control.SetBounds($left, $top, $width, $height)
    $control.Text = $label
    $form.Controls.Add($control)
    return $control
}
$title = Add-PairControl Label '扫码连接电脑' 26 20 400 36
$title.Font = [Drawing.Font]::new('Microsoft YaHei UI', 16, [Drawing.FontStyle]::Bold)
$hint = Add-PairControl Label '扫码即共享下方目录的 DSH 对话、文件收发和权限切换' 28 63 420 26
$picture = Add-PairControl PictureBox '' 74 91 312 312
$picture.SizeMode = 'CenterImage'
$picture.AccessibleName = 'SugarDot 五分钟配对码'
$status = Add-PairControl Label '' 28 413 300 30
$refresh = Add-PairControl Button '刷新配对码' 330 406 106 36
$folder = Add-PairControl Label '' 28 463 293 30
$folder.AutoEllipsis = $true
$choose = Add-PairControl Button '工作目录' 330 456 106 36
$network = Add-PairControl Label '' 28 512 400 26
$devices = Add-PairControl ComboBox '' 28 549 290 36
$devices.DropDownStyle = 'DropDownList'
$devices.AccessibleName = '已配对设备'
$remove = Add-PairControl Button '解除配对' 330 545 106 36
$remove.Enabled = $false
$share = Add-PairControl Button '共享 DSH 对话' 28 594 199 36
$allShare = Add-PairControl Button '共享全部 DSH' 237 594 199 36
$disconnect = Add-PairControl Button '断开连接' 28 636 199 36
$coop = Add-PairControl Button '允许协作' 237 636 199 36
$script:cooperation = @()
$coop.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    $enable = $script:cooperation -notcontains $device
    if ($enable -and [Windows.Forms.MessageBox]::Show($form, '允许该手机交换 MCP 消息，并在已有控制权限内新建电脑任务？不会为其增加文件和系统权限。','跨设备协作','YesNo','Question','Button2') -ne 'Yes') { return }
    $coop.Enabled = $false
    [Console]::WriteLine('coop:' + (@{username=$device;enable=$enable;directory=$folder.Text} | ConvertTo-Json -Compress))
})
$script:uploads = @()
$script:previews = @()
$script:controls = @()
$disconnect.Visible = $false
$script:online = @()
$script:address = ''
$allShare.Visible = $false
$share.Visible = $false
$script:shared = @()
$script:sharedAll = @()
function Update-DesktopShare {
    $connected = $script:online -contains $devices.SelectedItem
    $disconnect.Enabled = $connected
    $state = if ($connected) { '在线' } else { '离线' }
    $network.Text = if ($devices.SelectedItem) { "$script:address    ·    所选手机$state" } else { $script:address }
    $coop.Enabled = $null -ne $devices.SelectedItem
    $coop.Text = if ($script:cooperation -contains $devices.SelectedItem) { '停用协作' } else { '允许协作' }
    $share.Enabled = $null -ne $devices.SelectedItem
    if ($script:fixed) {
        $share.Text = if ($script:controls -contains $devices.SelectedItem) { '撤销手机审批并恢复只读' } else { '允许手机切换权限和审批' }
        $allShare.Enabled = $script:controls -contains $devices.SelectedItem
        $allShare.Text = if ($script:full -contains $devices.SelectedItem) { '撤销完全访问' } else { '允许切换完全访问' }
        return
    }
    $allShare.Enabled = $share.Enabled
    $allShare.Text = if ($script:sharedAll -contains $devices.SelectedItem) { '停止共享全部 DSH' } else { '共享全部 DSH' }
    $share.Text = if ($script:sharedAll -contains $devices.SelectedItem -or $script:shared -contains $devices.SelectedItem) {
        if (($script:uploads -contains $devices.SelectedItem) -and ($script:previews -contains $devices.SelectedItem) -and ($script:controls -contains $devices.SelectedItem)) { '停止远程工作' } else { '开启远程工作和文件收发' }
    } else { '开启远程工作和文件收发' }
}
$devices.Add_SelectedIndexChanged({ Update-DesktopShare })
$share.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    if ($script:fixed) {
        $enable = $script:controls -notcontains $device
        if ($enable -and [Windows.Forms.MessageBox]::Show($form, "允许所选手机切换权限（含完全访问）、确认命令和文件变更？获批的命令可能越过项目沙箱。仅授权你信任的手机。", '允许手机审批', 'YesNo', 'Warning', 'Button2') -ne 'Yes') { return }
        $share.Enabled = $false
        [Console]::WriteLine('control:' + (@{username=$device; enable=$enable; directory=$folder.Text} | ConvertTo-Json -Compress))
        return
    }
    $enable = $share.Text -ne '停止远程工作'
    $scope = if ($script:sharedAll -contains $device) { 'all' } else { 'root' }
    $request = @{ username = $device; directory = $folder.Text; enable = $enable; scope = $scope } | ConvertTo-Json -Compress
    $share.Enabled = $false
    [Console]::WriteLine('desktop:' + $request)
})
$allShare.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    if ($script:fixed) {
        $enable = $script:full -notcontains $device
        if ($enable -and [Windows.Forms.MessageBox]::Show($form, "允许 $device 在手机确认后让 Codex 完全访问电脑？可访问项目外文件、联网和执行命令，无需逐次批准。只允许自己信任的手机。", '完全访问电脑', 'YesNo', 'Warning', 'Button2') -ne 'Yes') { return }
        [Console]::WriteLine('full:' + (@{username=$device; enable=$enable; directory=$folder.Text} | ConvertTo-Json -Compress))
        return
    }
    $enable = $script:sharedAll -notcontains $device
    $message = if ($enable) { "允许 $device 查看此电脑上 DSH 的全部非归档对话，并在空闲时继续对话？`n`n包含不同工作目录的项目。对话内容可能包含敏感信息，只授权自己的手机。" } else { "停止向 $device 共享全部 DSH 对话并断开该手机？" }
    if ([Windows.Forms.MessageBox]::Show($form, $message, $allShare.Text, 'YesNo') -eq 'Yes') {
        $request = @{ username = $device; directory = $folder.Text; enable = $enable; scope = 'all' } | ConvertTo-Json -Compress
        [Console]::WriteLine('desktop:' + $request)
    }
})
$disconnect.Add_Click({
    if ($devices.SelectedItem -and [Windows.Forms.MessageBox]::Show($form, '断开该手机的当前连接？保留配对和共享设置，手机可以重新连接。', '断开连接', 'YesNo') -eq 'Yes') {
        [Console]::WriteLine('disconnect:' + $devices.SelectedItem)
    }
})
$refresh.Add_Click({ [Console]::WriteLine('refresh') })
$choose.Add_Click({
    $picker = [Windows.Forms.FolderBrowserDialog]::new()
    $picker.SelectedPath = $folder.Text
    $picker.Description = '选择工作目录。切换将断开所有手机并停止共享电脑对话。'
    if ($picker.ShowDialog($form) -eq 'OK') { [Console]::WriteLine('folder:' + $picker.SelectedPath) }
    $picker.Dispose()
})
$remove.Add_Click({
    if ($devices.SelectedItem -and [Windows.Forms.MessageBox]::Show($form, "断开 $($devices.SelectedItem) 并撤销访问？", '解除配对', 'YesNo') -eq 'Yes') {
        [Console]::WriteLine('remove:' + $devices.SelectedItem)
    }
})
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
        $data = $text | ConvertFrom-Json
        if ($data.activate) {
            $form.WindowState = 'Normal'
            $form.Activate()
        }
        $script:cooperation = @($data.cooperation)
        $coop.Visible = !$data.coopOnly
        $script:fixed = $data.fixedRoot
        if ($data.fixedRoot) {
            $form.ClientSize = [Drawing.Size]::new(460, 688)
            $allShare.SetBounds(28,636,199,36)
            $allShare.Visible = $true
            $share.Visible = $true
            $share.Width = 408
            $form.Text = 'SugarDot · Codex 手机连接'
            $title.Text = '扫码连接 Codex'
            $choose.Visible = $false
            $folder.Width = 408
            $hint.Text = "扫码共享 $(@($data.extraRoots).Count + 1) 个文件夹，手机可切换至完全访问电脑"
        } else {
            $form.ClientSize = [Drawing.Size]::new(460, 688)
            $title.Text = '扫码连接 DSH NEXT'
            $share.Visible = $true
            $allShare.Visible = $true
            $disconnect.Visible = $true
            $hint.Text = '扫码即共享下方目录的 DSH 对话、文件收发和权限切换'
        }
        $folder.Text = $data.root
        if ($data.coopOnly) {
            $form.Text = 'SugarDot · MCP 协作'
            $title.Text = '扫码连接协作收件箱'
            $hint.Text = '仅授权协作通道，不共享电脑文件或远程会话'
            $folder.Text = '在手机本机对话的子代理栏输入协作名称和一次码'
            $allShare.Visible = $false
            $share.Visible = $false
        }
        $script:address = if ($data.host) { "$($data.host):$($data.port)    ·    已配对 $($data.devices.Count) 台" } else { $data.networkStatus }
        $script:online = @($data.online)
        $refresh.Enabled = [bool]$data.host
        $previous = $devices.SelectedItem
        $script:shared = @($data.shared)
        $script:sharedAll = @($data.sharedAll)
        $script:uploads = @($data.uploads)
        $script:previews = @($data.previews)
        $script:controls = @($data.controls)
        $script:full = @($data.full)
        $devices.Items.Clear()
        foreach ($device in $data.devices) { [void]$devices.Items.Add($device) }
        $remove.Enabled = $devices.Items.Count -gt 0
        if ($data.requestedDevice -and $devices.Items.Contains($data.requestedDevice)) { $devices.SelectedItem = $data.requestedDevice }
        elseif ($previous -and $devices.Items.Contains($previous)) { $devices.SelectedItem = $previous }
        elseif ($remove.Enabled) { $devices.SelectedIndex = $devices.Items.Count - 1 }
        Update-DesktopShare
        $status.Text = $data.status
        $script:statusUntil = [DateTime]::UtcNow.AddSeconds($(if ($data.requestedDevice) { 30 } else { 4 }))
        $script:expires = $data.expires
        if ($picture.Image) { $picture.Image.Dispose(); $picture.Image = $null }
        if ($data.qr) {
            $stream = [IO.MemoryStream]::new([Convert]::FromBase64String($data.qr))
            $image = [Drawing.Image]::FromStream($stream)
            $picture.Image = [Drawing.Bitmap]::new($image)
            $image.Dispose(); $stream.Dispose()
        }
    }
    if ($picture.Image) {
        $seconds = [Math]::Ceiling(($script:expires - [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) / 1000)
        if (!$status.Text -or [DateTime]::UtcNow -ge $script:statusUntil) { $status.Text = "配对码剩余 $seconds 秒 · 请勿分享" }
        if ($seconds -le 0) { $picture.Image.Dispose(); $picture.Image = $null; $status.Text = '配对码已过期，请刷新' }
    }
})
$timer.Start()
$form.Add_Shown({ $form.Show(); $form.Activate(); [Console]::WriteLine('ready') })
[Windows.Forms.Application]::Run($form)
$timer.Dispose()
