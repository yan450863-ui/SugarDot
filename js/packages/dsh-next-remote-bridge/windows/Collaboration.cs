using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Windows.Forms;
using System.Diagnostics;
using System.Web.Script.Serialization;
using System.Collections.Generic;
using System.Drawing;

partial class Bridge {
    Process broker, relay;
    readonly JavaScriptSerializer json = new JavaScriptSerializer();
    readonly Dictionary<string,Dictionary<string,object>> grants = new Dictionary<string,Dictionary<string,object>>();
    Process NodeService(string script,string args) {
        var info=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"\""+Path.Combine(Runtime,"plugin",script)+"\" "+args){
            UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home,RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true,StandardOutputEncoding=Encoding.UTF8};
        foreach(var v in new[]{"NODE_OPTIONS","NODE_PATH","SUGARDOT_LOCAL_SESSION","SUGARDOT_EXTRA_PROJECTS"})info.EnvironmentVariables.Remove(v);
        var proc=Process.Start(info);proc.BeginErrorReadLine();return proc;
    }
    static void StopService(ref Process service){
        var p=service;service=null;if(p==null)return;
        try{p.StandardInput.Close();p.WaitForExit(2000);}catch{}p.Dispose();
    }
    static bool Seen(string name){
        var paths=(Environment.GetEnvironmentVariable("PATH")??"").Split(';').Select(p=>p.Trim('"')).Where(p=>p.Length>2&&p[1]==':'&&p[2]=='\\');
        string cmd=name.ToLowerInvariant();
        if(name=="DSH NEXT")cmd="dsh";
        if(name=="ClaudeDesktop")return Directory.Exists(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),"Claude"));
        if(name=="Cursor"&&Directory.Exists(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),".cursor")))return true;
        if(name=="Gemini"&&Directory.Exists(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),".gemini")))return true;
        return paths.Any(p=>File.Exists(Path.Combine(p,cmd+".exe"))||File.Exists(Path.Combine(p,cmd+".cmd")));
    }
    async System.Threading.Tasks.Task<Dictionary<string,object>> Exchange(object input){
        if(broker==null||broker.HasExited){
            StopService(ref broker);grants.Clear();broker=NodeService("collaboration.js","--serve");
            if(!json.Deserialize<Dictionary<string,object>>(await broker.StandardOutput.ReadLineAsync()).ContainsKey("ready"))throw new IOException();
        }
        broker.StandardInput.WriteLine(json.Serialize(input));broker.StandardInput.Flush();
        var data=json.Deserialize<Dictionary<string,object>>(await broker.StandardOutput.ReadLineAsync());
        if(data==null||data.ContainsKey("error"))throw new IOException();return data;
    }
    void Collaboration(){Collaboration(false);}
    void Collaboration(bool anti){
        using(var f=new Form{Text="Agent 管理 · MCP 协作",Font=panel.Font,StartPosition=FormStartPosition.CenterParent,ClientSize=new Size(600,500),FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,AutoScaleMode=AutoScaleMode.Dpi}){
            var names=new[]{"DSH NEXT","Codex","Cursor","Gemini","ClaudeDesktop","Claude","OpenCode","Windsurf","Other"};
            var detected=names.Where(n=>n!="Other"&&Seen(n)).ToArray();
            var list=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList};list.Items.AddRange(names);list.SelectedIndex=anti?names.Length-1:0;list.Enabled=!anti;if(anti)f.Text="Antigravity · MCP 设置";
            list.SetBounds(18,62,218,34);f.Controls.Add(list);
            var note=new Label{Text="检测到命令或配置目录："+(detected.Length>0?String.Join("、",detected):"可手动选择")};note.SetBounds(18,16,560,44);f.Controls.Add(note);
            var status=new Label{ForeColor=ink};status.SetBounds(18,106,565,80);f.Controls.Add(status);
            var help=new Label{Text="① 已配对 DSH / Codex 可复用，否则点“仅协作配对”。\n② 生成一次码，在手机本机对话 → 子代理 → 跨设备协作中绑定。\n③ 将 MCP 配置交给可信客户端，重载后可派工、查看手机状态和操作辅助屏。\n手机仅在绑定对话前台接收请求，跟随当前对话权限。退出助手结束协作。"};help.SetBounds(18,349,570,141);f.Controls.Add(help);
            Func<string> agent=()=>list.Text.Replace(" ","");
            Action refresh=()=>{status.Text=grants.ContainsKey(agent())?"协作名称："+agent()+"   一次码："+grants[agent()]["pin"]+"（绑定后失效）":"选择目标后生成接入配置。原生派工请在高级设置开启协作。";};
            list.SelectedIndexChanged+=(s,e)=>refresh();refresh();
            bool working=false;
            f.FormClosing+=(s,e)=>{if(working&&!exiting)e.Cancel=true;};
            Action<string,int,int,string> add=(caption,x,y,op)=>{
                var b=new Button{Text=caption};b.SetBounds(x,y,176,38);f.Controls.Add(b);StyleButton(b,false);
                b.Click+=async(sender,eventArgs)=>{
                    if(working)return;working=true;f.Enabled=false;
                    try{
                        string name=agent(),target=list.Text;
                        if(op=="pair"){
                            if(relay!=null&&relay.HasExited)StopService(ref relay);
                            if(relay==null){if(Listening(2223)){status.Text="已有服务使用 2223，请复用已有 Codex 配对。";return;}
                                relay=NodeService("codex-host.js","--coop");relay.OutputDataReceived+=(o,line)=>{if(line.Data!=null&&!exiting)panel.BeginInvoke((Action)(()=>ReceiveInvite(line.Data)));};
                                relay.BeginOutputReadLine();}
                            var code=await Invite(relay);
                            if(!code.StartsWith("SugarDot/1 ")){status.Text="协作服务尚未就绪，请重试。";return;}
                            using(var qr=Sheet("仅协作扫码",390))using(var image=RenderCode(code)){
                                var view=new PictureBox{Image=image,SizeMode=PictureBoxSizeMode.Zoom};view.SetBounds(85,14,292,292);qr.Controls.Add(view);
                                Hint(qr,"仅授权协作，不授予电脑对话或文件访问。",320,55);qr.ShowDialog(f);
                            }
                            return;
                        }
                        if(op=="stop"){StopService(ref relay);StopService(ref broker);grants.Clear();refresh();return;}
                        if(op=="stdio"||op=="http"){if(!grants.ContainsKey(name)){status.Text="请先生成接入配置。";return;}Clipboard.SetText((string)grants[name][op]);status.Text="配置已复制，含接入凭据，仅粘贴到可信 MCP 客户端。";return;}
                        if(op=="install"||op=="remove"||op=="restore"){
                            if(!new[]{"Cursor","Gemini","ClaudeDesktop"}.Contains(target)){status.Text="该软件请复制配置，在其 MCP 设置中手动接入。";return;}
                            var user=Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
                            var file=target=="Cursor"?Path.Combine(user,".cursor","mcp.json"):target=="Gemini"?Path.Combine(user,".gemini","settings.json"):Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),"Claude","claude_desktop_config.json");
                            if(MessageBox.Show(f,caption+"：\n"+file+"\n备份："+file+".sugardot-backup\n仅支持标准 JSON，请先关闭目标软件。确认继续？",title,MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
                        }
                        if(op=="grant"&&grants.ContainsKey(name)&&MessageBox.Show(f,"重新生成将清空此收件箱，保留已有 stdio 注册。更换客户端请先撤销。继续？",title,MessageBoxButtons.YesNo)!=DialogResult.Yes)return;
                        var data=await Exchange(new {op,name,target});
                        if(op=="grant"){grants[name]=data;refresh();}
                        else if(op=="list"){status.Text="未建立连接";foreach(var item in (object[])data["agents"]){var row=(Dictionary<string,object>)item;if((string)row["name"]==name)status.Text=name+((bool)row["linked"]?" · 手机已绑定":" · 等待手机")+(row.ContainsKey("client")?" · 最近接入："+row["client"]:" · 等待 MCP 客户端");}}
                        else {if(op=="revoke")grants.Remove(name);status.Text=caption+"完成。配置变更后请重载客户端。";}
                    }catch{status.Text="操作未确认。请检查服务、配置格式或同名条目；不要重复发送任务。";}
                    finally{working=false;if(!f.IsDisposed)f.Enabled=true;}
                };
            };
            add("生成接入配置",249,57,"grant");add("检查接入",18,187,"list");add("复制 stdio",207,187,"stdio");add("复制 HTTP",396,187,"http");
            add("安装 / 修复 MCP",18,239,"install");add("移除配置",207,239,"remove");add("还原上次配置",396,239,"restore");
            add("仅协作配对",18,291,"pair");add("撤销当前授权",207,291,"revoke");add("停止协作服务",396,291,"stop");
            f.ShowDialog(panel);
        }
    }
}
