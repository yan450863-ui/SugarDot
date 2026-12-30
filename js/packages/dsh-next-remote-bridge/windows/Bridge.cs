using System;
using System.IO;
using System.IO.Compression;
using System.Diagnostics;
using System.Drawing;
using System.Windows.Forms;
using System.Threading;
using System.Net.NetworkInformation;
using System.Linq;
using System.Reflection;
using Microsoft.Win32;
using System.Security.Cryptography;
using System.Text;
[assembly: AssemblyVersion("1.13.0.9")]

partial class Bridge : ApplicationContext {
    static readonly string Home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SugarDot", "Bridge");
    static readonly string Paused=Path.Combine(Home,"paused.flag");
    static readonly string Settings = Path.Combine(Home,"project.txt");
    static readonly string Exe = Application.ExecutablePath;
    static readonly string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    static readonly string MutexName = @"Local\SugarDotBridge-" + System.Security.Principal.WindowsIdentity.GetCurrent().User.Value;
    static readonly string Wake = MutexName + "-show";
    static string Runtime;
    static EventWaitHandle wake;
    readonly NotifyIcon tray = new NotifyIcon();
    readonly ContextMenuStrip menu = new ContextMenuStrip();
    readonly Form panel = new Form();
    readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer {Interval=1200};
    readonly Color ink = Color.FromArgb(34,44,68), gray = Color.FromArgb(86,100,126), blue = Color.FromArgb(45,93,194);
    Label dsh, codex, project;
    Button pair, dshDevices, folders;
    Label cloudStatus;
    readonly ContextMenuStrip devices=new ContextMenuStrip();
    ToolStripMenuItem codexDevices,dshMenu,lanMenu;
    bool firstRequest,dshTimeout;
    Button desktop;
    Label desktopHint;
    bool afterExit, writerConflict;
    DateTime lastReminder;
    string opening;
    bool linked,joining;
    DateTime deadline;
    CheckBox auto;
    ToolStripMenuItem dshItem, codexItem;
    Process child;
    string session;
    int terminalPort;
    string root = "", status = "", failure = "";
    int online;
    bool exiting, waiting, pendingShow;
    DateTime dshSent;
    string request = Path.Combine(Home,"show-dsh");
    const string title = "SugarDot Bridge";
    [STAThread] static int Main(string[] args) {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        using(var mutex = new Mutex(false, MutexName)) {
            bool first;
            try { first=mutex.WaitOne(0); } catch(AbandonedMutexException) { first=true; }
            if(!first){ using(var signal = new EventWaitHandle(false,EventResetMode.AutoReset,Wake)) signal.Set(); return 0; }
            try {
                Directory.CreateDirectory(Home);
                wake = new EventWaitHandle(false, EventResetMode.AutoReset, Wake);
                Runtime = Unpack();
                Application.Run(new Bridge(args.Contains("--quiet")));
                return 0;
            } catch(Exception e) { MessageBox.Show(e.Message,title); return 1; }
            finally {mutex.ReleaseMutex();}
        }
    }
    static string Unpack() {
        using(var data=Assembly.GetExecutingAssembly().GetManifestResourceStream("runtime.zip")) {
            string hash;
            using(var sha=SHA256.Create()) hash=BitConverter.ToString(sha.ComputeHash(data)).Replace("-","").Substring(0,16);
            string dest=Path.Combine(Home,"runtime-"+hash);
            if(!File.Exists(Path.Combine(dest,"node.exe")) || !File.Exists(Path.Combine(dest,"plugin","codex-host.js"))) {
                var temp=Path.Combine(Home,Guid.NewGuid().ToString("N"));
                Directory.CreateDirectory(temp);
                data.Position=0;
                using(var zip=new ZipArchive(data, ZipArchiveMode.Read)) zip.ExtractToDirectory(temp);
                Directory.Move(temp,dest);
            }
            return dest;
        }
    }
    static readonly Color paper=Color.FromArgb(242,245,251);
    static System.Drawing.Drawing2D.GraphicsPath Round(Rectangle r,int radius){
        var path=new System.Drawing.Drawing2D.GraphicsPath();int d=radius*2;
        path.AddArc(r.X,r.Y,d,d,180,90);path.AddArc(r.Right-d,r.Y,d,d,270,90);
        path.AddArc(r.Right-d,r.Bottom-d,d,d,0,90);path.AddArc(r.X,r.Bottom-d,d,d,90,90);path.CloseFigure();return path;
    }
    static void Tile(Graphics g,Rectangle r,Color color,int radius){
        g.SmoothingMode=System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
        using(var path=Round(r,radius))using(var brush=new SolidBrush(color))g.FillPath(brush,path);
    }
    void StyleButton(Button b,bool primary){
        b.FlatStyle=FlatStyle.Flat;b.FlatAppearance.BorderSize=0;b.Cursor=Cursors.Hand;
        b.BackColor=primary?blue:Color.FromArgb(232,239,254);b.ForeColor=primary?Color.White:blue;
    }
    sealed class SoftButton : Button {
        bool hover,down;
        public SoftButton(){DoubleBuffered=true;}
        protected override void OnMouseEnter(EventArgs e){hover=true;Invalidate();base.OnMouseEnter(e);}
        protected override void OnMouseLeave(EventArgs e){hover=false;down=false;Invalidate();base.OnMouseLeave(e);}
        protected override void OnMouseDown(MouseEventArgs e){down=true;Invalidate();base.OnMouseDown(e);}
        protected override void OnMouseUp(MouseEventArgs e){down=false;Invalidate();base.OnMouseUp(e);}
        protected override void OnPaint(PaintEventArgs e){
            var g=e.Graphics;g.Clear(Tag==null?paper:Color.White);
            var fill=!Enabled?Color.FromArgb(224,229,239):down?ControlPaint.Dark(BackColor,.12f):hover?ControlPaint.Light(BackColor,.16f):BackColor;
            Tile(g,new Rectangle(0,0,Width-1,Height-1),fill,Height/3);
            TextRenderer.DrawText(g,Text,Font,ClientRectangle,Enabled?ForeColor:Color.SlateGray,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|TextFormatFlags.SingleLine);
            if(Focused && ShowFocusCues)ControlPaint.DrawFocusRectangle(g,Rectangle.Inflate(ClientRectangle,-9,-6),ForeColor,BackColor);
        }
    }
    Label TextAt(string text,int x,int y,int width,int size,bool bold=false) {
        var l=new Label {Text=text, BackColor=Color.Transparent, AutoEllipsis=true, UseMnemonic=false, ForeColor=bold?ink:gray, Font=new Font("Microsoft YaHei UI",size,bold?FontStyle.Bold:FontStyle.Regular)};
        l.SetBounds(x,y,width,size>15?44:29);panel.Controls.Add(l);return l;
    }
    Button ActionAt(string label,int x,int y,int width,Action action,bool primary=false) {
        var btn=new SoftButton { Text=label,FlatStyle=FlatStyle.Flat,BackColor=primary?blue:Color.FromArgb(237,242,251),ForeColor=primary?Color.White:blue,Cursor=Cursors.Hand };
        btn.SetBounds(x,y,width,42);StyleButton(btn,primary);btn.Tag="card";btn.Click+=(s,e)=>action();panel.Controls.Add(btn);return btn;
    }
    Bridge(bool quiet) {
        if(File.Exists(Settings)){var dirs=File.ReadAllLines(Settings);if(dirs.Length>0 && dirs.All(Directory.Exists)){root=dirs[0];extra=dirs.Skip(1).ToArray();}}
        panel.Text="糖点连接助手 1.13.0.9";panel.StartPosition=FormStartPosition.CenterScreen;
        panel.Font=new Font("Microsoft YaHei UI",10);panel.BackColor=paper;
        panel.FormBorderStyle=FormBorderStyle.FixedSingle;panel.MaximizeBox=false;
        panel.AutoScaleDimensions=new SizeF(96,96);panel.AutoScaleMode=AutoScaleMode.Dpi;
        panel.ClientSize=new Size(744,662);panel.Icon=Icon.ExtractAssociatedIcon(Exe);
        TextAt("糖点连接助手",26,18,280,17,true);
        pair=ActionAt("扫码连接",470,14,132,ScanHosts,true);pair.Tag=null;
        folders=ActionAt("设置",612,14,106,General);folders.Tag=null;
        scopeText=TextAt("",42,88,330,12,true);
        project=TextAt("",42,117,354,9);
        ActionAt("一键启动",432,92,128,()=>AllHosts(true),true);
        ActionAt("一键关闭",572,92,126,()=>AllHosts(false));
        TextAt("远程主机",28,165,240,12,true);
        devices.Font=panel.Font;
        codexDevices=(ToolStripMenuItem)devices.Items.Add("Codex",null,(s,e)=>ShowCode());
        dshMenu=(ToolStripMenuItem)devices.Items.Add("DSH NEXT",null,(s,e)=>ShowDsh());
        lanMenu=(ToolStripMenuItem)devices.Items.Add("局域网共享",null,(s,e)=>{if(fileService!=null)ShareFiles(fileTools);});
        TextAt("Codex",44,209,136,12,true);
        codex=TextAt("",186,211,222,10);
        desktopHint=TextAt("",44,236,374,9);
        ActionAt("面板设置",432,214,128,CodexOptions);
        desktop=ActionAt("启动连接",572,214,126,OpenDesktop,true);
        TextAt("DSH NEXT",44,287,134,12,true);
        dsh=TextAt("",186,289,239,10);
        ActionAt("面板设置",432,278,128,DshOptions);
        dshDevices=ActionAt("启动连接",572,278,126,()=>ControlDsh(!DshActive()),true);
        TextAt("Antigravity",44,348,140,12,true);
        TextAt("通过 MCP 接入协作",186,350,228,10);
        ActionAt("面板设置",432,339,128,()=>Collaboration(true));
        ActionAt("接入说明",572,339,126,()=>MessageBox.Show(panel,"在面板设置里生成接入配置，复制 stdio 后添加到 Antigravity 的 MCP 设置。","Antigravity"));
        TextAt("DSH Web",44,408,137,12,true);
        TextAt("在手机上添加已有的云端链接",186,410,240,10);
        ActionAt("连接说明",572,399,126,()=>MessageBox.Show(panel,"在手机的远程主机中粘贴 DSH Web 登录链接，或扫描官方连接码。请勿把登录链接转发给他人。","DSH Web"));
        TextAt("局域网共享",28,466,135,12,true);fileHint=TextAt("",168,468,552,9);
        TextAt("文件互传",42,516,166,11,true);TextAt("浏览或取回指定目录的文件",42,545,204,9);
        fileDetails=ActionAt("说明",41,578,78,FileDetails);filesOnlyButton=ActionAt("开启",125,578,97,()=>ToggleFiles(false));
        TextAt("电脑工具",276,516,190,11,true);TextAt("电脑打包、处理视频和问答",276,545,204,9);
        ActionAt("设置",275,578,78,ToolsOptions);fileButton=ActionAt("开启",359,578,97,()=>ToggleFiles(true));
        TextAt("模型共享",510,516,185,11,true);TextAt("按来源选择供应商和模型",510,545,200,9);
        ActionAt("设置",510,578,78,ModelShare);modelButton=ActionAt("开始共享",594,578,103,()=>{if(models!=null)StopModels();else ModelShare();});
        RenderFiles();
        auto=new CheckBox {Text="登录 Windows 后启动助手",AutoSize=true,ForeColor=ink};
        using(var key=Registry.CurrentUser.OpenSubKey(RunKey)) auto.Checked=key!=null && (string)key.GetValue(title)==StartupCommand();
        auto.Click+=(s,e)=>{
            try { using(var key=Registry.CurrentUser.CreateSubKey(RunKey)) {
                if(auto.Checked) key.SetValue(title,StartupCommand());else key.DeleteValue(title,false);
            }} catch(Exception ex) {auto.Checked=!auto.Checked;MessageBox.Show(ex.Message,title);}
        };
        ReadScope();
        panel.FormClosing+=(s,e)=>{if(!exiting && e.CloseReason==CloseReason.UserClosing){e.Cancel=true;panel.Hide();}};
        panel.Paint+=(s,e)=>{
            var g=e.Graphics;float k=panel.ClientSize.Width/744f;g.ScaleTransform(k,k);
            Tile(g,new Rectangle(22,74,700,78),Color.FromArgb(225,236,255),18);
            Tile(g,new Rectangle(22,195,700,258),Color.White,18);
            foreach(int y in new[]{268,329,389})g.DrawLine(Pens.WhiteSmoke,44,y,699,y);
            foreach(int x in new[]{22,256,490})Tile(g,new Rectangle(x,500,232,139),Color.White,18);
        };
        menu.Font=panel.Font;
        menu.Items.Add("打开连接助手",null,(s,e)=>Show());menu.Items.Add(new ToolStripSeparator());
        dshItem=(ToolStripMenuItem)menu.Items.Add("DSH NEXT",null,(s,e)=>{Show();dshDevices.PerformClick();});
        codexItem=(ToolStripMenuItem)menu.Items.Add("Codex",null,(s,e)=>{Show();desktop.PerformClick();});
        var advanced=(ToolStripMenuItem)menu.Items.Add("高级选项");
        advanced.DropDownItems.Add("电脑工具设置…",null,(s,e)=>{Show();ToolsOptions();});
        advanced.DropDownItems.Add("独立终端（不连接桌面窗口）…",null,(s,e)=>OpenTerminal());
        menu.Items.Add("局域网共享详情",null,(s,e)=>{Show();FileDetails();});
        menu.Items.Add("打开 DSH 插件目录",null,(s,e)=>Process.Start("explorer.exe",Path.Combine(Runtime,"plugin")));
        menu.Items.Add("设置…",null,(s,e)=>General());menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出连接助手",null,(s,e)=>ExitThread());
        tray.Text="糖点连接助手";tray.Icon=panel.Icon;tray.ContextMenuStrip=menu;tray.Visible=true;
        tray.MouseClick+=(s,e)=>{if(e.Button==MouseButtons.Left) Show();};
        var handle=panel.Handle;
        // A saved folder is not a request to start an Agent connection.
        timer.Tick+=(s,e)=>{if(wake.WaitOne(0)) Show(); Update();};timer.Start();Update();
        if(!quiet) Show();
    }
    Process fileService;
    Label fileHint;
    Button fileButton,fileDetails,filesOnlyButton;
    bool fileTools;
    static readonly string ToolSettings=Path.Combine(Home,"lan-tools.json");
    string[] LocalTools() {
        try {
            if (File.Exists(ToolSettings)) {
                var value=json.Deserialize<string[]>(File.ReadAllText(ToolSettings));
                if(value!=null && value.Length==3 && value.All(v=>v!=null))return value;
            }
        } catch {}
        return new[]{"","",""};
    }
    void ToolsOptions(){
        using(var form=new Form{Text="电脑工具设置",Font=panel.Font,BackColor=paper,StartPosition=FormStartPosition.CenterParent,
                ClientSize=new Size(540,394),FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,AutoScaleMode=AutoScaleMode.Dpi}){
            var current=LocalTools();
            var fields=new TextBox[3];
            var names=new[]{"FFmpeg 路径 · 留空自动查找","电脑模型接口 · 留空使用 http://127.0.0.1:11434/v1","模型名称 · 留空使用本机环境配置"};
            for(int i=0;i<3;i++){
                var label=new Label{Text=names[i],ForeColor=ink};label.SetBounds(22,16+i*80,490,27);form.Controls.Add(label);
                var value=new TextBox{Text=current[i],MaxLength=i==0?1024:150};
                value.SetBounds(24,45+i*80,i==0?382:486,32);form.Controls.Add(value);fields[i]=value;
            }
            var pick=new Button{Text="选择"};pick.SetBounds(418,42,92,34);form.Controls.Add(pick);StyleButton(pick,false);
            pick.Click+=(s,e)=>{using(var exe=new OpenFileDialog{Title="选择本机已安装的 FFmpeg",Filter="FFmpeg|ffmpeg.exe",CheckFileExists=true}){
                if(exe.ShowDialog(form)==DialogResult.OK)fields[0].Text=exe.FileName;
            }};
            var note=new Label{Text="打包和传文件无需填写。处理视频用 FFmpeg，模型问答用本机接口，可能产生上游费用。保存后下次开启生效。",ForeColor=gray};
            note.SetBounds(22,253,484,62);form.Controls.Add(note);
            var save=new Button{Text="保存"};save.SetBounds(366,330,144,40);form.Controls.Add(save);StyleButton(save,true);
            var cancel=new Button{Text="取消",DialogResult=DialogResult.Cancel};cancel.SetBounds(213,330,136,40);form.Controls.Add(cancel);StyleButton(cancel,false);
            form.CancelButton=cancel;
            save.Click+=(s,e)=>{
                var values=fields.Select(field=>field.Text.Trim()).ToArray();
                try{
                    if(values[0]!="" && (values[0].StartsWith(@"\\") || !Path.IsPathRooted(values[0]) ||
                       !String.Equals(Path.GetFileName(values[0]),"ffmpeg.exe",StringComparison.OrdinalIgnoreCase) || !File.Exists(values[0])))throw new IOException();
                    Uri endpoint;
                    if(values[1]!="" && (!Uri.TryCreate(values[1],UriKind.Absolute,out endpoint) ||
                        endpoint.Scheme!="http" || endpoint.Host!="127.0.0.1" || endpoint.IsDefaultPort || endpoint.UserInfo!="" ||
                        endpoint.Query!="" || endpoint.Fragment!="" ||
                        !System.Text.RegularExpressions.Regex.IsMatch(endpoint.AbsolutePath,@"^/(?:[a-zA-Z0-9_-]+/)*v1/?$")))throw new IOException();
                    if(values[2]!="" && !System.Text.RegularExpressions.Regex.IsMatch(values[2],@"^[a-zA-Z0-9_.:/-]{1,128}$"))throw new IOException();
                    File.WriteAllText(ToolSettings,json.Serialize(values));
                    form.Close();
                }catch{MessageBox.Show(form,"请核对本机 ffmpeg.exe、127.0.0.1 接口、端口和模型名。不要在这里填写密钥。",title);}
            };
            form.ShowDialog(panel);
        }
    }
    void FileDetails(){
        MessageBox.Show(panel,"远程对话中发送图片或文件无需开启此项。附件会自动存到助手目录的「图片」或「文件」。\n\n浏览或取回文件时，点「开启」选择共享文件夹。手机传来的文件存入 SugarDot-Inbox。\n\n需要打包或处理视频时，改开「电脑工具」，结果存入 SugarDot-Output。两种模式一次只开一种。","文件互传");
    }
    void RenderFiles(){
        bool active=fileService!=null;
        fileHint.Text=active?"正在启动共享…":"开启时选择文件夹，两种模式任选一种";
        fileDetails.Text="说明";
        lanMenu.Enabled=active;
        lanMenu.Text=active?(fileTools?"电脑工具":"文件互传"):"局域网共享 · 未开启";
        filesOnlyButton.Enabled=!active || !fileTools;
        fileButton.Enabled=!active || fileTools;
        filesOnlyButton.Text=!active?"开启":fileTools?"随工具开启":"关闭";
        fileButton.Text=!active?"开启":fileTools?"关闭":"先关闭互传";
        filesOnlyButton.AccessibleName=filesOnlyButton.Text+"文件互传";
        fileButton.AccessibleName=fileButton.Enabled?fileButton.Text+"电脑工具":"请先关闭文件互传";
        StyleButton(filesOnlyButton,active&&!fileTools);
        StyleButton(fileButton,active&&fileTools);
    }
    void ToggleFiles(bool tools){
        if(fileService==null)ShareFiles(tools);
        else if(fileTools==tools)StopFiles();
    }
    void StopFiles(){StopService(ref fileService);RenderFiles();}
    void ShareFiles(bool tools){
        if(fileService!=null){
            try {fileService.StandardInput.WriteLine("show");} catch {StopFiles();}
            return;
        }
        using(var pick=new FolderBrowserDialog{Description=tools?"选取工作文件夹。手机可收发文件、打包、处理视频和询问已配置的本机模型。结果保存在 SugarDot-Output。":"仅共享所选文件夹内的常用文件，手机传入的文件保存到 SugarDot-Inbox。",ShowNewFolderButton=true}){
            if(pick.ShowDialog(panel)!=DialogResult.OK)return;
            string dir=Path.GetFullPath(pick.SelectedPath);
            if(dir.StartsWith(@"\\") || dir==Path.GetPathRoot(dir) || String.Equals(dir,Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase)){
                MessageBox.Show(panel,"请选择本地子文件夹。",title);return;
            }
            var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+(tools?"\" --lan-work":"\" --lan-files")){
                UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home,RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true,StandardOutputEncoding=Encoding.UTF8};
            foreach(var key in new[]{"NODE_OPTIONS","NODE_PATH","SUGARDOT_LOCAL_SESSION","SUGARDOT_EXTRA_PROJECTS"})info.EnvironmentVariables.Remove(key);
            info.EnvironmentVariables["SUGARDOT_FILE_ROOT"]=dir;
            if(tools){
                var options=LocalTools();
                var names=new[]{"SUGARDOT_FFMPEG","SUGARDOT_MODEL_URL","SUGARDOT_MODEL_ID"};
                for(int i=0;i<3;i++)if(options[i]!="")info.EnvironmentVariables[names[i]]=options[i];
                // Never forward credentials configured for a different local endpoint.
                if(options[1]!="" && options[1]!=Environment.GetEnvironmentVariable(names[1]))info.EnvironmentVariables.Remove("SUGARDOT_MODEL_KEY");
            }
            var proc=new Process{StartInfo=info,EnableRaisingEvents=true};
            bool show=true;
            proc.OutputDataReceived+=(s,e)=>{
                if(exiting || e.Data==null)return;
                panel.BeginInvoke((Action)(()=>{
                    if(proc!=fileService)return;
                    string state=e.Data.Split(':')[0];
                    if(state!="ready" && state!="offline" && state!="busy" && state!="panel-error")return;
                    fileHint.Text=state=="ready"?(tools?"电脑工具已开启 · ":"文件互传已开启 · ")+Path.GetFileName(dir):state=="busy"?"端口 2224 已占用，正在重试":state=="panel-error"?"设备管理打不开，请检查 PowerShell":"等待局域网连接";
                    if(show && state=="ready"){show=false;try{proc.StandardInput.WriteLine("show");}catch{StopFiles();}}
                }));
            };
            proc.Exited+=(s,e)=>{if(!exiting)panel.BeginInvoke((Action)(()=>{
                if(fileService!=proc)return; StopFiles();fileHint.Text="共享已退出，请检查文件夹或本机配对存储";
            }));};
            try{
                fileService=proc;proc.Start();proc.BeginOutputReadLine();proc.BeginErrorReadLine();
                fileTools=tools;RenderFiles();
            }catch{StopFiles();MessageBox.Show(panel,"无法启动文件共享。",title);}
        }
    }
    public sealed class CloudInfo {
        public string binary {get;set;}
        public string version {get;set;}
        public bool browse {get;set;}
        public bool follow {get;set;}
        public bool signedIn {get;set;}
    }
    internal static CloudInfo DetectCloud(string runtime) {
        var info=new ProcessStartInfo(Path.Combine(runtime,"node.exe"),"\""+Path.Combine(runtime,"plugin","official-cloud.js")+"\"") {
            WorkingDirectory=runtime,UseShellExecute=false,CreateNoWindow=true,
            RedirectStandardOutput=true,StandardOutputEncoding=Encoding.UTF8
        };
        using(var p=Process.Start(info)) {
            var output=p.StandardOutput.ReadToEndAsync();
            if(!p.WaitForExit(18000) || p.ExitCode!=0 || !output.Wait(1000))return null;
            return new System.Web.Script.Serialization.JavaScriptSerializer().Deserialize<CloudInfo>(output.Result);
        }
    }
    Button cloudButton;
    async void OfficialCloud(){
        cloudButton.Enabled=false;
        cloudButton.Text="检查中…";
        CloudInfo found=null;
        try{found=await System.Threading.Tasks.Task.Run(()=>DetectCloud(Runtime));}catch{}
        if(exiting || panel.IsDisposed || cloudButton.IsDisposed)return;
        cloudButton.Enabled=true;
        cloudButton.Text="检查并打开";
        cloudStatus.Text=found==null?"未检测到 Codex CLI":found.signedIn?"CLI 已登录 · 仅官方界面":"请先登录 Codex CLI";
        if(!panel.Visible)return;
        bool canBrowse=found!=null && found.browse && found.signedIn;
        string detail=found==null?"未检测到兼容的 Codex CLI。":"CLI "+found.version+(found.signedIn?"  ·  已登录 ChatGPT":"  ·  未确认 ChatGPT 登录")+"\r\n"+
            (found.browse?"支持云端浏览":"未检测到云端浏览")+(found.follow?"  ·  支持续聊参数":"");
        using(var f=new Form {Text="Codex Cloud",StartPosition=FormStartPosition.CenterParent,ClientSize=new Size(480,240),BackColor=Color.White,Font=panel.Font,
            FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,AutoScaleDimensions=new SizeF(96,96),AutoScaleMode=AutoScaleMode.Dpi}){
            var state=new Label {Text=detail,ForeColor=ink};state.SetBounds(24,22,432,60);
            var note=new Label {Text="云端会话在官方界面打开，不会同步到糖点手机列表。DSH NEXT 仍通过本机插件连接。",ForeColor=gray};note.SetBounds(24,92,432,74);
            var web=new SoftButton {Text="打开官方网页",Tag="card"};web.SetBounds(24,176,206,42);StyleButton(web,false);
            var cli=new SoftButton {Text="在终端浏览",Enabled=canBrowse,Tag="card"};cli.SetBounds(248,176,208,42);StyleButton(cli,true);
            f.Controls.AddRange(new Control[]{state,note,web,cli});
            web.Click+=(s,e)=>{try{Process.Start(new ProcessStartInfo("https://chatgpt.com/codex"){UseShellExecute=true});}catch{MessageBox.Show(f,"请在浏览器访问 https://chatgpt.com/codex",title);}};
            cli.Click+=(s,e)=>{try{Process.Start(new ProcessStartInfo(found.binary,"agents --cloud"){UseShellExecute=true,WorkingDirectory=Environment.GetFolderPath(Environment.SpecialFolder.UserProfile)});}catch{MessageBox.Show(f,"无法打开 Codex 终端，请重新检查安装。",title);}};
            f.ShowDialog(panel);
        }
    }
    static string StartupCommand(){return "\""+Exe+"\" --quiet";}
    void Show(){panel.Show();panel.WindowState=FormWindowState.Normal;panel.Activate();}
    static bool Listening(int port){return IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(p=>p.Port==port);}
    void Update(){
        if(joining && DateTime.UtcNow>deadline){joining=false;failure="桌面接入超时，请重试";}
        if(afterExit){
            if(DateTime.UtcNow>deadline){afterExit=false;Show();}
            else if(!DesktopRunning()){afterExit=false;StartDesktop();return;}
        }
        if(opening!=null){
            if(File.Exists(Path.Combine(Home,opening+".desktop"))){
                var id=opening;opening=null;if(child==null)Launch(false,false,id);else {Send("link:"+id);joining=true;deadline=DateTime.UtcNow.AddSeconds(30);}return;
            }
            if(DateTime.UtcNow>deadline){opening=null;failure="桌面未接入，请完全退出 Codex 后重试";Show();}
        }
        bool ready=DshActive();
        if(models!=null && models.HasExited)StopModels();
        if(waiting && !File.Exists(request)){waiting=false;dshTimeout=false;}
        if(waiting && (DateTime.UtcNow-dshSent).TotalSeconds>4){
            waiting=false;dshTimeout=true;
            try{File.Delete(request);}catch(IOException){}catch(UnauthorizedAccessException){}
            if(!firstRequest)DshHelp();
        }
        dsh.Text=controlling?"正在更新…":waiting?"等待插件响应…":dshTimeout?"请更新或重载插件":ready?"正在监听":"未连接";
        dsh.ForeColor=ready && !dshTimeout?Color.SeaGreen:gray;
        dshDevices.Text=ready?"关闭连接":"启动连接"; StyleButton(dshDevices,!ready);
        dshDevices.Enabled=dshItem.Enabled=!waiting && !controlling;dshMenu.Enabled=!waiting && ready;
        dshMenu.Text=ready?"DSH NEXT":"DSH NEXT · 连接说明";
        dshItem.Text="DSH NEXT   ·   "+dshDevices.Text;
        bool external=child==null && Listening(2223);
        bool pending=opening!=null || joining;
        bool running=child!=null;
        bool connected=running && (linked || terminalPort>0) && status=="ready";
        codex.Text=afterExit?"等待退出":pending?"连接中…":external?"端口被占用":connected?"已连接 · "+online+" 台在线":running?"服务已开启":"未连接";
        codex.ForeColor=connected?Color.SeaGreen:gray;
        desktop.Enabled=afterExit || (!pending && !external);
        desktop.Text=afterExit?"取消等待":pending?"正在连接…":running?"关闭连接":"启动连接";
        desktop.BackColor=running && !afterExit?Color.FromArgb(254,234,232):blue;
        desktop.ForeColor=running && !afterExit?Color.FromArgb(166,52,43):Color.White;
        codexItem.Text="Codex   ·   "+desktop.Text;
        codexItem.Enabled=desktop.Enabled;
        folders.Enabled=true;
        codexDevices.Enabled=!pending && running && status=="ready";
        codexDevices.Text=codexDevices.Enabled?"Codex":"Codex · 请先连接";
        if(connected && pendingShow)pendingShow=false;
        desktopHint.Text=afterExit?"完全退出 Codex 后会自动重新打开":pending?"正在接入 Codex 桌面":external?"请先关闭占用 2223 端口的旧服务":
            failure!=""?failure:!running?"首次连接时扫码，已配对的手机可直接使用":writerConflict?"对话正在使用，草稿已保留":
            status=="busy"?"端口被占用，正在重试":status=="offline"?"等待局域网连接":
            connected?(terminalPort>0?"已连接独立终端":"已配对的手机可直接使用"):status=="ready"?"桌面未接入，请断开后重连":"正在启动服务…";
        project.Text=root.Length>0?(extra.Length==0?"默认目录 · ":"旧版多目录 · 默认 ")+root:"首次连接时选择一个默认工作目录";
    }
    void DshHelp(){Show();MessageBox.Show(panel,"打开 DSH NEXT → 插件 → SugarDot 局域网连接，启用后点「连接手机」。\n如已启用，请在空闲时重新加载插件，再从设备管理打开。",title);}
    void ShowDsh(){
        if(!DshActive()){DshHelp();return;}
        RequestDsh(false);
    }
    void RequestDsh(bool first){
        if(waiting)return;
        // Publish the complete request in one rename so the plugin's watcher never reads a partial path.
        var pendingFile=request+"."+Guid.NewGuid().ToString("N");
        try{
            string payload=first?(extra.Length==0 && Directory.Exists(root)?json.Serialize(new {first=true,folder=root}):"first"):"";
            File.WriteAllText(pendingFile,payload,new UTF8Encoding(false));
            File.Move(pendingFile,request);
            firstRequest=first;dshSent=DateTime.UtcNow;waiting=true;dshTimeout=false;
        }catch(IOException){dshTimeout=true;}catch(UnauthorizedAccessException){dshTimeout=true;}
        finally{try{if(File.Exists(pendingFile))File.Delete(pendingFile);}catch(IOException){}catch(UnauthorizedAccessException){}}
        if(dshTimeout && !first)DshHelp();
    }
    void Pick(){
        if(opening!=null || joining || afterExit)return;
        using(var form=new Form{Text="默认项目文件夹",Font=panel.Font,ClientSize=new Size(690,608),BackColor=paper,StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false}){
            var titleLabel=new Label{Text="选择默认工作目录",Left=24,Top=18,Width=400,Height=38,Font=new Font(panel.Font.FontFamily,16,FontStyle.Bold),ForeColor=ink};
            var search=new TextBox{Left=80,Top=79,Width=402,BorderStyle=BorderStyle.None,AccessibleName="搜索文件夹名称或路径"};
            var add=new SoftButton{Text="浏览文件夹",Left=508,Top=66,Width=158,Height=44};StyleButton(add,false);
            var list=new ListBox{Left=30,Top=131,Width=630,Height=384,DrawMode=DrawMode.OwnerDrawFixed,ItemHeight=64,BorderStyle=BorderStyle.None,IntegralHeight=false,SelectionMode=SelectionMode.One,AccessibleName="项目默认工作文件夹，单选"};
            var ok=new SoftButton{Left=492,Top=540,Width=174,Height=44,DialogResult=DialogResult.OK};StyleButton(ok,true);
            var note=new Label{Left=24,Top=532,Width=460,Height=74,ForeColor=gray,Text="模型从此目录开始工作。访问其他位置遵循会话权限，权限不足时需申请。\n只有配对根目录或授权范围变化时，才可能需要重新配对。"};
            var empty=new Label{Text="正在查找最近使用的文件夹…",TextAlign=ContentAlignment.MiddleCenter,ForeColor=gray,BackColor=Color.White,Left=55,Top=278,Width=580,Height=50};
            form.Controls.AddRange(new Control[]{titleLabel,search,add,list,note,ok,empty});empty.BringToFront();
            form.Paint+=(sender,e)=>{var g=e.Graphics;g.ScaleTransform(form.ClientSize.Width/690f,form.ClientSize.Height/608f);
                Tile(g,new Rectangle(24,66,472,44),Color.White,14);Tile(g,new Rectangle(24,124,642,398),Color.White,16);
                using(var pen=new Pen(gray,2)){g.DrawEllipse(pen,43,78,14,14);g.DrawLine(pen,55,90,61,96);}
            };
            // Legacy sets stay untouched until the user explicitly replaces one with a single project.
            var priorRoots=Roots();
            if(priorRoots.Length==0 && File.Exists(Settings))priorRoots=File.ReadAllLines(Settings);
            bool legacy=priorRoots.Length>1;
            string selected=legacy?null:root;
            var paths=new System.Collections.Generic.Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
            foreach(var dir in priorRoots)if(Directory.Exists(dir))paths[dir]=Path.GetFileName(dir);
            var shown=new System.Collections.Generic.List<string>();
            bool loading=true,rebuilding=false;
            ok.Text=legacy?"替换为单个项目":"设为默认目录";
            Action render=()=>{
                rebuilding=true;list.BeginUpdate();list.Items.Clear();shown.Clear();
                foreach(var dir in paths.Keys){
                    string itemLabel=Path.GetFileName(dir)+"    "+dir+"    "+paths[dir];
                    if(itemLabel.IndexOf(search.Text.Trim(),StringComparison.OrdinalIgnoreCase)<0)continue;
                    shown.Add(dir);int i=list.Items.Add(itemLabel);
                    if(String.Equals(dir,selected,StringComparison.OrdinalIgnoreCase))list.SelectedIndex=i;
                }
                empty.Visible=shown.Count==0;empty.Text=loading?"正在查找最近使用的文件夹…":"没有匹配的项目，可手动选择文件夹";
                list.EndUpdate();rebuilding=false;ok.Enabled=list.SelectedIndex>=0;
            };
            list.DrawItem+=(sender,e)=>{
                if(e.Index<0 || e.Index>=shown.Count)return;
                var dir=shown[e.Index];bool chosen=list.GetSelected(e.Index);
                var g=e.Graphics;var save=g.Save();g.TranslateTransform(e.Bounds.X,e.Bounds.Y);float k=e.Bounds.Height/64f;g.ScaleTransform(k,k);int w=(int)(e.Bounds.Width/k);
                g.FillRectangle(Brushes.White,0,0,w,64);
                if(chosen)Tile(g,new Rectangle(2,2,w-4,60),Color.FromArgb(236,243,255),13);
                Tile(g,new Rectangle(18,20,16,14),Color.FromArgb(224,153,52),3);
                Tile(g,new Rectangle(18,24,31,21),Color.FromArgb(250,191,85),4);
                using(var pen=new Pen(chosen?blue:Color.FromArgb(192,202,222),2))g.DrawEllipse(pen,w-40,22,20,20);
                if(chosen)using(var dot=new SolidBrush(blue))g.FillEllipse(dot,w-35,27,10,10);
                var format=TextFormatFlags.NoPrefix|TextFormatFlags.SingleLine|TextFormatFlags.VerticalCenter;
                using(var bold=new Font(panel.Font,FontStyle.Bold))using(var small=new Font(panel.Font.FontFamily,9)){
                    TextRenderer.DrawText(g,Path.GetFileName(dir),bold,new Rectangle(64,7,w-133,25),ink,format|TextFormatFlags.EndEllipsis|TextFormatFlags.PreserveGraphicsTranslateTransform);
                    TextRenderer.DrawText(g,dir,small,new Rectangle(64,31,w-133,24),gray,format|TextFormatFlags.PathEllipsis|TextFormatFlags.PreserveGraphicsTranslateTransform);
                }
                g.Restore(save);if((e.State&DrawItemState.Focus)!=0)e.DrawFocusRectangle();
            };
            list.SelectedIndexChanged+=(sender,e)=>{
                if(rebuilding)return;
                selected=list.SelectedIndex<0?null:shown[list.SelectedIndex];ok.Enabled=selected!=null;
            };
            search.TextChanged+=(sender,e)=>render();
            add.Click+=(sender,e)=>{using(var dialog=new FolderBrowserDialog{SelectedPath=root,ShowNewFolderButton=false}){
                if(dialog.ShowDialog(form)!=DialogResult.OK)return;
                var dir=dialog.SelectedPath;
                if(dir==Path.GetPathRoot(dir)||dir.StartsWith(@"\\")||String.Equals(dir,Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase)){MessageBox.Show(form,"请选择本地项目子目录。");return;}
                paths[dir]=Path.GetFileName(dir);selected=dir;
                search.Clear();render();
            }};
            form.Shown+=async (sender,e)=>{
                var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","projects.js")+"\""){UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,StandardOutputEncoding=Encoding.UTF8};
                info.EnvironmentVariables.Remove("NODE_OPTIONS");info.EnvironmentVariables.Remove("NODE_PATH");
                try{using(var proc=Process.Start(info)){
                    var output=await proc.StandardOutput.ReadToEndAsync();if(form.IsDisposed)return;loading=false;
                    foreach(var line in output.Split('\n')){var fields=line.TrimEnd('\r').Split('\t');if(fields.Length==2)paths[fields[0]]=fields[1];}
                    render();
                }}catch(Exception){if(!form.IsDisposed){loading=false;form.Text="自动搜索不可用，请添加文件夹";render();}}
            };
            form.Shown+=(sender,e)=>search.Focus();render();
            if(form.ShowDialog(panel)!=DialogResult.OK || list.SelectedIndex<0 || String.IsNullOrEmpty(selected))return;
            if(!legacy && String.Equals(selected,root,StringComparison.OrdinalIgnoreCase))return;
            if(!Directory.Exists(selected) || !Path.IsPathRooted(selected) || selected.StartsWith(@"\\") ||
               String.Equals(selected,Path.GetPathRoot(selected),StringComparison.OrdinalIgnoreCase) ||
               String.Equals(selected.TrimEnd('\\','/'),Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase)){
                MessageBox.Show(panel,"请选择有效的本地项目子目录。");return;
            }
            if(priorRoots.Length>0){
                var change=(legacy?"将替换旧的多目录设置，只保留以下项目。":"将更换默认工作目录。")+"\n"+selected+
                    (child!=null?"\n当前 Codex 连接会断开。":"")+"\n只有配对根目录或授权范围变化时，才可能需要重新配对。继续吗？";
                if(MessageBox.Show(panel,change,title,MessageBoxButtons.OKCancel,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
            }
            var temp=Settings+"."+Guid.NewGuid().ToString("N");
            try{
                File.WriteAllLines(temp,new[]{selected});
                if(File.Exists(Settings))File.Replace(temp,Settings,null);else File.Move(temp,Settings);
            }catch{MessageBox.Show(panel,"无法保存项目，原设置未更改。",title);return;}
            finally{try{if(File.Exists(temp))File.Delete(temp);}catch(IOException){}}
            if(child!=null)Stop();root=selected;extra=new string[0];Update();
        }
    }
    string[] extra=new string[0];
    string[] Roots(){return new[]{root}.Concat(extra).Where(x=>x.Length>0).ToArray();}
    void ShowCode(){
        if(opening!=null || joining || afterExit)return;
        if(child!=null && status=="ready")Send("show");
    }
    void Toggle(){
        if(child==null)return;
        if(online>0 && MessageBox.Show(panel,"仍有手机在线，断开 Codex 连接？",title,MessageBoxButtons.OKCancel)!=DialogResult.OK)return;
        Stop();File.WriteAllText(Paused,"1");failure="";Update();
    }
    void Send(string line){try{if(child!=null)child.StandardInput.WriteLine(line);}catch(IOException){failure="连接中断，请重新启动共享";}}
    static bool DesktopRunning(){
        bool found=false;
        foreach(var p in Process.GetProcessesByName("ChatGPT"))using(p){
            try{if(p.MainModule.FileName.IndexOf(@"\OpenAI.Codex_",StringComparison.OrdinalIgnoreCase)>=0)found=true;}
            catch{found=true;}
        }
        return found;
    }
    void OpenDesktop(){
        if(afterExit){afterExit=false;Update();return;}
        if(!desktop.Enabled){Show();return;}
        if(child!=null){Toggle();return;}
        failure="";if(!Directory.Exists(root)){Pick();if(!Directory.Exists(root))return;}
        if(DesktopRunning()){
            string pluginNote="";
            if(MessageBox.Show(panel,"请先保存工作，并在 10 分钟内完全退出 Codex。助手将自动重新打开并连接。"+pluginNote,title,MessageBoxButtons.OKCancel,MessageBoxIcon.Information,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
            afterExit=true;deadline=DateTime.UtcNow.AddMinutes(10);Show();Update();return;
        }
        StartDesktop();
    }
    void StartDesktop(){

        if(session!=null)Stop();opening=Guid.NewGuid().ToString("N");deadline=DateTime.UtcNow.AddSeconds(45);
        var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --open-desktop "+opening){UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home};
        info.EnvironmentVariables.Remove("NODE_OPTIONS");info.EnvironmentVariables.Remove("NODE_PATH");
        try{Process.Start(info).Dispose();}catch(Exception e){opening=null;MessageBox.Show(panel,e.Message,title);}
        Show();Update();
    }
    void OpenTerminal(){
        if(opening!=null || joining || afterExit)return;
        if(child!=null && session!=null){if(terminalPort>0)StartTerminal();return;}
        if(!Directory.Exists(root)){MessageBox.Show(panel,"请先选择默认工作目录。",title);return;}
        if(MessageBox.Show(panel,"将在单独的 Codex 终端中选择对话，手机可接入同一条对话。桌面应用仍持有的对话暂时无法接入。\n\n切换会断开助手的现有连接，请确认手机任务已结束。退出助手将停止共享终端服务。继续吗？",title,MessageBoxButtons.OKCancel,MessageBoxIcon.Information,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
        Stop();Launch(false,true);
    }
    void StartTerminal(){
        var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --terminal "+terminalPort){UseShellExecute=false,WorkingDirectory=root};
        info.EnvironmentVariables.Remove("NODE_OPTIONS");info.EnvironmentVariables.Remove("NODE_PATH");
        info.EnvironmentVariables["SUGARDOT_LOCAL_SESSION"]=session;
        try{Process.Start(info).Dispose();}catch(Exception e){MessageBox.Show(panel,e.Message,title);}
    }
    void Launch(bool show,bool shared=false,string desktopId=null){
        if(Listening(2223)){if(show){Show();MessageBox.Show(panel,"请先关闭旧版「SugarDot · Codex 手机连接」窗口，再选择文件夹启动共享。如果端口仍被占用，请检查其他连接助手。",title);}return;}
        if(!Directory.Exists(root)){if(show)Pick();else failure="项目文件夹不可用";return;}
        File.Delete(Paused);failure="";status="";online=0;pendingShow=desktopId!=null;
        var p=new Process();
        linked=false;joining=desktopId!=null;writerConflict=false;
        p.StartInfo=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --tray"+(joining?" "+desktopId:"")){
            UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=root,RedirectStandardOutput=true,RedirectStandardInput=true,RedirectStandardError=true};
        p.StartInfo.EnvironmentVariables.Remove("NODE_OPTIONS");p.StartInfo.EnvironmentVariables.Remove("NODE_PATH");
        p.StartInfo.EnvironmentVariables["SUGARDOT_EXTRA_PROJECTS"]=String.Join("\n",extra);
        session=null;terminalPort=0;p.StartInfo.EnvironmentVariables.Remove("SUGARDOT_LOCAL_SESSION");
        if(shared){
            var bytes=new byte[32];using(var rng=RandomNumberGenerator.Create())rng.GetBytes(bytes);
            session=BitConverter.ToString(bytes).Replace("-","");
            p.StartInfo.EnvironmentVariables["SUGARDOT_LOCAL_SESSION"]=session;
        }
        p.EnableRaisingEvents=true;
        p.OutputDataReceived+=(s,e)=>{if(e.Data==null||exiting)return;panel.BeginInvoke((Action)(()=>{
            if(child!=p)return;
            if(ReceiveInvite(e.Data))return;
            var parts=e.Data.Split(':');if(parts.Length!=2)return;
            if(parts[0]=="linked" || parts[0]=="link-error"){
                joining=false;linked=parts[0]=="linked";failure=linked?"":"桌面连接失败，可重试";Update();return;
            }
            if(parts[0]=="writer"){
                writerConflict=parts[1]=="1";
                if(writerConflict && !afterExit && (DateTime.UtcNow-lastReminder).TotalSeconds>60){
                    lastReminder=DateTime.UtcNow;
                    tray.ShowBalloonTip(5000,"手机未接入对话",linked?"其他 Codex 进程仍在使用此对话。":"请在糖点连接助手中断开后重新连接 Codex。",ToolTipIcon.Warning);
                }
                Update();return;
            }
            if(parts[0]=="terminal" && session!=null && int.TryParse(parts[1],out terminalPort)){StartTerminal();return;}
            if(parts[0]=="missing"){failure="未检测到 Codex，请先安装并登录";if(pendingShow)Show();return;}
            if(parts[0]=="panel-error"){MessageBox.Show("配对窗口打开失败，请检查 Windows PowerShell。",title);return;}
            if(parts[0]!="ready" && parts[0]!="busy" && parts[0]!="offline" && parts[0]!="starting")return;
            status=parts[0];int.TryParse(parts[1],out online);Update();
        }));};
        p.ErrorDataReceived+=(s,e)=>{};
        p.Exited+=(s,e)=>{if(!exiting)panel.BeginInvoke((Action)(()=>{if(child==p){joining=false;linked=false;child=null;if(failure=="")failure="服务已退出，请检查项目与配对存储";p.Dispose();Update();}}));};
        try{child=p;p.Start();p.BeginOutputReadLine();p.BeginErrorReadLine();}catch(Exception e){child=null;p.Dispose();MessageBox.Show(e.Message,title);}
        Update();
    }
    void Stop(){joining=false;linked=false;session=null;terminalPort=0;var p=child;if(p==null)return;Send("stop");child=null;try{p.StandardInput.Close();p.WaitForExit(3000);}catch(InvalidOperationException){}p.Dispose();}
    protected override void ExitThreadCore(){
        exiting=true;timer.Stop();
        if(waiting)try{File.Delete(request);}catch(IOException){}catch(UnauthorizedAccessException){}
        StopModels();StopService(ref fileService);StopService(ref relay);StopService(ref broker);Stop();
        tray.Visible=false;tray.Dispose();devices.Dispose();panel.Dispose();base.ExitThreadCore();
    }
}
