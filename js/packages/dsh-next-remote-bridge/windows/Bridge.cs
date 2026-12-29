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
[assembly: AssemblyVersion("1.12.1.0")]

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
    Button pair;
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
        panel.Text="糖点连接助手 1.12.1";panel.StartPosition=FormStartPosition.CenterScreen;
        panel.Font=new Font("Microsoft YaHei UI",10);panel.BackColor=paper;
        panel.FormBorderStyle=FormBorderStyle.FixedSingle;panel.MaximizeBox=false;
        panel.AutoScaleDimensions=new SizeF(96,96);panel.AutoScaleMode=AutoScaleMode.Dpi;
        panel.ClientSize=new Size(590,526);panel.Icon=Icon.ExtractAssociatedIcon(Exe);
        TextAt("糖点连接助手",28,19,330,18,true);
        TextAt("在同一局域网内，用手机扫描配对码。",30,64,352,10);
        ActionAt("Agent 协作",404,32,140,Collaboration,true);
        TextAt("Codex",46,121,300,14,true);
        codex=TextAt("",46,159,350,10);
        pair=ActionAt("配对与设备",404,126,140,ShowCode);
        project=TextAt("",46,212,340,10,true);
        ActionAt("文件夹共享",404,200,140,Pick);
        desktop=ActionAt("启动并连接",404,266,140,OpenDesktop,true);
        desktopHint=TextAt("",46,276,346,10);
        TextAt("DSH NEXT",46,366,300,14,true);
        dsh=TextAt("",46,403,348,10);
        ActionAt("配对与设备",404,376,140,ShowDsh);
        auto=new CheckBox {Text="登录 Windows 后启动",AutoSize=true,ForeColor=ink};
        auto.Location=new Point(30,469);panel.Controls.Add(auto);
        using(var key=Registry.CurrentUser.OpenSubKey(RunKey)) auto.Checked=key!=null && (string)key.GetValue(title)==StartupCommand();
        auto.Click+=(s,e)=>{
            try { using(var key=Registry.CurrentUser.CreateSubKey(RunKey)) {
                if(auto.Checked) key.SetValue(title,StartupCommand());else key.DeleteValue(title,false);
            }} catch(Exception ex) {auto.Checked=!auto.Checked;MessageBox.Show(ex.Message,title);}
        };
        TextAt("关闭窗口后保留托盘服务",318,470,254,10);
        panel.FormClosing+=(s,e)=>{if(!exiting && e.CloseReason==CloseReason.UserClosing){e.Cancel=true;panel.Hide();}};
        panel.Paint+=(s,e)=>{
            var g=e.Graphics;float k=panel.ClientSize.Width/590f;g.ScaleTransform(k,k);
            Tile(g,new Rectangle(22,102,546,228),Color.White,20);
            Tile(g,new Rectangle(22,346,546,99),Color.White,20);
            g.DrawLine(Pens.WhiteSmoke,46,190,544,190);g.DrawLine(Pens.WhiteSmoke,46,252,544,252);
        };
        menu.Font=panel.Font;
        menu.Items.Add("打开连接助手",null,(s,e)=>Show());menu.Items.Add(new ToolStripSeparator());
        dshItem=(ToolStripMenuItem)menu.Items.Add("DSH NEXT",null,(s,e)=>ShowDsh());
        codexItem=(ToolStripMenuItem)menu.Items.Add("Codex",null,(s,e)=>ShowCode());
        menu.Items.Add("停止 Codex 共享",null,(s,e)=>{if(child!=null && !afterExit && opening==null && !joining)Toggle();});
        var advanced=(ToolStripMenuItem)menu.Items.Add("高级选项");
        advanced.DropDownItems.Add("独立终端（不连接桌面窗口）…",null,(s,e)=>OpenTerminal());
        menu.Items.Add("打开 DSH 插件目录",null,(s,e)=>Process.Start("explorer.exe",Path.Combine(Runtime,"plugin")));
        menu.Items.Add("文件夹共享…",null,(s,e)=>Pick());menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出连接助手",null,(s,e)=>ExitThread());
        tray.Text="糖点连接助手";tray.Icon=panel.Icon;tray.ContextMenuStrip=menu;tray.Visible=true;
        tray.MouseClick+=(s,e)=>{if(e.Button==MouseButtons.Left) Show();};
        var handle=panel.Handle;
        if(root!="" && Directory.Exists(root) && !File.Exists(Paused)) Launch(false);
        timer.Tick+=(s,e)=>{if(wake.WaitOne(0)) Show(); Update();};timer.Start();Update();
        if(!quiet) Show();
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
        bool ready=Listening(2222);
        dsh.Text=ready?"端口 2222 已监听":"等待 DSH NEXT 启用连接插件";
        dshItem.Text="DSH NEXT   ·   "+(ready?"配对与设备":"连接说明");
        if(waiting && !File.Exists(request)) waiting=false;
        if(waiting && (DateTime.UtcNow-dshSent).TotalSeconds>3){waiting=false;File.Delete(request);DshHelp();}
        bool external=child==null && Listening(2223);
        string info=external?"端口 2223 已占用，等待旧服务退出":child==null?(failure!=""?failure:"未启动"):status=="ready"?"已启动   ·   "+online+" 台在线":status=="busy"?"端口占用，等待重试":status=="offline"?"等待局域网连接":"正在启动…";
        bool connected=child!=null && linked && status=="ready";
        codex.Text=opening!=null?"等待原版桌面连接…":(child==null?"":linked?"桌面 · ":terminalPort>0?"独立终端 · ":"独立服务 · ")+info;codexItem.Text="Codex   ·   "+(child!=null?"配对与设备":"打开连接");
        bool stop=child!=null && (linked || terminalPort>0);
        desktop.Enabled=afterExit || (!joining && opening==null && !external);
        desktop.Text=afterExit?"取消等待":opening!=null || joining?"连接中…":stop?"停止共享":"启动并连接";
        desktop.BackColor=stop && !afterExit?Color.FromArgb(254,234,232):blue;
        desktop.ForeColor=stop && !afterExit?Color.FromArgb(166,52,43):Color.White;
        desktopHint.Text=afterExit?"退出 Codex 后将自动重新打开":opening!=null || joining?"正在连接桌面服务":failure!=""?failure:writerConflict?"对话正在使用，草稿已保留":connected?"已连接，可直接从手机发送消息":terminalPort>0?"已连接独立终端":child!=null?"服务已开启，等待连接桌面":root.Length==0?"选择文件夹后连接桌面":"准备就绪，可启动桌面共享";
        project.Text=root.Length>0?(extra.Length==0?Path.GetFileName(root):Path.GetFileName(root)+" 等 "+(extra.Length+1)+" 个文件夹"):"尚未选择共享文件夹";
        pair.Text=external?"如何切换":"配对与设备";
    }
    void DshHelp(){Show();MessageBox.Show(panel,"打开 DSH NEXT → 插件 → SugarDot 局域网连接 → 连接手机。\n\n托盘直达需要插件 1.8.0，更新后请在空闲时重新加载插件。",title);}
    void ShowDsh(){
        if(!Listening(2222)){DshHelp();return;}
        if(waiting)return;
        File.WriteAllText(request,"");dshSent=DateTime.UtcNow;waiting=true;
    }
    void Pick(){
        if(opening!=null || joining || afterExit)return;
        using(var form=new Form{Text="文件夹共享",Font=panel.Font,ClientSize=new Size(690,608),BackColor=paper,StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false}){
            var titleLabel=new Label{Text="共享文件夹",Left=24,Top=18,Width=320,Height=38,Font=new Font(panel.Font.FontFamily,16,FontStyle.Bold),ForeColor=ink};
            var search=new TextBox{Left=80,Top=79,Width=402,BorderStyle=BorderStyle.None,AccessibleName="搜索文件夹名称或路径"};
            var add=new SoftButton{Text="＋ 添加文件夹",Left=508,Top=66,Width=158,Height=44};StyleButton(add,false);
            var list=new ListBox{Left=30,Top=131,Width=630,Height=384,DrawMode=DrawMode.OwnerDrawFixed,ItemHeight=64,BorderStyle=BorderStyle.None,IntegralHeight=false,SelectionMode=SelectionMode.MultiSimple,AccessibleName="共享文件夹，多选"};
            var ok=new SoftButton{Left=492,Top=540,Width=174,Height=44,DialogResult=DialogResult.OK};StyleButton(ok,true);
            var note=new Label{Left=24,Top=536,Width=454,Height=64,ForeColor=gray,Text="首个选中的文件夹用于新对话，共享包含子目录。\n变更共享范围后，需要重新配对。"};
            var filter=new CheckBox{Text="只看已选",AutoSize=true,Left=550,Top=25,ForeColor=gray};
            var empty=new Label{Text="正在查找最近使用的文件夹…",TextAlign=ContentAlignment.MiddleCenter,ForeColor=gray,BackColor=Color.White,Left=55,Top=278,Width=580,Height=50};
            form.Controls.AddRange(new Control[]{titleLabel,search,add,list,note,ok,filter,empty});empty.BringToFront();
            form.Paint+=(sender,e)=>{var g=e.Graphics;g.ScaleTransform(form.ClientSize.Width/690f,form.ClientSize.Height/608f);
                Tile(g,new Rectangle(24,66,472,44),Color.White,14);Tile(g,new Rectangle(24,124,642,398),Color.White,16);
                using(var pen=new Pen(gray,2)){g.DrawEllipse(pen,43,78,14,14);g.DrawLine(pen,55,90,61,96);}
            };
            var selected=new System.Collections.Generic.List<string>(Roots());
            var paths=new System.Collections.Generic.Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
            foreach(var dir in selected)paths[dir]=Path.GetFileName(dir);
            var shown=new System.Collections.Generic.List<string>();
            bool loading=true,rebuilding=false;
            Action count=()=>{ok.Text="确认共享  ·  "+selected.Count;ok.Enabled=selected.Count>0;};
            Action render=()=>{
                rebuilding=true;list.BeginUpdate();list.Items.Clear();shown.Clear();
                foreach(var dir in selected.Concat(paths.Keys).Distinct(StringComparer.OrdinalIgnoreCase)){
                    bool chosen=selected.Contains(dir,StringComparer.OrdinalIgnoreCase);
                    if(filter.Checked && !chosen)continue;
                    string label=Path.GetFileName(dir)+"    "+dir+"    "+paths[dir];
                    if(label.IndexOf(search.Text.Trim(),StringComparison.OrdinalIgnoreCase)<0)continue;
                    shown.Add(dir);int i=list.Items.Add(label);list.SetSelected(i,chosen);
                }
                empty.Visible=shown.Count==0;empty.Text=loading?"正在查找最近使用的文件夹…":filter.Checked?"没有符合条件的已选文件夹":"没有匹配的文件夹，可手动添加";
                list.EndUpdate();rebuilding=false;count();
            };
            list.DrawItem+=(sender,e)=>{
                if(e.Index<0 || e.Index>=shown.Count)return;
                var dir=shown[e.Index];bool chosen=list.GetSelected(e.Index);
                var g=e.Graphics;var save=g.Save();g.TranslateTransform(e.Bounds.X,e.Bounds.Y);float k=e.Bounds.Height/64f;g.ScaleTransform(k,k);int w=(int)(e.Bounds.Width/k);
                g.FillRectangle(Brushes.White,0,0,w,64);
                if(chosen)Tile(g,new Rectangle(2,2,w-4,60),Color.FromArgb(236,243,255),13);
                Tile(g,new Rectangle(18,20,16,14),Color.FromArgb(224,153,52),3);
                Tile(g,new Rectangle(18,24,31,21),Color.FromArgb(250,191,85),4);
                Tile(g,new Rectangle(w-40,22,20,20),chosen?blue:Color.FromArgb(215,222,234),6);
                if(!chosen)Tile(g,new Rectangle(w-38,24,16,16),Color.White,4);
                else using(var pen=new Pen(Color.White,2)){g.DrawLines(pen,new[]{new Point(w-36,32),new Point(w-31,36),new Point(w-24,27)});}
                var format=TextFormatFlags.NoPrefix|TextFormatFlags.SingleLine|TextFormatFlags.VerticalCenter;
                using(var bold=new Font(panel.Font,FontStyle.Bold))using(var small=new Font(panel.Font.FontFamily,9)){
                    TextRenderer.DrawText(g,Path.GetFileName(dir),bold,new Rectangle(64,7,w-133,25),ink,format|TextFormatFlags.EndEllipsis|TextFormatFlags.PreserveGraphicsTranslateTransform);
                    TextRenderer.DrawText(g,dir,small,new Rectangle(64,31,w-133,24),gray,format|TextFormatFlags.PathEllipsis|TextFormatFlags.PreserveGraphicsTranslateTransform);
                }
                g.Restore(save);if((e.State&DrawItemState.Focus)!=0)e.DrawFocusRectangle();
            };
            list.SelectedIndexChanged+=(sender,e)=>{if(rebuilding)return;
                for(int i=0;i<shown.Count;i++){
                    string dir=shown[i];bool isOn=list.GetSelected(i);
                    if(!isOn)selected.RemoveAll(x=>String.Equals(x,dir,StringComparison.OrdinalIgnoreCase));
                    else if(!selected.Contains(dir,StringComparer.OrdinalIgnoreCase))selected.Add(dir);
                }
                count();if(filter.Checked)list.BeginInvoke((Action)(()=>{if(!form.IsDisposed)render();}));
            };
            filter.CheckedChanged+=(sender,e)=>render();
            search.TextChanged+=(sender,e)=>render();
            add.Click+=(sender,e)=>{using(var dialog=new FolderBrowserDialog{SelectedPath=root,ShowNewFolderButton=false}){
                if(dialog.ShowDialog(form)!=DialogResult.OK)return;
                var dir=dialog.SelectedPath;
                if(dir==Path.GetPathRoot(dir)||dir.StartsWith(@"\\")||String.Equals(dir,Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase)){MessageBox.Show(form,"请选择本地项目子目录。");return;}
                paths[dir]=Path.GetFileName(dir);if(!selected.Contains(dir,StringComparer.OrdinalIgnoreCase))selected.Add(dir);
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
            form.Shown+=(sender,e)=>search.Focus();render();if(form.ShowDialog(panel)!=DialogResult.OK||selected.Count==0)return;
            if(selected.SequenceEqual(Roots(),StringComparer.OrdinalIgnoreCase))return;
            if(selected.Any(x=>!Directory.Exists(x))){MessageBox.Show(panel,"请取消勾选不存在的目录。");return;}
            if(child!=null && MessageBox.Show(panel,"变更共享文件夹将断开当前 Codex 连接，继续？",title,MessageBoxButtons.OKCancel)!=DialogResult.OK)return;
            Stop();root=selected[0];extra=selected.Skip(1).ToArray();File.WriteAllLines(Settings,Roots());Update();
        }
    }
    string[] extra=new string[0];
    string[] Roots(){return new[]{root}.Concat(extra).Where(x=>x.Length>0).ToArray();}
    void ShowCode(){
        if(opening!=null)return;
        if(child==null)Launch(true);else Send("show");
    }
    void Toggle(){
        if(child==null)return;
        if(online>0 && MessageBox.Show(panel,"手机正在连接，停止 Codex 共享？",title,MessageBoxButtons.OKCancel)!=DialogResult.OK)return;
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
        if(!desktop.Enabled){Show();return;}if(child!=null && (linked || terminalPort>0)){Toggle();return;}failure="";if(!Directory.Exists(root)){Pick();if(!Directory.Exists(root))return;}
        if(DesktopRunning()){
            if(MessageBox.Show(panel,"当前桌面独立运行。确认后，请在 10 分钟内保存工作并完全退出 Codex。助手会等你退出后自动重新打开桌面并连接手机。\n\n切换时手机连接会短暂中断，请先结束手机任务。不会自动发送草稿或文件。",title,MessageBoxButtons.OKCancel,MessageBoxIcon.Information,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
            afterExit=true;deadline=DateTime.UtcNow.AddMinutes(10);Show();Update();return;
        }
        if(MessageBox.Show(panel,"将用本次启动专用的连接程序打开原版 Codex。手机继续按已有配对和项目授权访问。切换会断开助手现有连接，请确认任务已经结束。退出桌面会停止本次共享。",title,MessageBoxButtons.OKCancel,MessageBoxIcon.Information,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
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
        if(!Directory.Exists(root)){MessageBox.Show(panel,"请先选择共享文件夹。",title);return;}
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
        File.WriteAllLines(Settings,Roots());File.Delete(Paused);failure="";status="";online=0;pendingShow=show;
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
            var parts=e.Data.Split(':');if(parts.Length!=2)return;
            if(parts[0]=="linked" || parts[0]=="link-error"){
                joining=false;linked=parts[0]=="linked";failure=linked?"":"桌面连接失败，可重试";Update();return;
            }
            if(parts[0]=="writer"){
                writerConflict=parts[1]=="1";
                if(writerConflict && !afterExit && (DateTime.UtcNow-lastReminder).TotalSeconds>60){
                    lastReminder=DateTime.UtcNow;
                    tray.ShowBalloonTip(5000,"手机未接入对话",linked?"其他 Codex 进程仍在使用此对话。":"请打开糖点连接助手，点「启动并连接」。",ToolTipIcon.Warning);
                }
                Update();return;
            }
            if(parts[0]=="terminal" && session!=null && int.TryParse(parts[1],out terminalPort)){StartTerminal();return;}
            if(parts[0]=="missing"){failure="未检测到 Codex，请先安装并登录";if(pendingShow)Show();return;}
            if(parts[0]=="panel-error"){MessageBox.Show("配对窗口打开失败，请检查 Windows PowerShell。",title);return;}
            status=parts[0];int.TryParse(parts[1],out online);Update();if(pendingShow){pendingShow=false;Send("show");}
        }));};
        p.ErrorDataReceived+=(s,e)=>{};
        p.Exited+=(s,e)=>{if(!exiting)panel.BeginInvoke((Action)(()=>{if(child==p){joining=false;linked=false;child=null;if(failure=="")failure="服务已退出，请检查项目与配对存储";p.Dispose();Update();}}));};
        try{child=p;p.Start();p.BeginOutputReadLine();p.BeginErrorReadLine();}catch(Exception e){child=null;p.Dispose();MessageBox.Show(e.Message,title);}
        Update();
    }
    void Stop(){joining=false;linked=false;session=null;terminalPort=0;var p=child;if(p==null)return;Send("stop");child=null;try{p.StandardInput.Close();p.WaitForExit(3000);}catch(InvalidOperationException){}p.Dispose();}
    protected override void ExitThreadCore(){exiting=true;timer.Stop();StopService(ref relay);StopService(ref broker);Stop();tray.Visible=false;tray.Dispose();panel.Dispose();base.ExitThreadCore();}
}
