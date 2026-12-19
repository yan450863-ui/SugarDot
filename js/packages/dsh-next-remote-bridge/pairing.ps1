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
$hint = Add-PairControl Label '手机和电脑连接同一 Wi-Fi，在远程主机页扫码' 28 63 420 26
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
$codexShare = Add-PairControl Button '共享 Codex 对话' 237 594 199 36
$allShare = Add-PairControl Button '共享全部 DSH' 28 636 199 36
$codexShare.Visible = $false
$allShare.Visible = $false
$script:codex = @()
$share.Visible = $false
$script:shared = @()
$script:sharedAll = @()
function Update-DesktopShare {
    $share.Enabled = $null -ne $devices.SelectedItem
    $share.Text = if ($script:shared -contains $devices.SelectedItem) { '停止共享 DSH 对话' } else { '共享 DSH 对话' }
    $allShare.Enabled = $share.Enabled
    $allShare.Text = if ($script:sharedAll -contains $devices.SelectedItem) { '停止共享全部 DSH' } else { '共享全部 DSH' }
    $codexShare.Enabled = $share.Enabled
    $codexShare.Text = if ($script:codex -contains $devices.SelectedItem) { '停止共享 Codex 对话' } else { '共享 Codex 对话' }
}
$codexShare.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    $directory = $folder.Text
    $enable = $script:codex -notcontains $device
    $message = if ($enable) { "允许 $device 查看此目录的 Codex 历史、新建和续聊空闲对话、切换模型？`n`n$directory`n`n使用电脑的 Codex 账户和额度。仅限自己的手机。请勿同时在电脑操作同一对话。" } else { "停止共享 Codex 并断开该手机？" }
    if ([Windows.Forms.MessageBox]::Show($form, $message, $codexShare.Text, 'YesNo') -eq 'Yes') {
        $request = @{ username = $device; directory = $directory; enable = $enable } | ConvertTo-Json -Compress
        [Console]::WriteLine('codex:' + $request)
    }
})
$devices.Add_SelectedIndexChanged({ Update-DesktopShare })
$share.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    $directory = $folder.Text
    $enable = $script:shared -notcontains $device
    $message = if ($enable) { "允许 $device 查看并续聊此目录及其子目录中的 DSH 对话、切换模型和运行支持的命令？`n`n$directory`n`n对话可能包含敏感信息。请只授权自己的手机。" } else { "停止向 $device 共享电脑对话并断开该手机？" }
    if ([Windows.Forms.MessageBox]::Show($form, $message, $share.Text, 'YesNo') -eq 'Yes') {
        $request = @{ username = $device; directory = $directory; enable = $enable; scope = 'root' } | ConvertTo-Json -Compress
        [Console]::WriteLine('desktop:' + $request)
    }
})
$allShare.Add_Click({
    $device = $devices.SelectedItem
    if (!$device) { return }
    $enable = $script:sharedAll -notcontains $device
    $message = if ($enable) { "允许 $device 查看此电脑上 DSH 的全部非归档对话，并在空闲时继续对话？`n`n包含不同工作目录的项目。对话内容可能包含敏感信息，只授权自己的手机。" } else { "停止向 $device 共享全部 DSH 对话并断开该手机？" }
    if ([Windows.Forms.MessageBox]::Show($form, $message, $allShare.Text, 'YesNo') -eq 'Yes') {
        $request = @{ username = $device; directory = $folder.Text; enable = $enable; scope = 'all' } | ConvertTo-Json -Compress
        [Console]::WriteLine('desktop:' + $request)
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
        if ($data.fixedRoot) {
            $form.Text = 'SugarDot · Codex 手机连接'
            $title.Text = '扫码连接 Codex'
            $choose.Visible = $false
            $folder.Width = 408
            $hint.Text = '远程主机页扫码 · 关闭窗口即停止连接'
        } else {
            $form.ClientSize = [Drawing.Size]::new(460, 694)
            $share.Visible = $true
            $allShare.Visible = $true
            $codexShare.Visible = $true
            $hint.Text = '同一 Wi-Fi 扫码，配对后在下方选择要共享的助手'
        }
        $folder.Text = $data.root
        $network.Text = "$($data.host):$($data.port)    ·    已配对 $($data.devices.Count) 台设备"
        $previous = $devices.SelectedItem
        $script:shared = @($data.shared)
        $script:sharedAll = @($data.sharedAll)
        $script:codex = @($data.codex)
        $devices.Items.Clear()
        foreach ($device in $data.devices) { [void]$devices.Items.Add($device) }
        $remove.Enabled = $devices.Items.Count -gt 0
        if ($previous -and $devices.Items.Contains($previous)) { $devices.SelectedItem = $previous }
        elseif ($remove.Enabled) { $devices.SelectedIndex = $devices.Items.Count - 1 }
        Update-DesktopShare
        $status.Text = $data.status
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
        $status.Text = "配对码剩余 $seconds 秒 · 请勿分享"
        if ($seconds -le 0) { $picture.Image.Dispose(); $picture.Image = $null; $status.Text = '配对码已过期，请刷新' }
    }
})
$timer.Start()
$form.Add_Shown({ $form.Show(); $form.Activate(); [Console]::WriteLine('ready') })
[Windows.Forms.Application]::Run($form)
$timer.Dispose()
