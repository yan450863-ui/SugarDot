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
[assembly: AssemblyVersion("1.13.0.24")]

partial class Bridge : ApplicationContext {
    static readonly string Home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SugarDot", "Bridge");
    static readonly string Paused=Path.Combine(Home,"paused.flag");
    static readonly string PairingOrigin = Path.Combine(Home,"pairing-origin.txt");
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
    Label dsh, codex;
    Button dshSwitch;
    bool dshTimeout,dshChecked,dshUpdate;
    Button desktop, desktopLink;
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
    bool exiting, pendingShow;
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
            var g=e.Graphics;g.Clear(Tag is Color?(Color)Tag:Tag==null?paper:Color.White);
            var fill=!Enabled?Color.FromArgb(224,229,239):down?ControlPaint.Dark(BackColor,.12f):hover?ControlPaint.Light(BackColor,.16f):BackColor;
            Tile(g,new Rectangle(0,0,Width-1,Height-1),fill,Height/3);
            TextRenderer.DrawText(g,Text,Font,ClientRectangle,Enabled?ForeColor:Color.SlateGray,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|TextFormatFlags.SingleLine);
            if(Focused && ShowFocusCues)ControlPaint.DrawFocusRectangle(g,Rectangle.Inflate(ClientRectangle,-9,-6),ForeColor,BackColor);
        }
    }
    Bridge(bool quiet) {
        if(File.Exists(Settings)){var dirs=File.ReadAllLines(Settings).Where(Directory.Exists).ToArray();if(dirs.Length>0){root=dirs[0];extra=dirs.Skip(1).ToArray();}}
        InitFolders();
        panel.Text="糖点连接助手";panel.StartPosition=FormStartPosition.CenterScreen;
        panel.Font=new Font("Microsoft YaHei UI",10);panel.BackColor=paper;
        panel.FormBorderStyle=FormBorderStyle.FixedSingle;panel.MaximizeBox=false;
        panel.AutoScaleDimensions=new SizeF(96,96);panel.AutoScaleMode=AutoScaleMode.Dpi;
        panel.Icon=Icon.ExtractAssociatedIcon(Exe);
        BuildHome();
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
        menu.Font=panel.Font;
        menu.Items.Add("打开连接助手",null,(s,e)=>Show());menu.Items.Add(new ToolStripSeparator());
        dshItem=(ToolStripMenuItem)menu.Items.Add("DSH NEXT",null,(s,e)=>{Show();dshSwitch.PerformClick();});
        codexItem=(ToolStripMenuItem)menu.Items.Add("Codex",null,(s,e)=>{Show();desktop.PerformClick();});
        menu.Items.Add("局域网共享详情",null,(s,e)=>{Show();FileDetails();});
        menu.Items.Add("设置…",null,(s,e)=>General());menu.Items.Add("关于…",null,(s,e)=>About());menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出连接助手",null,(s,e)=>ExitThread());
        tray.Text="糖点连接助手";tray.Icon=panel.Icon;tray.ContextMenuStrip=menu;tray.Visible=true;
        tray.MouseClick+=(s,e)=>{if(e.Button==MouseButtons.Left) Show();};
        var handle=panel.Handle;
        panel.VisibleChanged+=(s,e)=>{
            if(!panel.Visible){ClearScan();return;}
            if(SharingEnabled && fileService==null)ShareFiles();
            if(useCodex && child==null && !File.Exists(Paused) && !Listening(2223) && !afterExit && opening==null)Launch(false);
            Update();
        };
        timer.Tick+=(s,e)=>{if(wake.WaitOne(0)) Show(); Update();};timer.Start();Update();
        if(!quiet) Show();
        panel.BeginInvoke(new Action(async ()=>await CheckUpdates(true)));
        if(quiet && SharingEnabled)ShareFiles();
        if(quiet && useCodex && File.Exists(Reconnect) && !File.Exists(Paused) && Directory.Exists(root) && !Listening(2223))Launch(false);
    }
    Process fileService;
    Label fileHint;
    Button fileButton,filesOnlyButton;
    static readonly string FilesOff=Path.Combine(Home,"files.off"),ToolsOff=Path.Combine(Home,"tools.off");
    bool fileSharing=!File.Exists(FilesOff),fileTools=!File.Exists(ToolsOff);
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
        MessageBox.Show(panel,"文件共享控制远程浏览、预览和文件收发，访问范围以设备授权为准。电脑工具可单独用于打包、处理视频和本机问答。\n\n在首页扫码配对。文件传入 SugarDot-Inbox，处理结果存入 SugarDot-Output。","文件共享与电脑工具");
    }
    bool SharingEnabled {get{return fileSharing || fileTools;}}
    string SharingName(){return fileSharing?(fileTools?"文件共享和电脑工具":"文件共享"):"电脑工具";}
    void RenderFiles(){
        fileHint.Text=fileService!=null?"正在启动共享…":SharingEnabled?"等待共享服务启动":"文件共享和电脑工具已关闭";
        filesOnlyButton.AccessibleName=(fileSharing?"关闭":"开启")+"文件共享";
        fileButton.AccessibleName=(fileTools?"关闭":"开启")+"电脑工具";
        SetToggle(filesOnlyButton,fileSharing);
        SetToggle(fileButton,fileTools);
    }
    void ToggleFiles(bool tools){
        string setting=tools?ToolsOff:FilesOff;
        bool wasOn=tools?fileTools:fileSharing;
        try {
            if(wasOn)File.WriteAllText(setting,"off");else File.Delete(setting);
        }catch{MessageBox.Show(panel,"无法保存共享设置。",title);return;}
        if(tools)fileTools=!wasOn;else fileSharing=!wasOn;
        RenderFiles();
        if(fileService==null){if(SharingEnabled)ShareFiles();return;}
        if(!SharingEnabled){StopFiles();return;}
        if(tools){
            StopFiles();
            ShareFiles();
        }else fileHint.Text=SharingName()+"已开启 · "+Path.GetFileName(shareFolder);
    }
    void StopFiles(){workStarting=workReady=false;StopService(ref fileService);RenderFiles();}
    void ShareFiles(){
        if(fileService!=null)return;
        {
            string dir=shareFolder;
            if(!Directory.Exists(dir)){fileHint.Text="共享位置暂不可用";return;}
            if(dir.StartsWith(@"\\") || dir==Path.GetPathRoot(dir) || String.Equals(dir,Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase)){
                fileHint.Text="请选择本地子文件夹。";return;
            }
            var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --lan-work"){
                UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home,RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true,StandardOutputEncoding=Encoding.UTF8};
            foreach(var key in new[]{"NODE_OPTIONS","NODE_PATH","SUGARDOT_LOCAL_SESSION","SUGARDOT_EXTRA_PROJECTS"})info.EnvironmentVariables.Remove(key);
            info.EnvironmentVariables["SUGARDOT_FILE_ROOT"]=dir;
            if(fileTools){
                var options=LocalTools();
                var names=new[]{"SUGARDOT_FFMPEG","SUGARDOT_MODEL_URL","SUGARDOT_MODEL_ID"};
                for(int i=0;i<3;i++)if(options[i]!="")info.EnvironmentVariables[names[i]]=options[i];
                // Never forward credentials configured for a different local endpoint.
                if(options[1]!="" && options[1]!=Environment.GetEnvironmentVariable(names[1]))info.EnvironmentVariables.Remove("SUGARDOT_MODEL_KEY");
            }
            var proc=new Process{StartInfo=info,EnableRaisingEvents=true};
            proc.OutputDataReceived+=(s,e)=>{
                if(exiting || e.Data==null)return;
                panel.BeginInvoke((Action)(()=>{
                    if(proc!=fileService)return;
                    if(ReceiveInvite(e.Data))return;
                    string state=e.Data.Split(':')[0];
                    if(state!="ready" && state!="offline" && state!="busy")return;
                    workStarting=false;workReady= state=="ready";
                    fileHint.Text=state=="ready"?SharingName()+"已开启 · "+Path.GetFileName(dir):state=="busy"?"端口 2224 已占用，正在重试":"等待局域网连接";
                }));
            };
            proc.Exited+=(s,e)=>{if(!exiting)panel.BeginInvoke((Action)(()=>{
                if(fileService!=proc)return; StopFiles();fileHint.Text="共享已退出，请检查文件夹或本机配对存储";
            }));};
            try{
                workStarting=true;fileService=proc;proc.Start();proc.BeginOutputReadLine();proc.BeginErrorReadLine();
                RenderFiles();
            }catch{StopFiles();fileHint.Text="无法启动共享，请检查共享目录。";}
        }
    }
    static string StartupCommand(){return "\""+Exe+"\" --quiet";}
    void Show(){panel.Show();panel.WindowState=FormWindowState.Normal;panel.Activate();}
    static bool Listening(int port){return IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(p=>p.Port==port);}
    void Update(){
        if(joining && DateTime.UtcNow>deadline){joining=false;failure="桌面接入超时，请重试";}
        if(afterExit){
            if(DateTime.UtcNow>deadline){afterExit=false;failure="等待退出超时，请重试";Show();}
            else if(!DesktopRunning()){afterExit=false;StartDesktop();return;}
        }
        if(opening!=null){
            if(File.Exists(Path.Combine(Home,opening+".desktop"))){
                var id=opening;opening=null;if(child==null)Launch(false,false,id);else {Send("link:"+id);joining=true;deadline=DateTime.UtcNow.AddSeconds(30);}return;
            }
            if(DateTime.UtcNow>deadline){opening=null;failure="桌面未接入，请完全退出 Codex 后重试";Show();}
        }
        bool ready=DshActive();
        if(!ready){dshChecked=false;dshUpdate=false;}
        else if(panel.Visible && !dshChecked){dshChecked=true;CheckDshVersion();}
        if(models!=null && models.HasExited)StopModels();
        dsh.Text=controlling?"正在更新…":dshTimeout?"请更新或重载插件":ready?(dshUpdate?"请在「插件管理」更新或重载":"服务已开启"):"服务未开启";
        dsh.ForeColor=ready && !dshTimeout && !dshUpdate?Color.SeaGreen:gray;
        dshSwitch.Text=ready?"关闭连接":"启动连接"; SetToggle(dshSwitch,ready);
        dshSwitch.Enabled=dshItem.Enabled=!controlling;
        dshItem.Text="DSH NEXT   ·   "+dshSwitch.Text;
        bool external=child==null && Listening(2223);
        bool pending=opening!=null || joining;
        bool running=child!=null;
        bool connected=running && status=="ready";
        bool needsRestart=connected && !linked && terminalPort==0 && !pending && !afterExit && DesktopRunning();
        bool problem=external || failure!="" || writerConflict || status=="busy" || status=="offline";
        codex.Text=afterExit?"请完全退出 Codex，随后自动重开":pending?"正在接入 Codex 桌面…":
            external?"端口 2223 被占用，请关闭旧服务":failure!=""?failure:!running?"未连接":
            status=="busy"?"端口被占用，正在重试":status=="offline"?"等待局域网连接":
            writerConflict?(needsRestart?"对话被占用，需重启 Codex":"对话被占用，请先释放 · 草稿已保留"):
            needsRestart?"桌面未接入，需重启 Codex · "+online+" 台在线":
            connected?(terminalPort>0?"已连接独立终端":linked?"已同步桌面窗口":"服务已开启")+" · "+online+" 台在线":"正在启动服务…";
        codex.ForeColor=afterExit || pending?blue:problem?Color.Firebrick:needsRestart?Color.FromArgb(165,84,0):connected?Color.SeaGreen:gray;
        desktopLink.Visible=afterExit || (connected && !linked && terminalPort==0 && !pending);
        desktopLink.Text=afterExit?"取消等待":needsRestart?"重启接入":"接入桌面";
        desktop.Enabled=afterExit || (!pending && !external);
        desktop.Text=afterExit?"取消等待":pending?"正在连接…":running?"关闭连接":"启动连接";
        SetToggle(desktop,running || afterExit || pending);
        codexItem.Text="Codex   ·   "+desktop.Text;
        codexItem.Enabled=desktop.Enabled;
        if(connected && pendingShow)pendingShow=false;
        if(panel.Visible && !exiting)UpdateScan(connected && useCodex,ready && useDsh);
    }
    string[] extra=new string[0];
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
        if(linked || child==null || status!="ready")return;
        failure="";if(!Directory.Exists(root)){root="";InitFolders();if(!Directory.Exists(root))return;}
        if(DesktopRunning()){
            if(MessageBox.Show(panel,"请保存工作，点击确定后在 10 分钟内完全退出 Codex。助手会自动重开 Codex 并接入桌面。",title,MessageBoxButtons.OKCancel,MessageBoxIcon.Information,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
            afterExit=true;deadline=DateTime.UtcNow.AddMinutes(10);Show();Update();return;
        }
        StartDesktop();
    }
    void StartDesktop(){

        if(session!=null)Stop();opening=Guid.NewGuid().ToString("N");deadline=DateTime.UtcNow.AddSeconds(45);
        var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --open-desktop "+opening){UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home};
        info.EnvironmentVariables.Remove("NODE_OPTIONS");info.EnvironmentVariables.Remove("NODE_PATH");
        info.EnvironmentVariables["SUGARDOT_INBOX"]=inbox;
        try{Process.Start(info).Dispose();}catch(Exception e){opening=null;failure="启动 Codex 失败，请重试";MessageBox.Show(panel,e.Message,title);}
        Show();Update();
    }
    void OpenTerminal(){
        if(opening!=null || joining || afterExit)return;
        if(child!=null && session!=null){if(terminalPort>0)StartTerminal();return;}
        if(!Directory.Exists(root)){MessageBox.Show(panel,"工作目录不可用，请检查磁盘。",title);return;}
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
        if(Listening(2223)){if(show){Show();MessageBox.Show(panel,"请先关闭旧版「SugarDot · Codex 手机连接」窗口，再启动连接。如果端口仍被占用，请检查其他连接助手。",title);}return;}
        if(!Directory.Exists(root)){root="";InitFolders();}
        File.Delete(Paused);failure="";status="";online=0;pendingShow=desktopId!=null;
        var p=new Process();
        linked=false;joining=desktopId!=null;writerConflict=false;
        p.StartInfo=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin","codex-host.js")+"\" --tray"+(joining?" "+desktopId:"")){
            UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=root,RedirectStandardOutput=true,RedirectStandardInput=true,RedirectStandardError=true};
        p.StartInfo.EnvironmentVariables.Remove("NODE_OPTIONS");p.StartInfo.EnvironmentVariables.Remove("NODE_PATH");
        p.StartInfo.EnvironmentVariables["SUGARDOT_INBOX"]=inbox;
        p.StartInfo.EnvironmentVariables["SUGARDOT_PAIRING_ORIGIN"]=File.Exists(PairingOrigin)?File.ReadAllText(PairingOrigin):"";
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
                joining=false;linked=parts[0]=="linked";if(linked)writerConflict=false;failure=linked?"":"桌面接入失败，请重试";Update();return;
            }
            if(parts[0]=="writer"){
                writerConflict=parts[1]=="1";
                if(writerConflict && !afterExit && (DateTime.UtcNow-lastReminder).TotalSeconds>60){
                    lastReminder=DateTime.UtcNow;
                    tray.ShowBalloonTip(5000,"手机未接入对话",linked?"其他 Codex 进程仍在使用此对话。":"请在糖点连接助手的 Codex 行接入桌面。",ToolTipIcon.Warning);
                }
                Update();return;
            }
            if(parts[0]=="terminal" && session!=null && int.TryParse(parts[1],out terminalPort)){StartTerminal();return;}
            if(parts[0]=="access"){
                tray.ShowBalloonTip(5000,"手机申请切换权限","请在「我的设备」核对 Codex 手机尾号 "+parts[1]+" 的授权。",ToolTipIcon.Info);return;
            }
            if(parts[0]=="missing"){failure="未检测到 Codex，请先安装并登录";if(pendingShow)Show();return;}
            if(parts[0]!="ready" && parts[0]!="busy" && parts[0]!="offline" && parts[0]!="starting")return;
            status=parts[0];int.TryParse(parts[1],out online);Update();
        }));};
        p.ErrorDataReceived+=(s,e)=>{};
        p.Exited+=(s,e)=>{if(!exiting)panel.BeginInvoke((Action)(()=>{if(child==p){if(failure=="")failure=linked?"桌面连接中断，请重新开启连接":joining?"桌面接入失败，请重新开启连接":"服务已退出，请检查项目与配对存储";joining=false;linked=false;child=null;p.Dispose();Update();}}));};
        try{child=p;p.Start();p.BeginOutputReadLine();p.BeginErrorReadLine();}catch(Exception e){child=null;joining=false;failure="服务启动失败，请重试";p.Dispose();MessageBox.Show(e.Message,title);}
        Update();
    }
    void Stop(){writerConflict=false;status="";joining=false;linked=false;session=null;terminalPort=0;var p=child;if(p==null)return;Send("stop");child=null;try{p.StandardInput.Close();p.WaitForExit(3000);}catch(InvalidOperationException){}p.Dispose();}
    protected override void ExitThreadCore(){
        exiting=true;timer.Stop();
        StopModels();StopService(ref fileService);StopService(ref relay);StopService(ref broker);Stop();
        tray.Visible=false;tray.Dispose();panel.Dispose();base.ExitThreadCore();
    }
}
