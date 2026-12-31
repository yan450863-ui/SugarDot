using System;
using System.IO;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Drawing;
using System.Diagnostics;
using System.Windows.Forms;
using System.Threading.Tasks;
using System.Collections.Generic;
partial class Bridge {
    bool useCodex=true,useDsh=true,controlling;
    string invitationId;
    TaskCompletionSource<string> invitation;
    static readonly string ScopeFile=Path.Combine(Home,"services.txt");
    static readonly string Reconnect=Path.Combine(Home,"resume-codex.flag");
    void QuickCodex(){
        if(afterExit){afterExit=false;Update();return;}
        if(child!=null){Toggle();return;}
        if(opening==null && !joining)Launch(true);
    }
    void ReadScope(){
        string scope=File.Exists(ScopeFile)?File.ReadAllText(ScopeFile).Trim():"both";
        useCodex=scope!="dsh";useDsh=scope!="codex";
    }
    Form Sheet(string caption,int h){
        return new Form{Text=caption,StartPosition=FormStartPosition.CenterParent,ClientSize=new Size(462,h),Font=panel.Font,Icon=panel.Icon,BackColor=paper,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,AutoScaleDimensions=new SizeF(96,96),AutoScaleMode=AutoScaleMode.Dpi};
    }
    Button Item(Form f,string caption,int x,int y,int width,Action run,bool primary=false){
        var button=new SoftButton{Text=caption};button.SetBounds(x,y,width,40);StyleButton(button,primary);
        button.Click+=(sender,e)=>run();f.Controls.Add(button);return button;
    }
    Label Hint(Form f,string value,int y,int h){
        var label=new Label{Text=value,ForeColor=gray,UseMnemonic=false};label.SetBounds(22,y,420,h);f.Controls.Add(label);return label;
    }
    async Task LoadPhones(ComboBox services,ComboBox phones,string username=null,string permission=null,bool enable=false){
        int service=services.SelectedIndex;
        phones.Items.Clear();phones.Enabled=services.Enabled=false;
        try{
            var host=service==1?child:service==2?fileService:relay;
            var result=service==0?await DshRequest("permissions",username,permission,enable):host==null?"":await Invite(host,json.Serialize(new {username,permission,enable}));
            if(!result.StartsWith("[")){
                phones.Items.Add(service==0?"请重载新版插件":"请先开启服务");
                if(permission!=null)MessageBox.Show(panel,"未能确认授权变更，请刷新。",title);
            }else{
                foreach(var row in json.Deserialize<Dictionary<string,object>[]>(result)){
                    var id=(string)row["username"];
                    var label=((bool)row["online"]?"● ":"○ ")+row["name"]+" · "+id.Substring(Math.Max(0,id.Length-6)).ToUpperInvariant();
                    phones.Items.Add(new PhoneGrant{Label=label,Row=row});
                    if(id==username)phones.SelectedIndex=phones.Items.Count-1;
                }
                if(phones.Items.Count==0)phones.Items.Add("暂无配对");
            }
        }catch(Exception){phones.Items.Add("读取失败，请刷新");}
        finally{
            if(phones.SelectedIndex<0 && phones.Items.Count>0)phones.SelectedIndex=0;
            phones.Enabled=services.Enabled=true;
        }
    }
    class PhoneGrant{
        public string Label;
        public Dictionary<string,object> Row;
        public override string ToString(){return Label;}
    }
    void PhoneActions(ComboBox services,ComboBox phones){
        var phone=phones.SelectedItem as PhoneGrant;
        if(phone==null){MessageBox.Show(panel,"请先开启服务并选择已配对的手机。",title);return;}
        var popup=new ContextMenuStrip{Font=panel.Font};
        Action<string,string,string> add=(key,label,warning)=>{
            bool remove=key=="remove";
            if(!remove && !phone.Row.ContainsKey(key))return;
            bool enable=!remove && !(bool)phone.Row[key];
            var item=new ToolStripMenuItem(label){Checked=!remove && !enable};
            if(key=="full" && !(bool)phone.Row["control"])item.Enabled=false;
            item.Click+=async(o,e)=>{
                if((remove||enable) && MessageBox.Show(panel,phone.Label+"\n"+warning,services.Text,MessageBoxButtons.OKCancel,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
                await LoadPhones(services,phones,(string)phone.Row["username"],key,enable);
            };
            popup.Items.Add(item);
        };
        add("control","切换权限","允许这台手机切换会话权限？");
        add("full","完全访问","允许这台手机确认后使用完全访问，可执行命令和访问项目外文件？");
        add("terminal","SSH 终端","允许这台手机以当前 Windows 用户身份执行 PowerShell 命令？");
        add("files","文件共享","允许这台手机在原文件范围内浏览和收发文件？");
        add("remote","远程协作","允许这台手机通过中继使用已授权功能？开启后请先在局域网重新连接一次。");
        add("coop","协作","允许这台手机进行 Agent 协作？");
        if(popup.Items.Count>0)popup.Items.Add(new ToolStripSeparator());
        add("remove","解除配对","断开并撤销这台手机对此服务的访问？");
        popup.Closed+=(o,e)=>panel.BeginInvoke((Action)popup.Dispose);
        popup.Show(phones,0,phones.Height);
    }
    void General(){
        using(var f=Sheet("设置",465)){
            Hint(f,"扫码时可用的助手",18,27);
            var c=new CheckBox{Text="Codex",Checked=useCodex,Left=24,Top=50,Width=166};
            var d=new CheckBox{Text="DSH NEXT",Checked=useDsh,Left=226,Top=50,Width=194};
            f.Controls.AddRange(new Control[]{c,d});
            EventHandler persist=(o,e)=>{
                if(!c.Checked&&!d.Checked){((CheckBox)o).Checked=true;return;}
                try{File.WriteAllText(ScopeFile,c.Checked?(d.Checked?"both":"codex"):"dsh");ReadScope();}
                catch(IOException){MessageBox.Show(f,"无法保存总控设置。");}
            };
            c.Click+=persist;d.Click+=persist;
            Hint(f,"对话附件  ·  "+inbox,92,48).AutoEllipsis=true;
            Item(f,"打开图片",22,145,200,()=>OpenDir(Path.Combine(inbox,"图片")));
            Item(f,"打开文件",234,145,206,()=>OpenDir(Path.Combine(inbox,"文件")));
            Item(f,"共享目录",22,197,200,()=>{f.Close();ChooseShare();});
            Item(f,"打开数据目录",234,197,206,()=>OpenDir(dataFolder));
            var resume=new CheckBox{Text="登录 Windows 后在后台恢复 Codex 连接",Checked=File.Exists(Reconnect),Left=23,Top=261,Width=410};
            resume.Click+=(o,e)=>{
                try{if(resume.Checked){File.WriteAllText(Reconnect,"1");File.Delete(Paused);}else File.Delete(Reconnect);}
                catch(Exception){resume.Checked=File.Exists(Reconnect);MessageBox.Show(f,"无法保存自动连接设置。");}
            };
            f.Controls.Add(resume);
            auto.Location=new Point(23,300);f.Controls.Add(auto);
            if(!String.Equals(inbox,Home,StringComparison.OrdinalIgnoreCase)){
                foreach(string category in new[]{"图片","文件"}){
                    string old=Path.Combine(Home,category);
                    if(Directory.Exists(old))Item(f,"旧"+category,category=="图片"?22:128,349,98,()=>OpenDir(old));
                }
            }
            Item(f,"完成",234,349,206,()=>f.Close(),true);
            Hint(f,"手动断开后不会自动恢复。文件共享和电脑工具可分别关闭。",409,30);
            try{f.ShowDialog(panel);}finally{f.Controls.Remove(auto);}
        }
    }
    static string PluginVersion {
        get { return (string)new System.Web.Script.Serialization.JavaScriptSerializer()
            .Deserialize<Dictionary<string,object>>(File.ReadAllText(Path.Combine(Runtime,"plugin","package.json")))["version"]; }
    }
    class PluginInfo {
        public string current {get;set;}
        public string button {get;set;}
        public bool available {get;set;}
        public string error {get;set;}
    }
    static PluginInfo PluginAction(string action){
        // Use the running host's profile, including custom data directories.
        using(var query=new System.Management.ManagementObjectSearcher("SELECT ExecutablePath,CommandLine FROM Win32_Process WHERE Name='DSH NEXT.exe'"))
        using(var processes=query.Get())foreach(System.Management.ManagementObject process in processes){
            var match=System.Text.RegularExpressions.Regex.Match((string)process["CommandLine"]??"",
                @"app\.asar[\\/]lib[\\/]host\.js""?\s+(?:""[^""]+""|\S+)\s+""?(.+?[\\/]profiles[\\/][^""\s]+)""?(?:\s|$)");
            if(!match.Success)continue;
            var args="plugin-manager.cjs \""+process["ExecutablePath"]+"\" \""+match.Groups[1].Value+"\" "+action;
            var start=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),args){WorkingDirectory=Runtime,UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,StandardOutputEncoding=Encoding.UTF8};
            using(var child=Process.Start(start))return new System.Web.Script.Serialization.JavaScriptSerializer().Deserialize<PluginInfo>(child.StandardOutput.ReadToEnd());
        }
        return new PluginInfo{error="请先启动 DSH NEXT，再打开插件管理"};
    }
    void DshOptions(){
        using(var f=Sheet("DSH NEXT · 插件管理",204)){
            var status=Hint(f,"正在检查插件…",22,70);
            Item(f,"打开插件文件夹",22,116,200,async ()=>{
                var dir=await DshRequest("directory");
                if(!f.IsDisposed)OpenDir(Path.IsPathRooted(dir) && Directory.Exists(dir)?dir:Path.Combine(Runtime,"plugin"));
            });
            Button update=null;
            Func<bool,Task> check=async install=>{
                update.Enabled=false;
                if(install){status.Text="正在安装配套插件…";f.ControlBox=false;}
                try{
                    var info=await Task.Run(()=>PluginAction(install?"install":"check"));
                    if(f.IsDisposed)return;
                    if(info.error!=null){status.Text=info.error;update.Text="重新检查";update.Enabled=true;return;}
                    if(install){await DshRequest("reload");await Task.Delay(1200);}
                    var reply=info.current==""?"":await DshRequest("version");
                    if(f.IsDisposed)return;
                    var active=reply==info.current && reply!="";
                    var state=active?await DshRequest("status"):reply;
                    if(f.IsDisposed)return;
                    var message=info.current==""?"尚未安装":!active && !info.available ? "请在 DSH NEXT 中热重载" :
                        state=="active"?"已连接":state=="inactive"?"已加载，监听已关闭":"未连接";
                    status.Text=message+"    "+info.current+"\r\n配套版本    "+PluginVersion;
                    update.Text=info.button;update.Enabled=info.available;
                }catch(Exception){if(!f.IsDisposed){status.Text="无法检查插件，请确认 DSH NEXT 正常运行";update.Text="重新检查";update.Enabled=true;}}
                finally{if(install)f.ControlBox=true;}
            };
            update=Item(f,"检查中…",234,116,206,async ()=>await check(update.Text!="重新检查"),true);
            update.Enabled=false;
            f.Shown+=async (s,e)=>await check(false);
            f.ShowDialog(panel);
        }
    }
    bool DshActive(){return Listening(2222) && !File.Exists(Path.Combine(Home,"dsh-paused.flag"));}
    async Task<string> DshRequest(string action,string username=null,string permission=null,bool enable=false){
        var id=Guid.NewGuid().ToString("N");var path=Path.Combine(Home,"ctl-"+id);var tmp=path+".part";
        try{
            var security=new PipeSecurity();security.SetAccessRuleProtection(true,false);
            security.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User,PipeAccessRights.FullControl,AccessControlType.Allow));
            using(var pipe=new NamedPipeServerStream("SugarDot-"+id,PipeDirection.InOut,1,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,security)){
                var wait=Task.Factory.FromAsync(pipe.BeginWaitForConnection,pipe.EndWaitForConnection,null);
                File.WriteAllText(tmp,json.Serialize(new {action,username,permission,enable}),new UTF8Encoding(false));File.Move(tmp,path);
                if(await Task.WhenAny(wait,Task.Delay(3700))!=wait)return "";
                await wait;
                using(var reader=new StreamReader(pipe,Encoding.UTF8)){
                    var line=reader.ReadLineAsync();if(await Task.WhenAny(line,Task.Delay(1800))!=line)return "";
                    return await line??"";
                }
            }
        }catch{return "";}finally{try{File.Delete(path);File.Delete(tmp);}catch(IOException){}catch(UnauthorizedAccessException){}}
    }
    async void ControlDsh(bool start){
        if(controlling)return;controlling=true;Update();
        var answer=await DshRequest(start?"start":"stop");if(exiting)return;
        controlling=false;dshTimeout=answer!="active" && answer!="inactive";Update();
        if(dshTimeout)MessageBox.Show(panel,"未收到 DSH 插件回应。请在 DSH NEXT 中启用或重新加载新版插件。","DSH NEXT");
        else if(start && answer!="active")MessageBox.Show(panel,"未开始监听，请检查局域网和端口 2222。","DSH NEXT");
    }
    bool ReceiveInvite(string line){
        if(!line.StartsWith("invite:"))return false;
        var parts=line.Split(':');if(parts.Length==3 && parts[1]==invitationId && invitation!=null){
            try{invitation.TrySetResult(Encoding.UTF8.GetString(Convert.FromBase64String(parts[2])));}catch(FormatException){invitation.TrySetResult("");}
        }
        return true;
    }
    async Task<string> Invite(Process service,string permissions=null){
        invitationId=Guid.NewGuid().ToString("N");invitation=new TaskCompletionSource<string>();
        var requestTask=invitation.Task;
        service.StandardInput.WriteLine(permissions==null?"invite:"+invitationId:"permissions:"+invitationId+":"+Convert.ToBase64String(Encoding.UTF8.GetBytes(permissions)));
        return await Task.WhenAny(requestTask,Task.Delay(3000))==requestTask?await requestTask:"";
    }
    PictureBox picture;
    Label scanNote,scanHint;
    bool scanning,workReady,workStarting;
    string scanState;
    DateTime expires, refreshAfter;
    long lastScan = LastScan();
    static long LastScan(){
        long stamp=0;
        for(int port=2222;port<=2224;port++)stamp=Math.Max(stamp,File.GetLastWriteTimeUtc(Path.Combine(Home,"qr-used-"+port)).Ticks);
        return stamp;
    }
    void ShowScan(){
        using(var f=Sheet("扫码连接",458)){
            f.BackColor=Color.White;
            picture=new PictureBox{BackColor=Color.White,SizeMode=PictureBoxSizeMode.Zoom,AccessibleName="糖点配对二维码"};
            picture.SetBounds(85,14,292,292);f.Controls.Add(picture);
            scanNote=Caption(f,"正在查找助手…",42,74,378,172,11,gray);
            scanNote.TextAlign=ContentAlignment.MiddleCenter;scanNote.BringToFront();
            scanHint=Caption(f,"请仅用自己的手机扫码。",22,308,418,82,10,gray);
            scanHint.TextAlign=ContentAlignment.MiddleCenter;
            ActionButton(f,"刷新二维码",89,400,136,ScanHosts).Tag=Color.White;
            var close=ActionButton(f,"关闭",237,400,136,()=>f.Close(),true);
            close.Tag=Color.White;f.CancelButton=close;
            f.Shown+=(s,e)=>ScanHosts();
            try{f.ShowDialog(panel);}finally{ClearScan();picture=null;}
        }
    }
    void ClearScan(){
        if(picture==null)return;
        scanState=null;
        var old=picture.Image;picture.Image=null;if(old!=null)old.Dispose();
        scanNote.Visible=true;scanHint.Text="请仅用自己的手机扫码。";
    }
    void ScanHosts(){
        ClearScan();
        if(SharingEnabled && fileService==null)ShareFiles();
        Update();
    }
    void UpdateScan(bool codexReady,bool dshReady){
        if(picture==null || !picture.Visible)return;
        var used=LastScan();
        if(used!=lastScan){
            lastScan=used;
            ClearScan();
            // The phone pairs the selected assistant first, then the sharing service.
            refreshAfter=DateTime.UtcNow.AddSeconds(10);
        }
        if(DateTime.UtcNow<refreshAfter){scanNote.Text="二维码已使用，正在准备新二维码…";return;}
        if(scanning)return;
        if(workStarting || (useCodex && child!=null && (status=="" || status=="starting"))){
            ClearScan();scanNote.Text="正在查找助手…";return;
        }
        var state=(codexReady?"c":"")+(dshReady?"d":"")+(workReady?SharingName():"");
        if(state==scanState && DateTime.UtcNow<expires)return;
        ClearScan();scanState=state;
        if(!codexReady && !dshReady){
            scanNote.Text=child==null && Listening(2223)?"请先关闭旧版连接助手，再开启 Codex。":"暂无可连接的助手。请返回主窗口开启助手，或检查电脑网络。";
            return;
        }
        GenerateScan(codexReady,dshReady);
    }
    async void GenerateScan(bool codexReady,bool dshReady){
        scanning=true;scanNote.Text="正在生成二维码…";
        expires=DateTime.UtcNow.AddSeconds(15);
        try{
            var codes=new List<string>();var names=new List<string>();
            if(codexReady){var code=await Invite(child);if(exiting || scanState==null)return;if(code.StartsWith("SugarDot/1 ")){codes.Add(code);names.Add("Codex");}}
            if(dshReady){var code=await DshRequest("chat");if(code.StartsWith("SugarDot/1 ")){codes.Add(code);names.Add("DSH NEXT");}}
            if(exiting || !panel.Visible || scanState==null)return;
            if(codes.Count==0){scanNote.Text="暂时无法连接。请检查网络或更新 DSH NEXT 插件。";return;}
            Func<string,string> host=code=>json.Deserialize<Dictionary<string,object>>(code.Substring(11))["host"].ToString();
            if(codes.Count==2 && host(codes[0])!=host(codes[1])){
                scanNote.Text="两个助手使用不同网络，请先关闭其中一个。";return;
            }
            if(workReady && fileService!=null){
                var work=await Invite(fileService);
                if(exiting || scanState==null)return;
                if(!work.StartsWith("SugarDot/1 ") || host(work)!=host(codes[0])){
                    scanNote.Text="共享服务尚未就绪，请检查网络后刷新。";return;
                }
                codes.Add(work);
            }
            if(exiting || !panel.Visible || scanState==null)return;
            picture.Image=RenderCode(codes.Count==1?codes[0]:"SugarDotPair/1 "+json.Serialize(codes.ToArray()));
            scanNote.Visible=false;expires=DateTime.UtcNow.AddSeconds(285);
            scanHint.Text=(names.Count==2?"扫码后在手机上选择助手。":"扫码连接 "+names[0]+"。")+"仅限本人扫码。新设备可续聊全部未归档对话。"+
                (codes.Count>names.Count?SharingName()+"已开启。":SharingEnabled?"共享服务未就绪，请检查局域网共享。":"")+
                (fileSharing?"可浏览本机磁盘。":"");
        }catch{if(!exiting && scanState!=null)scanNote.Text="生成失败，请刷新二维码。";}
        finally{scanning=false;}
    }
}
