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
    Label scopeText;
    bool useCodex=true,useDsh=true,controlling;
    string invitationId;
    TaskCompletionSource<string> invitation;
    static readonly string ScopeFile=Path.Combine(Home,"services.txt");
    static readonly string Reconnect=Path.Combine(Home,"resume-codex.flag");
    void QuickCodex(){
        if(child!=null || afterExit){OpenDesktop();return;}
        if(opening==null && !joining)Launch(true);
    }
    void ReadScope(){
        string scope=File.Exists(ScopeFile)?File.ReadAllText(ScopeFile).Trim():(DshActive()?"both":"codex");
        useCodex=scope!="dsh";useDsh=scope!="codex";
        scopeText.Text="一键连接  ·  "+(useCodex && useDsh?"Codex   +   DSH NEXT":useCodex?"Codex":"DSH NEXT");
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
    void General(){
        using(var f=Sheet("设置",518)){
            Hint(f,"一键启动与关闭的范围",18,27);
            var c=new CheckBox{Text="Codex",Checked=useCodex,Left=24,Top=50,Width=166};
            var d=new CheckBox{Text="DSH NEXT",Checked=useDsh,Left=226,Top=50,Width=194};
            f.Controls.AddRange(new Control[]{c,d});
            EventHandler persist=(o,e)=>{
                if(!c.Checked&&!d.Checked){((CheckBox)o).Checked=true;return;}
                try{File.WriteAllText(ScopeFile,c.Checked?(d.Checked?"both":"codex"):"dsh");ReadScope();}
                catch(IOException){MessageBox.Show(f,"无法保存总控设置。");}
            };
            c.Click+=persist;d.Click+=persist;
            Item(f,"手机项目目录",22,92,200,()=>{f.Close();PhoneFolders();});
            Item(f,"默认项目文件夹",234,92,206,()=>{f.Close();Pick();});
            Hint(f,"对话附件  ·  "+inbox,145,48).AutoEllipsis=true;
            Item(f,"打开图片",22,198,200,()=>OpenDir(Path.Combine(inbox,"图片")));
            Item(f,"打开文件",234,198,206,()=>OpenDir(Path.Combine(inbox,"文件")));
            Item(f,"共享目录",22,250,200,()=>{f.Close();ChooseShare();});
            Item(f,"打开数据目录",234,250,206,()=>OpenDir(dataFolder));
            var resume=new CheckBox{Text="打开助手时自动恢复 Codex 独立连接",Checked=File.Exists(Reconnect),Left=23,Top=314,Width=410};
            resume.Click+=(o,e)=>{
                try{if(resume.Checked){File.WriteAllText(Reconnect,"1");File.Delete(Paused);}else File.Delete(Reconnect);}
                catch(Exception){resume.Checked=File.Exists(Reconnect);MessageBox.Show(f,"无法保存自动连接设置。");}
            };
            f.Controls.Add(resume);
            auto.Location=new Point(23,353);f.Controls.Add(auto);
            if(!String.Equals(inbox,Home,StringComparison.OrdinalIgnoreCase)){
                foreach(string category in new[]{"图片","文件"}){
                    string old=Path.Combine(Home,category);
                    if(Directory.Exists(old))Item(f,"旧"+category,category=="图片"?22:128,402,98,()=>OpenDir(old));
                }
            }
            Item(f,"完成",234,402,206,()=>f.Close(),true);
            Hint(f,"手动断开后不会自动恢复。文件共享和电脑工具可分别关闭。",462,30);
            try{f.ShowDialog(panel);}finally{f.Controls.Remove(auto);}
        }
    }
    void CodexOptions(){
        using(var f=Sheet("Codex · 连接选项",272)){
            Hint(f,"直接连接无需插件。同步桌面窗口需要先关闭电脑上的 Codex，再由助手重新打开。",20,56);
            Item(f,"打开独立终端",22,88,200,()=>{f.Close();OpenTerminal();});
            cloudButton=Item(f,"检查官方云端",234,88,206,OfficialCloud);
            cloudStatus=Hint(f,"云端会话在官方界面查看。",145,38);
            var sync=Item(f,"同步 Codex 桌面窗口",22,195,418,()=>{
                f.Close();if(child!=null){Toggle();if(child!=null)return;}OpenDesktop();
            },true);
            sync.Enabled=!joining && opening==null && !afterExit && !linked;
            f.ShowDialog(panel);
        }
    }
    void DshOptions(){
        using(var f=Sheet("DSH NEXT · 插件管理",204)){
            Hint(f,"在 DSH NEXT 中添加下方目录并启用插件。升级时请选新版目录并重载。配对和设备管理都在助手首页。",22,70);
            Item(f,"打开插件目录",22,116,200,()=>Process.Start("explorer.exe",Path.Combine(Runtime,"plugin")));
            Item(f,"检查插件",234,116,206,async ()=>{var result=await DshRequest("status");if(!f.IsDisposed)MessageBox.Show(f,result=="active"?"插件已连接":result=="inactive"?"插件已加载，当前未监听":"未收到回应，请更新或重载插件。","DSH NEXT");},true);
            f.ShowDialog(panel);
        }
    }
    bool DshActive(){return Listening(2222) && !File.Exists(Path.Combine(Home,"dsh-paused.flag"));}
    async Task<string> DshRequest(string action){
        var id=Guid.NewGuid().ToString("N");var path=Path.Combine(Home,"ctl-"+id);var tmp=path+".part";
        try{
            var security=new PipeSecurity();security.SetAccessRuleProtection(true,false);
            security.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User,PipeAccessRights.FullControl,AccessControlType.Allow));
            using(var pipe=new NamedPipeServerStream("SugarDot-"+id,PipeDirection.InOut,1,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,security)){
                var wait=Task.Factory.FromAsync(pipe.BeginWaitForConnection,pipe.EndWaitForConnection,null);
                var folder=action=="start" && extra.Length==0 && Directory.Exists(root)?root:"";
                File.WriteAllText(tmp,json.Serialize(new {action,folder}),new UTF8Encoding(false));File.Move(tmp,path);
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
        if(controlling||waiting)return;controlling=true;Update();
        var answer=await DshRequest(start?"start":"stop");if(exiting)return;
        controlling=false;dshTimeout=answer!="active" && answer!="inactive";Update();
        if(dshTimeout)MessageBox.Show(panel,"未收到 DSH 插件回应。请在 DSH NEXT 中启用或重新加载新版插件。","DSH NEXT");
        else if(start && answer!="active")MessageBox.Show(panel,"未开始监听，请检查局域网和端口 2222。","DSH NEXT");
    }
    void AllHosts(bool start){
        if(start && useCodex && !Directory.Exists(root)){Pick();if(!Directory.Exists(root))return;}
        if(useDsh && DshActive()!=start)ControlDsh(start);
        if(useCodex){
            if(start && !afterExit && child==null && opening==null && !joining)QuickCodex();
            if(!start){afterExit=false;opening=null;if(child!=null)Toggle();Update();}
        }
    }
    bool ReceiveInvite(string line){
        if(!line.StartsWith("invite:"))return false;
        var parts=line.Split(':');if(parts.Length==3 && parts[1]==invitationId && invitation!=null){
            try{invitation.TrySetResult(Encoding.UTF8.GetString(Convert.FromBase64String(parts[2])));}catch(FormatException){invitation.TrySetResult("");}
        }
        return true;
    }
    async Task<string> CodexInvite(){
        invitationId=Guid.NewGuid().ToString("N");invitation=new TaskCompletionSource<string>();
        var requestTask=invitation.Task;Send("invite:"+invitationId);
        return await Task.WhenAny(requestTask,Task.Delay(3000))==requestTask?await requestTask:"";
    }
    bool scanning;
    async void ScanHosts(){
        if(scanning)return;
        scanning=true;
        try{
            if(child==null && !DshActive() && opening==null && !joining && !afterExit)AllHosts(true);
            for(int i=0;i<60 && !exiting && (controlling || (child!=null && status!="ready" && status!="offline" && status!="busy"));i++)await Task.Delay(100);
            if(!exiting)ShowScan();
        }finally{scanning=false;}
    }
    void ShowScan(){
        bool cReady=child!=null && status=="ready",dReady=DshActive();
        if(!cReady && !dReady){MessageBox.Show(panel,failure!=""?failure:"连接尚未就绪，请检查局域网和首页的连接状态。","扫码连接");return;}
        using(var f=Sheet("扫码连接这台电脑",592))using(var clock=new System.Windows.Forms.Timer{Interval=1000}){
            var c=new CheckBox{Left=30,Top=16,Width=185,Text="Codex",Checked=cReady,Enabled=cReady};
            var d=new CheckBox{Left=234,Top=16,Width=198,Text="DSH NEXT",Checked=dReady,Enabled=dReady};
            var picture=new PictureBox{Left=56,Top=99,Width=350,Height=350,SizeMode=PictureBoxSizeMode.Zoom,BackColor=Color.White};
            f.Controls.AddRange(new Control[]{c,d,picture});
            Hint(f,"仅供本人手机扫描。新设备可续聊、审批和浏览本机磁盘。重扫保留原权限，SSH 默认关闭。",47,52);
            var note=Hint(f,"",460,62);DateTime until=DateTime.MinValue;
            Action clear=()=>{var old=picture.Image;picture.Image=null;if(old!=null)old.Dispose();clock.Stop();};
            Button refresh=null;
            Func<Task> generate=async ()=>{
                clear();if(!c.Checked&&!d.Checked){note.Text="请选择已启动的主机。";return;}
                note.Text="正在生成一次性配对码…";c.Enabled=d.Enabled=refresh.Enabled=false;
                try{
                    var codes=new List<string>();
                    if(c.Checked)codes.Add(await CodexInvite());
                    if(d.Checked)codes.Add(await DshRequest("invite"));
                    if(f.IsDisposed || !f.Visible)return;
                    if(codes.Exists(code=>!code.StartsWith("SugarDot/1 "))){note.Text="未收到配对码。请检查连接状态或重载 DSH 新版插件。";return;}
                    if(codes.Count==2 && json.Deserialize<Dictionary<string,object>>(codes[0].Substring(11))["host"].ToString()!=json.Deserialize<Dictionary<string,object>>(codes[1].Substring(11))["host"].ToString()){
                        note.Text="两个服务在不同网卡上，请单独扫码。";return;
                    }
                    picture.Image=RenderCode(codes.Count==1?codes[0]:"SugarDotPair/1 "+json.Serialize(codes.ToArray()));
                    until=DateTime.UtcNow.AddSeconds(290);clock.Start();note.Text="打开糖点 → 远程主机 → 扫码。每个服务单独保存凭证。";
                }catch{if(!f.IsDisposed)note.Text="生成失败，请确认插件已经更新。";}
                finally{if(!f.IsDisposed){c.Enabled=cReady;d.Enabled=dReady;refresh.Enabled=true;}}
            };
            clock.Tick+=(o,e)=>{if(DateTime.UtcNow>=until){clear();note.Text="配对码已过期，请刷新。";}};
            refresh=Item(f,"刷新配对码",22,530,196,async ()=>await generate());
            Item(f,"完成",234,530,206,()=>f.Close(),true);
            f.Shown+=async(o,e)=>await generate();c.Click+=async(o,e)=>await generate();d.Click+=async(o,e)=>await generate();
            f.ShowDialog(panel);clear();
        }
    }
}
