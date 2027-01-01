using System;
using System.IO;
using System.Linq;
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
    static bool RemoteAvailable(){
        return File.Exists(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"SugarDot","Connect","host.key"));
    }
    static readonly string[] ServiceNames={"DSH NEXT","Codex","共享","仅协作"};
    class PhoneGrant {
        public int Service;
        public Dictionary<string,object> Row;
        public string Id {get{return (string)Row["username"];}}
        public string Suffix {get{return Id.Substring(Math.Max(0,Id.Length-6)).ToUpperInvariant();}}
        public string Group {get{object g;return Row.TryGetValue("group",out g)?g as string:null;}}
        public bool Legacy {get{return String.IsNullOrWhiteSpace(Group);}}
        public string Key {get{return Legacy?Service+":"+Id:"group:"+Group;}}
        public string Label {get{return Row["name"]+(Legacy?" · "+Suffix:"");}}
        public bool On(string key){object value;return Row.TryGetValue(key,out value) && true.Equals(value);}
    }
    async Task<PhoneGrant[]> PhoneRows(int service,PhoneGrant phone=null,string permission=null,bool enable=false){
        var username=phone==null?null:phone.Id;
        string result;
        if(service==0){
            if(!DshActive())return null;
            result=await DshRequest("permissions",username,permission,enable);
        }else{
            var host=service==1?child:service==2?fileService:relay;
            if(host==null || host.HasExited)return null;
            result=await Invite(host,json.Serialize(new {username,permission,enable}));
        }
        if(!result.StartsWith("["))throw new IOException();
        return json.Deserialize<Dictionary<string,object>[]>(result).Select(row=>new PhoneGrant{Service=service,Row=row}).ToArray();
    }
    void MyDevices(){
        using(var f=Sheet("我的设备",460)){
            f.ClientSize=new Size(546,460);
            var heading=Caption(f,"我的设备",18,10,336,38,12,ink,true);
            var list=new Panel{AutoScroll=true};list.SetBounds(16,106,522,344);f.Controls.Add(list);
            var state=Caption(f,"",18,48,510,54,9,gray);
            var rows=new List<PhoneGrant>();
            string selected=null;
            Action render=null;
            var back=ActionButton(f,"‹ 返回",358,11,82,()=>{selected=null;render();});
            Func<PhoneGrant[],string,bool,Task> reload=null;
            var refresh=ActionButton(f,"刷新",448,11,80,async()=>await reload(null,null,false));
            render=()=>{
                var detail=rows.Where(p=>p.Key==selected).ToArray();
                if(detail.Length==0)selected=null;
                back.Visible=selected!=null;
                heading.Text=selected==null?"我的设备":detail[0].Label+" · 权限管理";
                list.SuspendLayout();list.AutoScrollPosition=Point.Empty;
                while(list.Controls.Count>0)list.Controls[0].Dispose();
                float scale=list.Width/522f;
                int top=0;
                Action<Card> append=card=>{
                    card.Scale(new SizeF(scale,scale));card.Top=top;
                    top=card.Bottom+(int)(10*scale);
                };
                if(selected!=null){
                    foreach(var phone in detail)append(PermissionCard(f,list,phone,reload));
                }else foreach(var group in rows.GroupBy(p=>p.Key)){
                    var device=group.ToArray();var first=device[0];
                    var card=Block(list,0,0,496,90);
                    bool online=device.Any(p=>p.On("online"));
                    Caption(card,first.Label,16,10,216,30,11,ink,true);
                    Caption(card,online?"在线":"离线",234,10,50,30,9,online?Color.SeaGreen:gray);
                    Caption(card,String.Join(" · ",device.Select(p=>ServiceNames[p.Service]).Distinct()),16,46,268,30,9,gray);
                    var capable=device.Where(p=>p.Row.ContainsKey("remote")).ToArray();
                    bool on=capable.Any(p=>p.On("remote"));
                    bool partial=on && device.Any(p=>!p.On("remote"));
                    bool canComplete=partial && capable.Length==device.Length && RemoteAvailable();
                    ActionButton(card,"权限管理 ›",376,canComplete?7:27,106,()=>{selected=first.Key;render();});
                    if(canComplete)ActionButton(card,"全部开启",376,47,106,async()=>await reload(capable.Where(p=>!p.On("remote")).ToArray(),"remote",true));
                    string label=capable.Length==0?"不支持远程":partial?"部分远程开启":"允许远程";
                    Caption(card,label,282,8,90,26,9,gray).TextAlign=ContentAlignment.MiddleCenter;
                    var toggle=Switch(card,first.Label+" · "+(on?"关闭远程":"开启远程"),299,36,async()=>{
                        var changes=capable.Where(p=>p.On("remote")==on).ToArray();
                        await reload(changes,"remote",!on);
                    });
                    SetToggle(toggle,on);toggle.Enabled=capable.Length>0 && (on || RemoteAvailable());
                    append(card);
                }
                if(rows.Count==0){
                    var empty=Caption(list,"未找到配对设备",0,0,496,178,11,gray);
                    empty.TextAlign=ContentAlignment.MiddleCenter;empty.Scale(new SizeF(scale,scale));
                }
                list.ResumeLayout();
            };
            reload=async(targets,key,enable)=>{
                refresh.Enabled=back.Enabled=list.Enabled=false;
                state.Text=key==null?"正在读取设备…":"正在更新权限…";
                var failed=new List<string>();
                int scroll=-list.AutoScrollPosition.Y;
                if(targets!=null)f.ControlBox=false;
                if(targets!=null)foreach(var p in targets){
                    try{
                        if(key=="remote" && enable && !RemoteAvailable())throw new IOException();
                        var result=await PhoneRows(p.Service,p,key,enable);
                        var match=result==null?null:result.FirstOrDefault(r=>r.Id==p.Id);
                        if(result==null || (key=="remove"?match!=null:match==null || !match.Row.ContainsKey(key) || match.On(key)!=enable))failed.Add(ServiceNames[p.Service]);
                    }catch(Exception){failed.Add(ServiceNames[p.Service]);}
                }
                if(targets!=null)f.ControlBox=true;
                rows.Clear();var off=new List<string>();var errors=new List<string>();
                for(int i=0;i<ServiceNames.Length;i++){
                    try{
                        var result=await PhoneRows(i);
                        if(result==null)off.Add(ServiceNames[i]);else rows.AddRange(result);
                    }catch(Exception){errors.Add(i==0?"DSH NEXT（请更新或重载插件）":ServiceNames[i]);}
                    if(f.IsDisposed)return;
                }
                var notes=new List<string>();
                if(failed.Count>0)notes.Add((failed.Count<targets.Length?"部分已更新，":"")+String.Join("、",failed)+" 未确认，请刷新");
                else if(key!=null)notes.Add(key=="remove"?"已解除配对":key=="remote" && enable && targets.Any(p=>p.Legacy)?"已授权，请在同一局域网重连一次":enable?"已开启":"已关闭");
                if(errors.Count>0)notes.Add("读取失败："+String.Join("、",errors));
                if(!RemoteAvailable())notes.Add("本机未配置远程");
                if(rows.Any(p=>!p.Row.ContainsKey("remote")))notes.Add("部分服务不支持远程，请更新");
                if(off.Count>0)notes.Add(String.Join("、",off)+" 未运行，授权不变");
                state.ForeColor=failed.Count+errors.Count>0?Color.Firebrick:gray;
                state.Text=notes.Count==0?"仅管理运行中的服务":String.Join(" · ",notes);
                var previous=selected;
                render();refresh.Enabled=back.Enabled=list.Enabled=true;
                if(previous==selected)list.AutoScrollPosition=new Point(0,scroll);
            };
            f.Shown+=async(o,e)=>await reload(null,null,false);
            f.ShowDialog(panel);
        }
    }
    Card PermissionCard(Form f,Panel list,PhoneGrant phone,Func<PhoneGrant[],string,bool,Task> reload){
        var card=Block(list,0,0,496,56);
        string name=ServiceNames[phone.Service]+" · "+phone.Suffix;
        Caption(card,name,16,10,252,36,10,ink,true);
        Caption(card,phone.On("online")?"在线":"离线",286,10,68,36,9,gray);
        int count=0;
        Action<string,string,string> add=(key,label,warning)=>{
            bool remove=key=="remove";
            if(!remove && !phone.Row.ContainsKey(key))return;
            bool enable=!remove && !phone.On(key);
            Action change=async()=>{
                if((remove||enable) && MessageBox.Show(f,phone.Label+"\n"+warning,name,MessageBoxButtons.OKCancel,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.OK)return;
                await reload(new[]{phone},key,enable);
            };
            if(remove){ActionButton(card,label,376,10,106,change).ForeColor=Color.Firebrick;return;}
            int x=16+count%2*244,y=51+count/2*44;count++;
            Caption(card,label,x,y,148,38,10,ink);
            var toggle=Switch(card,name+" · "+label,x+164,y,change);
            SetToggle(toggle,!enable);
            if(key=="full" && !phone.On("control") || key=="remote" && enable && !RemoteAvailable())toggle.Enabled=false;
            card.Height=y+49;
        };
        add("control","切换权限","允许这台手机切换会话权限？");
        add("full","完全访问","允许这台手机确认后使用完全访问，可执行命令和访问项目外文件？");
        add("terminal","SSH 终端","允许这台手机以当前 Windows 用户身份执行 PowerShell 命令？");
        add("files","文件共享","允许这台手机在原文件范围内浏览和收发文件？");
        add("remote","允许远程","允许这台手机通过中继使用已授权功能？"+(phone.Legacy?"开启后请在同一局域网重连一次。":""));
        add("coop","协作","允许这台手机进行 Agent 协作？");
        add("remove","解除配对","断开并撤销这台手机对此服务的访问？");
        return card;
    }
    void General(){
        using(var f=Sheet("设置",465)){
            Hint(f,"扫码连接的服务",18,27);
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
    async void CheckDshVersion(){
        string current=await DshRequest("version");
        Version installed,bundled;
        dshUpdate=current=="" || Version.TryParse(current.Replace("-lan.","."),out installed)
            && Version.TryParse(PluginVersion.Replace("-lan.","."),out bundled) && installed<bundled;
    }
    void DshOptions(){
        using(var f=Sheet("DSH NEXT · 插件管理",204)){
            var status=Hint(f,"正在检查插件…",22,70);
            Item(f,"打开插件文件夹",22,116,200,async ()=>{
                var dir=await DshRequest("directory");
                if(!f.IsDisposed)OpenDir(Path.IsPathRooted(dir) && Directory.Exists(dir)?dir:Path.Combine(Runtime,"plugin"));
            });
            Button update=null;
            string running="";
            Func<bool,Task> check=async install=>{
                update.Enabled=false;
                if(install){status.Text="正在安装配套插件…";f.ControlBox=false;}
                try{
                    var info=await Task.Run(()=>PluginAction(install?"install":"check"));
                    if(f.IsDisposed)return;
                    if(info.error!=null){status.Text=info.error;update.Text="重新检查";update.Enabled=true;return;}
                    // Older versions await their own shutdown when asked to reload through the pipe.
                    Version prior;
                    if(install && Version.TryParse(running.Replace("-lan.","."),out prior) && prior>=new Version(1,13,0,19)){
                        await DshRequest("reload");await Task.Delay(1200);
                    }
                    running=info.current==""?"":await DshRequest("version");
                    if(f.IsDisposed)return;
                    var active=running==info.current && running!="";
                    var state=active?await DshRequest("status"):running;
                    if(f.IsDisposed)return;
                    var pending=!active && !info.available && info.current!="";
                    var message=info.current==""?"尚未安装":pending ? (running==""?"请重启 DSH NEXT":"请在 DSH NEXT 中热重载") :
                        state=="active"?"已连接":state=="inactive"?"已加载，监听已关闭":"未连接";
                    status.Text=message+"    "+info.current+"\r\n配套版本    "+PluginVersion;
                    update.Text=pending?"重新检查":info.button;update.Enabled=pending || info.available;
                }catch(Exception){if(!f.IsDisposed){status.Text="无法检查插件，请确认 DSH NEXT 正常运行";update.Text="重新检查";update.Enabled=true;}}
                finally{if(install)f.ControlBox=true;}
            };
            update=Item(f,"检查中…",234,116,206,async ()=>await check(update.Text!="重新检查"),true);
            update.Enabled=false;
            f.Shown+=async (s,e)=>await check(false);
            f.ShowDialog(panel);
            dshChecked=false;
        }
    }
    bool DshActive(){return Listening(2222) && !File.Exists(Path.Combine(Home,"dsh-paused.flag"));}
    async Task<string> DshRequest(string action,string username=null,string permission=null,bool enable=false,string group=null,bool remote=false){
        var id=Guid.NewGuid().ToString("N");var path=Path.Combine(Home,"ctl-"+id);var tmp=path+".part";
        try{
            var security=new PipeSecurity();security.SetAccessRuleProtection(true,false);
            security.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User,PipeAccessRights.FullControl,AccessControlType.Allow));
            using(var pipe=new NamedPipeServerStream("SugarDot-"+id,PipeDirection.InOut,1,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,security)){
                var wait=Task.Factory.FromAsync(pipe.BeginWaitForConnection,pipe.EndWaitForConnection,null);
                var body=group==null?json.Serialize(new {action,username,permission,enable}):json.Serialize(new {action,username,permission,enable,group,remote});
                File.WriteAllText(tmp,body,new UTF8Encoding(false));File.Move(tmp,path);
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
    async Task<string> Invite(Process service,string permissions=null,string group=null,bool remote=false){
        invitationId=Guid.NewGuid().ToString("N");invitation=new TaskCompletionSource<string>();
        var requestTask=invitation.Task;
        var suffix=group==null?"":":"+group+":"+(remote?"1":"0");
        service.StandardInput.WriteLine(permissions==null?"invite:"+invitationId+suffix:"permissions:"+invitationId+":"+Convert.ToBase64String(Encoding.UTF8.GetBytes(permissions)));
        return await Task.WhenAny(requestTask,Task.Delay(3000))==requestTask?await requestTask:"";
    }
    PictureBox picture;
    Label scanNote,scanHint,scanScope;
    bool scanning,workReady,workStarting;
    string scanState;
    DateTime expires;
    CheckBox scanRemote;
    bool scanUsed;
    long lastScan = LastScan();
    static long LastScan(){
        long stamp=0;
        for(int port=2222;port<=2224;port++)stamp=Math.Max(stamp,File.GetLastWriteTimeUtc(Path.Combine(Home,"qr-used-"+port)).Ticks);
        return stamp;
    }
    void ShowScan(){
        using(var f=Sheet("扫码连接",504)){
            f.BackColor=Color.White;
            picture=new PictureBox{BackColor=Color.White,SizeMode=PictureBoxSizeMode.Zoom,AccessibleName="糖点配对二维码"};
            picture.SetBounds(85,14,292,292);f.Controls.Add(picture);
            scanNote=Caption(f,"正在查找服务…",42,74,378,172,11,gray);
            scanNote.TextAlign=ContentAlignment.MiddleCenter;scanNote.BringToFront();
            scanHint=Caption(f,"请仅用自己的手机扫码。",20,344,422,99,9.5f,gray);
            scanHint.TextAlign=ContentAlignment.MiddleCenter;
            scanRemote=new CheckBox{Text="允许远程",ForeColor=ink,AutoSize=true,Checked=RemoteAvailable()};
            scanRemote.Location=new Point(64,315);f.Controls.Add(scanRemote);
            scanScope=Caption(f,"",182,310,240,32,9,gray);
            scanRemote.Click+=(s,e)=>ScanHosts();
            ActionButton(f,"刷新二维码",89,452,136,ScanHosts).Tag=Color.White;
            var close=ActionButton(f,"关闭",237,452,136,()=>f.Close(),true);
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
        lastScan=LastScan();scanUsed=false;
        ClearScan();scanNote.Text="正在生成二维码…";
        if(SharingEnabled && fileService==null)ShareFiles();
        Update();
    }
    void UpdateScan(bool codexReady,bool dshReady){
        if(picture==null || !picture.Visible)return;
        var used=LastScan();
        if(used!=lastScan){
            lastScan=used;scanUsed=true;
            ClearScan();scanRemote.Enabled=false;
            scanNote.Text="已扫码，请等待手机完成配对。";
            scanHint.Text="配对完成后可在「我的设备」查看权限。";
        }
        if(scanUsed)return;
        bool available=RemoteAvailable();
        scanRemote.Enabled=available;
        scanScope.Text=available?"首次登记生效":"本机未配置远程";
        if(!available && scanRemote.Checked){scanRemote.Checked=false;ClearScan();}
        if(scanning)return;
        if(workStarting || (useCodex && child!=null && (status=="" || status=="starting"))){
            ClearScan();scanNote.Text="正在查找服务…";return;
        }
        var state=(codexReady?"c":"")+(dshReady?(dshUpdate?"old":"d"):"")+(workReady?SharingName():"");
        if(state==scanState && DateTime.UtcNow<expires)return;
        ClearScan();scanState=state;
        if(!codexReady && !dshReady){
            scanNote.Text=child==null && Listening(2223)?"请先关闭旧版连接助手，再开启 Codex。":"请先开启 Codex 或 DSH NEXT，并检查电脑网络。";
            return;
        }
        GenerateScan(codexReady,dshReady);
    }
    async void GenerateScan(bool codexReady,bool dshReady){
        scanning=true;scanNote.Text="正在生成二维码…";
        expires=DateTime.UtcNow.AddSeconds(15);
        try{
            var group=Guid.NewGuid().ToString("N");
            bool remote=scanRemote.Checked && RemoteAvailable();
            var codes=new List<string>();var names=new List<string>();
            if(codexReady){var code=await Invite(child,null,group,remote);if(exiting || scanState==null)return;if(code.StartsWith("SugarDot/1 ")){codes.Add(code);names.Add("Codex");}}
            if(dshReady){var code=await DshRequest("chat",null,null,false,group,remote);if(code.StartsWith("SugarDot/1 ")){codes.Add(code);names.Add("DSH NEXT");}}
            if(exiting || !panel.Visible || scanState==null)return;
            if(codes.Count==0){scanNote.Text="暂时无法连接。请检查网络或更新 DSH NEXT 插件。";return;}
            Func<string,string> host=code=>json.Deserialize<Dictionary<string,object>>(code.Substring(11))["host"].ToString();
            if(codes.Count==2 && host(codes[0])!=host(codes[1])){
                scanNote.Text="服务不在同一网络，请检查电脑网络后刷新。";return;
            }
            if(workReady && fileService!=null){
                var work=await Invite(fileService,null,group,remote);
                if(exiting || scanState==null)return;
                if(!work.StartsWith("SugarDot/1 ") || host(work)!=host(codes[0])){
                    scanNote.Text="共享服务尚未就绪，请检查网络后刷新。";return;
                }
                codes.Add(work);
            }
            if(exiting || !panel.Visible || scanState==null)return;
            picture.Image=RenderCode(codes.Count==1?codes[0]:"SugarDotPair/1 "+json.Serialize(codes.ToArray()));
            scanNote.Visible=false;expires=DateTime.UtcNow.AddSeconds(285);
            scanHint.Text=String.Join(" · ",names)+(codes.Count>names.Count?" · "+SharingName():"")+"\n"+
                "仅限本人扫码。新设备可续聊全部未归档对话。"+(fileSharing?"可浏览本机磁盘。":"")+
                (SharingEnabled && codes.Count==names.Count?"共享未就绪。":"")+
                (codexReady && !names.Contains("Codex")?"Codex 未就绪。":"")+
                (dshReady && !names.Contains("DSH NEXT")?"DSH 未就绪，请更新插件。":dshReady && dshUpdate?"请先在「插件管理」更新 DSH NEXT 插件。":"");
        }catch{if(!exiting && scanState!=null)scanNote.Text="生成失败，请刷新二维码。";}
        finally{scanning=false;}
    }
}
