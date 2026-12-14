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
$refresh.Add_Click({ [Console]::WriteLine('refresh') })
$choose.Add_Click({
    $picker = [Windows.Forms.FolderBrowserDialog]::new()
    $picker.SelectedPath = $folder.Text
    $picker.Description = '选择所有已配对手机新会话的工作目录。切换会断开当前连接。'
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
        $folder.Text = $data.root
        $network.Text = "$($data.host):$($data.port)    ·    已配对 $($data.devices.Count) 台设备"
        $devices.Items.Clear()
        foreach ($device in $data.devices) { [void]$devices.Items.Add($device) }
        $remove.Enabled = $devices.Items.Count -gt 0
        if ($remove.Enabled) { $devices.SelectedIndex = $devices.Items.Count - 1 }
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
$form.Add_Shown({ $form.Show(); $form.Activate() })
[Windows.Forms.Application]::Run($form)
$timer.Dispose()
