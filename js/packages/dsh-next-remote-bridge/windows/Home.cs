using System;
using System.IO;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Diagnostics;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows.Forms;

partial class Bridge {
    static readonly Version AppVersion=typeof(Bridge).Assembly.GetName().Version;
    string dataFolder,shareFolder,inbox;
    readonly string shareSetting=Path.Combine(Home,"transfer.txt");
    static string[] PrepareData(string dir){
        var folders=new[]{Path.Combine(dir,"工作空间","默认项目"),Path.Combine(dir,"文件互传"),Path.Combine(dir,"附件","图片"),Path.Combine(dir,"附件","文件")};
        foreach(var path in folders){
            var info=Directory.CreateDirectory(path);
            for(var part=info;part!=null;part=part.Parent)
                if((part.Attributes&FileAttributes.ReparsePoint)!=0)throw new IOException("数据目录不能是链接");
        }
        return folders;
    }
    void InitFolders(){
        string setting=Path.Combine(Home,"data-root.txt");
        string prior=File.Exists(setting)?File.ReadAllText(setting).Trim():"";
        var choices=DriveInfo.GetDrives().Where(d=>d.DriveType==DriveType.Fixed && d.IsReady)
            .OrderBy(d=>d.Name==@"D:\"?0:d.Name==Path.GetPathRoot(Environment.SystemDirectory)?2:1)
            .Select(d=>Path.Combine(d.Name,"SugarDot","连接助手"));
        if(prior!="")choices=new[]{prior};
        foreach(string dir in choices){
            try{
                var paths=PrepareData(dir);
                if(prior=="")File.WriteAllText(setting,dir);
                dataFolder=dir;
                if(String.IsNullOrWhiteSpace(root)){
                    root=paths[0];
                    if(!File.Exists(Settings))File.WriteAllText(Settings,root);
                }
                shareFolder=File.Exists(shareSetting)?File.ReadAllText(shareSetting).Trim():paths[1];
                if(!File.Exists(shareSetting))File.WriteAllText(shareSetting,shareFolder);
                inbox=Path.GetDirectoryName(paths[2]);return;
            }catch(IOException){}catch(UnauthorizedAccessException){}
        }
        throw new IOException("无法创建助手数据目录。请检查磁盘连接和写入权限。\n"+prior);
    }
    void OpenDir(string dir){
        if(!Directory.Exists(dir)){MessageBox.Show(panel,"目录不可用，请检查磁盘或重新选择。",title);return;}
        Process.Start("explorer.exe","\""+dir+"\"");
    }
    static bool AllowedFolder(string dir){
        return !(dir.StartsWith(@"\\") || dir==Path.GetPathRoot(dir) || dir.Equals(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),StringComparison.OrdinalIgnoreCase) || (Home+"\\").StartsWith(dir.TrimEnd('\\')+"\\",StringComparison.OrdinalIgnoreCase) || (dir+"\\").StartsWith(Home+"\\",StringComparison.OrdinalIgnoreCase));
    }
    void PhoneFolders(){
        if(opening!=null || joining || afterExit){MessageBox.Show(panel,"请等待 Codex 连接完成。",title);return;}
        using(var f=Sheet("手机项目目录 · Codex",410)){
            Hint(f,"手机侧栏点文件夹，可选项目或子目录新建 Codex 对话。直接点新建使用默认项目。",18,56);
            var list=new ListBox{HorizontalScrollbar=true,IntegralHeight=false,AccessibleName="允许手机访问的项目"};
            list.SetBounds(22,80,418,152);f.Controls.Add(list);
            list.Items.Add("默认  ·  "+root);list.Items.AddRange(extra);
            Item(f,"添加文件夹",22,244,202,()=>{
                using(var pick=new FolderBrowserDialog{Description="选择允许手机访问的项目",SelectedPath=dataFolder}){
                    if(pick.ShowDialog(f)!=DialogResult.OK)return;
                    string dir=Path.GetFullPath(pick.SelectedPath);
                    if(!AllowedFolder(dir)){MessageBox.Show(f,"请选择独立的本地项目子目录。",title);return;}
                    if(!dir.Equals(root,StringComparison.OrdinalIgnoreCase) && !list.Items.Cast<string>().Skip(1).Contains(dir,StringComparer.OrdinalIgnoreCase))list.Items.Add(dir);
                }
            });
            var remove=Item(f,"移除所选",238,244,202,()=>{if(list.SelectedIndex>0)list.Items.RemoveAt(list.SelectedIndex);});
            remove.Enabled=false;list.SelectedIndexChanged+=(o,e)=>remove.Enabled=list.SelectedIndex>0;
            Hint(f,"用于指定新聊天的位置。扫码连接自动查找已有聊天。",296,54);
            Item(f,"取消",22,355,202,()=>f.Close());
            Item(f,"保存范围",238,355,202,()=>{
                var dirs=list.Items.Cast<string>().Skip(1).ToArray();
                if(!dirs.SequenceEqual(extra)){
                    if(!SaveProjects(root,dirs))return;
                }
                f.Close();
            },true);
            f.ShowDialog(panel);
        }
    }
    void PowerShellInfo(){
        using(var f=Sheet("手机 PowerShell · 内置 SSH",248)){
            Hint(f,"选择已连接的服务，在「我的设备」中选中手机，点击「开启 SSH」。手机在远程主机的齿轮中打开 PowerShell。",18,76);
            Hint(f,"自动使用扫码配对信息，无需配置 Windows 登录或端口。关闭 SSH 会结束该手机在此服务上的终端。",96,70);
            Item(f,"Codex 设备",22,182,200,()=>{f.Close();ShowCode();},true).Enabled=codexDevices.Enabled;
            Item(f,"DSH NEXT 设备",234,182,206,()=>{f.Close();ShowDsh();}).Enabled=DshActive();
            f.ShowDialog(panel);
        }
    }
    void ChooseShare(){
        if(fileService!=null){MessageBox.Show(panel,"请先关闭文件共享和电脑工具，再更换目录。",title);return;}
        using(var pick=new FolderBrowserDialog{SelectedPath=shareFolder,Description="选择允许已配对手机收发文件的本地子目录"}){
            if(pick.ShowDialog(panel)!=DialogResult.OK)return;
            var dir=Path.GetFullPath(pick.SelectedPath);
            if(!AllowedFolder(dir)){
                MessageBox.Show(panel,"请选择独立的本地数据子目录。",title);return;
            }
            try{File.WriteAllText(shareSetting,dir);shareFolder=dir;RenderFiles();}
            catch(IOException){MessageBox.Show(panel,"无法保存目录。",title);}
            catch(UnauthorizedAccessException){MessageBox.Show(panel,"没有保存权限。",title);}
        }
    }
    sealed class SwitchButton:Button {
        public bool On;
        public SwitchButton(){DoubleBuffered=true;FlatStyle=FlatStyle.Flat;FlatAppearance.BorderSize=0;BackColor=Color.White;Cursor=Cursors.Hand;}
        protected override void OnPaint(PaintEventArgs e){
            var g=e.Graphics;g.Clear(Color.White);float scale=Width/56f;g.ScaleTransform(scale,scale);
            Tile(g,new Rectangle(4,6,48,26),Enabled?(On?Color.FromArgb(42,96,216):Color.FromArgb(181,193,211)):Color.FromArgb(218,225,237),13);
            g.FillEllipse(Brushes.White,On?29:7,9,20,20);
            g.ResetTransform();if(Focused && ShowFocusCues)ControlPaint.DrawFocusRectangle(g,ClientRectangle);
        }
    }
    static void SetToggle(Button b,bool value){
        var sw=(SwitchButton)b;
        sw.AccessibleDescription=value?"已开启":"已关闭";
        if(sw.On!=value){sw.On=value;sw.Invalidate();}
    }
    sealed class Card:Panel {
        public Color Fill=Color.White;
        public Card(){DoubleBuffered=true;BackColor=paper;}
        protected override void OnPaintBackground(PaintEventArgs e){e.Graphics.Clear(paper);Bridge.Tile(e.Graphics,ClientRectangle,Fill,(int)(18*e.Graphics.DpiX/96f));}
    }
    static Label Caption(Control parent,string value,int x,int y,int width,int height,float size,Color color,bool bold=false){
        var l=new Label{Text=value,ForeColor=color,BackColor=Color.Transparent,AutoEllipsis=true,UseMnemonic=false,TextAlign=ContentAlignment.MiddleLeft,Font=new Font("Microsoft YaHei UI",size,bold?FontStyle.Bold:FontStyle.Regular)};
        l.SetBounds(x,y,width,height);parent.Controls.Add(l);return l;
    }
    Button ActionButton(Control parent,string label,int x,int y,int width,Action click,bool primary=false){
        var b=new SoftButton{Text=label};StyleButton(b,primary);b.SetBounds(x,y,width,36);
        if(parent is Card)b.Tag=((Card)parent).Fill;
        if(!primary){b.BackColor=parent is Card?Color.FromArgb(242,246,253):paper;b.ForeColor=parent is Card?blue:ink;}
        b.Click+=(s,e)=>click();parent.Controls.Add(b);return b;
    }
    Button Switch(Control parent,string name,int x,int y,Action toggle){
        var b=new SwitchButton{AccessibleName=name,Text=name};b.SetBounds(x,y,56,38);b.Click+=(s,e)=>toggle();parent.Controls.Add(b);return b;
    }
    static Card Block(Control parent,int x,int y,int width,int height){
        var c=new Card();c.SetBounds(x,y,width,height);parent.Controls.Add(c);return c;
    }
    static void Glyph(Control parent,int x,int y,int type){
        var logo=new Panel{BackColor=Color.White};logo.SetBounds(x,y,42,42);parent.Controls.Add(logo);
        Color color=new[]{Color.FromArgb(33,67,103),Color.FromArgb(48,97,218),Color.FromArgb(38,104,209),Color.FromArgb(126,84,193),Color.FromArgb(14,137,117)}[type];
        logo.Paint+=(s,e)=>{
            var g=e.Graphics;g.ScaleTransform(logo.Width/42f,logo.Height/42f);Tile(g,new Rectangle(0,0,42,42),Color.FromArgb(23,color),13);
            using(var pen=new Pen(color,2.1f){StartCap=LineCap.Round,EndCap=LineCap.Round,LineJoin=LineJoin.Round}){
                if(type==0){g.DrawLines(pen,new[]{new Point(11,15),new Point(17,21),new Point(11,27)});g.DrawLine(pen,20,27,31,27);}
                if(type==1){g.DrawPolygon(pen,new[]{new Point(21,10),new Point(32,17),new Point(32,26),new Point(21,32),new Point(10,26),new Point(10,17)});g.DrawLine(pen,10,17,21,23);g.DrawLine(pen,21,23,32,17);g.DrawLine(pen,21,23,21,31);}
                if(type==2){g.DrawPolygon(pen,new[]{new Point(10,13),new Point(18,13),new Point(21,16),new Point(32,16),new Point(32,29),new Point(10,29)});g.DrawLine(pen,10,20,32,20);}
                if(type==3){g.DrawRectangle(pen,10,12,22,15);g.DrawLine(pen,21,27,21,31);g.DrawLine(pen,16,31,26,31);}
                if(type==4){g.DrawEllipse(pen,10,11,22,8);foreach(int yy in new[]{15,21}){g.DrawLine(pen,10,yy,10,yy+6);g.DrawLine(pen,32,yy,32,yy+6);g.DrawArc(pen,10,yy+2,22,8,0,180);}}
            }
        };
    }
    Image brandImage;
    void BuildHome(){
        using(var img=Image.FromFile(Path.Combine(Runtime,"plugin","icon.png")))brandImage=new Bitmap(img);
        panel.Disposed+=(s,e)=>brandImage.Dispose();
        panel.SuspendLayout();panel.ClientSize=new Size(750,500);panel.AutoScroll=true;
        ActionButton(panel,"设置",16,10,66,General);ActionButton(panel,"关于",84,10,66,About);
        updateButton=ActionButton(panel,"",158,10,220,()=>Process.Start(Releases),true);
        updateButton.Visible=false;
        Button manage=null;manage=ActionButton(panel,"设备管理",611,10,115,()=>devices.Show(manage,0,manage.Height));
        var main=Block(panel,24,60,348,388);
        Caption(main,"用糖点扫码连接",12,10,324,38,14,ink,true).TextAlign=ContentAlignment.MiddleCenter;
        picture=new PictureBox{BackColor=Color.White,SizeMode=PictureBoxSizeMode.Zoom,AccessibleName="扫码连接"};
        picture.SetBounds(28,48,292,292);main.Controls.Add(picture);
        scanNote=Caption(main,"正在查找助手…",32,100,284,178,11,gray);
        scanNote.TextAlign=ContentAlignment.MiddleCenter;scanNote.BringToFront();
        ActionButton(main,"刷新二维码",95,342,158,ScanHosts);
        Caption(panel,"可用助手",395,62,300,38,14,ink,true);
        var hosts=Block(panel,390,108,336,198);
        hosts.Paint+=(s,e)=>e.Graphics.DrawLine(Pens.WhiteSmoke,20,hosts.Height/2,hosts.Width-20,hosts.Height/2);
        Glyph(hosts,14,14,0);Glyph(hosts,14,113,1);
        Caption(hosts,"Codex",69,8,140,28,12,ink,true);codex=Caption(hosts,"",69,36,245,25,9,gray);
        desktopHint=Caption(hosts,"",16,61,300,28,9,gray);
        desktop=Switch(hosts,"Codex",261,13,QuickCodex);
        Caption(hosts,"DSH NEXT",69,107,165,28,12,ink,true);dsh=Caption(hosts,"",69,135,245,25,9,gray);
        Caption(hosts,"在 DSH NEXT 中启用糖点插件即可连接",16,160,305,28,9,gray);
        dshDevices=Switch(hosts,"DSH NEXT",261,112,()=>ControlDsh(!DshActive()));
        ActionButton(panel,"连接选项",394,311,151,CodexOptions);ActionButton(panel,"插件管理",559,311,166,DshOptions);
        scanHint=Caption(panel,"",397,353,328,90,10,gray);
        var advanced=new Panel{Visible=false};advanced.SetBounds(0,500,750,300);panel.Controls.Add(advanced);
        Caption(advanced,"局域网共享",27,4,145,34,12,ink,true);fileHint=Caption(advanced,"",176,4,545,34,9,gray);
        string[] names={"文件共享","电脑工具","模型共享"};string[] desc={"浏览、预览和双向收发文件","打包、处理视频和本机问答","选择供手机使用的电脑模型"};
        for(int i=0;i<3;i++){
            var card=Block(advanced,24+i*238,46,226,124);Glyph(card,14,14,i+2);
            Caption(card,names[i],65,15,89,38,11,ink,true);Caption(card,desc[i],17,58,196,24,9,gray);
            if(i==0){filesOnlyButton=Switch(card,names[i],157,16,()=>ToggleFiles(false));ActionButton(card,"打开目录",12,82,94,()=>OpenDir(shareFolder));ActionButton(card,"更换目录",113,82,98,ChooseShare);}
            if(i==1){fileButton=Switch(card,names[i],157,16,()=>ToggleFiles(true));ActionButton(card,"工具说明",12,82,94,FileDetails);ActionButton(card,"工具设置",113,82,98,ToolsOptions);}
            if(i==2){modelButton=Switch(card,names[i],157,16,()=>{if(models!=null)StopModels();else ModelShare();});ActionButton(card,"管理模型",14,82,196,ModelShare);}
        }
        var more=Block(advanced,24,180,702,66);
        ActionButton(more,"Agent 协作",16,16,148,Collaboration);ActionButton(more,"Antigravity",182,16,150,()=>Collaboration(true));
        ActionButton(more,"DSH Web",350,16,150,()=>MessageBox.Show(panel,"在手机的远程主机中粘贴 DSH Web 登录链接，或扫描官方连接码。请勿转发登录链接。","DSH Web"));
        ActionButton(more,"手机 PowerShell",518,16,166,PowerShellInfo);
        bool expanded=false;Button fold=null;
        fold=ActionButton(panel,"高级设置  ﹀",24,457,132,()=>{
            expanded=!expanded;fold.Text=expanded?"高级设置  ︿":"高级设置  ﹀";advanced.Visible=expanded;
            FitHome(expanded);if(expanded)panel.ScrollControlIntoView(more);else panel.AutoScrollPosition=Point.Empty;
        });
        Caption(panel,"Windows 版   "+AppVersion,501,458,221,36,9,gray).TextAlign=ContentAlignment.MiddleRight;
        panel.ResumeLayout();panel.Shown+=(s,e)=>FitHome(false);
    }
    void FitHome(bool expanded){
        var area=Screen.FromControl(panel).WorkingArea;
        float k;using(var g=panel.CreateGraphics())k=g.DpiX/96f;
        panel.ClientSize=new Size((int)(750*k),Math.Min((int)((expanded?758:500)*k),area.Height-panel.Height+panel.ClientSize.Height-12));
        panel.Top=Math.Max(area.Top,Math.Min(panel.Top,area.Bottom-panel.Height));
    }
    const string Releases="https://github.com/yan450863-ui/SugarDot/releases/latest";
    static Version ReleaseVersion(string body){
        var match=Regex.Match(body,@"(?:桌面连接助手|糖点连接助手|SugarDotBridge(?:\.exe)?)\s*[vV]?([0-9]+(?:\.[0-9]+){3})\b");
        Version result;return match.Success && Version.TryParse(match.Groups[1].Value,out result)?result:null;
    }
    Button updateButton;
    static Version CheckRelease(){
        using(var wc=new WebClient()){
            wc.Encoding=Encoding.UTF8;wc.Headers[HttpRequestHeader.UserAgent]="SugarDotBridge/"+AppVersion;
            ServicePointManager.SecurityProtocol|=SecurityProtocolType.Tls12;
            var release=new System.Web.Script.Serialization.JavaScriptSerializer().Deserialize<ReleaseInfo>(wc.DownloadString("https://api.github.com/repos/yan450863-ui/SugarDot/releases/latest"));
            return release.assets!=null && release.assets.Any(a=>a.name=="SugarDotBridge.exe") ? ReleaseVersion(release.body??"") : null;
        }
    }
    async System.Threading.Tasks.Task CheckUpdates(bool automatic){
        Version version;
        try{version=await System.Threading.Tasks.Task.Run((Func<Version>)CheckRelease);}
        catch(Exception){
            if(!automatic)lastCheck="暂时无法检查更新，请重试或打开发布页。";
            return;
        }
        if(exiting || (automatic && version==null))return;
        string result=version==null?"发布页缺少助手版本或安装包，请手动查看。":
            version>AppVersion?"发现新版本 "+version+"，请前往发布页下载。":
            version==AppVersion?"已是最新正式版。":"当前版本高于正式版 "+version+"。";
        lastCheck=DateTime.Now.ToString("HH:mm")+"  ·  "+result;
        if(version==null)return;
        updateButton.Text="下载新版助手 "+version;
        updateButton.Visible=version>AppVersion;
        if(automatic && version>AppVersion && !panel.Visible)
            tray.ShowBalloonTip(5000,"糖点连接助手有新版本", "打开助手即可下载 "+version+"。",ToolTipIcon.Info);
    }
    public class ReleaseInfo{public string body{get;set;} public AssetInfo[] assets{get;set;}}
    public class AssetInfo{public string name{get;set;}}
    string lastCheck="启动时自动检查 GitHub 正式版，仅提示更新。";
    void About(){
        using(var f=Sheet("关于糖点连接助手",425)){
            var img=new PictureBox{Image=brandImage,SizeMode=PictureBoxSizeMode.Zoom};img.SetBounds(199,26,64,64);f.Controls.Add(img);
            Caption(f,"糖点连接助手",12,101,438,38,17,ink,true).TextAlign=ContentAlignment.MiddleCenter;
            Caption(f,"Windows x64   ·   v"+AppVersion,12,143,438,26,10,gray).TextAlign=ContentAlignment.MiddleCenter;
            var card=Block(f,22,187,418,81);
            Caption(card,"适配手机端",18,8,160,29,10,gray);Caption(card,"SugarDot 4.1.9 (164)",166,8,234,29,10,ink,true).TextAlign=ContentAlignment.MiddleRight;
            Caption(card,"内置 DSH NEXT 插件",18,43,190,29,10,gray);Caption(card,"1.13.0-lan.14",218,43,182,29,10,ink,true).TextAlign=ContentAlignment.MiddleRight;
            var statusLine=Hint(f,lastCheck,278,53);statusLine.TextAlign=ContentAlignment.MiddleCenter;
            Button check=null;check=Item(f,"检查更新",22,343,202,async ()=>{
                check.Enabled=false;statusLine.Text="正在检查连接助手版本…";
                await CheckUpdates(false);
                if(!f.IsDisposed){statusLine.Text=lastCheck;check.Enabled=true;}
            },true);
            Item(f,"打开发布页",238,343,202,()=>Process.Start(Releases));
            f.ShowDialog(panel);
        }
    }
}
