using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Windows.Forms;
using System.Text;
using System.Collections.Generic;

partial class Bridge {
    Button modelButton;
    Process models;
    string shareUrl, shareKey;
    string[] sharedIds;
    void StopModels(){
        StopService(ref models);
        shareUrl=shareKey=null; sharedIds=null;
        if(modelButton!=null){modelButton.Text="开始共享";SetToggle(modelButton,false);}
    }
    static bool PrivateNic(System.Net.IPAddress ip){
        var b=ip.GetAddressBytes();return b.Length==4 && (b[0]==10 || b[0]==192 && b[1]==168 || b[0]==172 && b[1]>=16 && b[1]<=31);
    }
    Process ModelWorker(string input){
        var si=new ProcessStartInfo(Path.Combine(Runtime,"SugarDotModels.exe")){
            UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Home,RedirectStandardInput=true,RedirectStandardOutput=true,StandardOutputEncoding=Encoding.UTF8};
        var dir=Path.Combine(Home,"SugarDotModelShare");
        si.EnvironmentVariables["SUGARDOT_PORTABLE_MAGPIE"]=PortableMagpie();
        si.EnvironmentVariables["SUGARDOT_SOURCE_CONFIG"]=Environment.GetEnvironmentVariable("XDG_CONFIG_HOME")??"";
        si.EnvironmentVariables["XDG_CONFIG_HOME"]=dir;
        si.EnvironmentVariables["XDG_CACHE_HOME"]=Path.Combine(dir,"cache");
        var p=Process.Start(si);
        try{var bytes=Encoding.UTF8.GetBytes(input+"\n");p.StandardInput.BaseStream.Write(bytes,0,bytes.Length);p.StandardInput.BaseStream.Flush();return p;}
        catch{StopService(ref p);throw;}
    }
    // Pick a routed Wi-Fi/Ethernet address first. Keep the user's explicit choice on refresh.
    static void RefreshNetworks(ComboBox bind){
        var old=bind.SelectedItem as string;
        var addresses=new Dictionary<string,int>();
        try{
            foreach(var nic in NetworkInterface.GetAllNetworkInterfaces().Where(n=>n.OperationalStatus==OperationalStatus.Up)){
                try{
                    var props=nic.GetIPProperties();
                    bool routed=props.GatewayAddresses.Any(g=>g.Address.GetAddressBytes().Length==4);
                    bool physical=nic.NetworkInterfaceType==NetworkInterfaceType.Wireless80211 || nic.NetworkInterfaceType==NetworkInterfaceType.Ethernet;
                    foreach(var a in props.UnicastAddresses)if(PrivateNic(a.Address))addresses[a.Address.ToString()]=(routed?2:0)+(physical?1:0);
                }catch(NetworkInformationException){}
            }
        }catch(NetworkInformationException){}
        bind.Items.Clear();
        foreach(var entry in addresses.OrderByDescending(x=>x.Value))bind.Items.Add(entry.Key);
        if(bind.Items.Count!=0)bind.SelectedIndex=old!=null && bind.Items.Contains(old)?bind.Items.IndexOf(old):0;
    }
    void ModelShare(){
        if(models!=null && models.HasExited)StopModels();
        Dictionary<string,ModelDefault> prefs;
        string[] refs;
        try{prefs=ReadModels<Dictionary<string,ModelDefault>>("model-defaults");refs=ReadModels<List<string>>("model-sources").ToArray();}
        catch{MessageBox.Show(panel,"模型偏好文件无法读取，已保留原文件。");return;}
        using(var f=new Form{Text="模型共享",Font=panel.Font,BackColor=paper,ClientSize=new Size(560,602),StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,AutoScaleDimensions=new SizeF(96,96),AutoScaleMode=AutoScaleMode.Dpi}){
            Action<Control,int,int,int,int> add=(c,x,y,w,h)=>{c.SetBounds(x,y,w,h);f.Controls.Add(c);};
            var hint=new Label{ForeColor=gray,UseMnemonic=false};add(hint,22,454,516,44);
            var caution=new Label{ForeColor=gray,Text="仅限可信局域网。HTTP 明文传输，调用模型可能产生费用。"};add(caution,22,502,516,30);
            var bind=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,AccessibleName="共享网络"};
            var network=new Label{Text="共享网络",ForeColor=ink};add(network,22,406,84,30);add(bind,108,403,252,34);
            var refresh=new SoftButton{Text="刷新模型"};StyleButton(refresh,false);add(refresh,374,397,164,38);
            var start=new SoftButton();StyleButton(start,true);add(start,370,540,168,42);
            var manage=new SoftButton();StyleButton(manage,false);add(manage,22,540,156,42);
            var group=new SoftButton();StyleButton(group,false);add(group,190,540,168,42);
            var code=new SoftButton{Text="显示共享码"};StyleButton(code,true);add(code,22,540,180,42);

            // Keep the editor's selection and upstream credentials separate from the quick list.
            var endpoint=new TextBox{Text=LocalTools()[1]};if(endpoint.Text=="")endpoint.Text="http://127.0.0.1:3425/v1";
            var key=new TextBox{UseSystemPasswordChar=true};var reveal=new CheckBox{Text="显示密钥"};
            reveal.CheckedChanged+=(s,e)=>key.UseSystemPasswordChar=!reveal.Checked;
            var label=new Label();var sub=new Label();
            add(label,22,106,510,25);add(endpoint,22,131,510,30);add(sub,22,166,510,25);add(key,22,191,378,30);add(reveal,408,189,124,30);
            var list=new CheckedListBox{CheckOnClick=true,HorizontalScrollbar=true,IntegralHeight=false,AccessibleName="供应商模型"};add(list,22,233,510,150);
            var editor=new ProfileEditor(this,endpoint,key,reveal,hint,label,sub,list);f.Controls.Add(editor);
            bool canEdit=editor.Enabled;
            var titleLabel=new Label{Font=new Font(panel.Font.FontFamily,14,FontStyle.Bold),ForeColor=ink};add(titleLabel,22,16,510,32);
            var help=new Label{ForeColor=gray};add(help,22,54,516,46);
            var search=new TextBox{AccessibleName="搜索供应商或模型"};add(search,142,106,396,30);
            var queryLabel=new Label{Text="搜索供应商 / 模型",ForeColor=ink};add(queryLabel,22,110,119,27);
            var quick=new TreeView{CheckBoxes=true,ShowLines=false,ItemHeight=26,HideSelection=false,AccessibleName="来源、供应商和模型"};add(quick,22,149,516,183);
            var scan=new SoftButton{Text="扫描电脑配置"};StyleButton(scan,false);add(scan,22,344,166,39);
            var view=new SoftButton{Text="查看与设置"};StyleButton(view,false);add(view,198,344,160,39);
            var pick=new SoftButton{Text="按来源选择"};StyleButton(pick,false);add(pick,368,344,170,39);
            var empty=new Label{TextAlign=ContentAlignment.MiddleCenter,BackColor=Color.White,ForeColor=gray};add(empty,36,182,486,115);empty.BringToFront();
            var liveList=new ListBox{IntegralHeight=false,HorizontalScrollbar=true,AccessibleName="已共享的模型"};add(liveList,22,233,510,194);
            var rows=new List<SourceChoice>();var chosen=new HashSet<SourceChoice>();
            bool manual=false,busy=false;
            Action count=()=>{
                if(!manual)group.Visible=models==null && chosen.Count>0;
                start.Text=models!=null?"停止共享":busy?"请稍候…":manual?"开始共享":chosen.Count==0?"开始共享":"共享所选 · "+chosen.Count;
            };
            Action filter=()=>{
                var words=search.Text.Split(new[]{' '},StringSplitOptions.RemoveEmptyEntries);
                quick.BeginUpdate();quick.Nodes.Clear();
                var visible=rows.Where(row=>words.All(word=>(SourceOf(row.Provider)+" "+row.Provider.Name+" "+row.Id+" "+row.Provider.Endpoint).IndexOf(word,StringComparison.OrdinalIgnoreCase)>=0));
                foreach(var src in visible.GroupBy(row=>SourceOf(row.Provider))){
                    var branch=quick.Nodes.Add(src.Key+"   ·   "+src.Select(x=>x.Provider).Distinct().Count()+" 家供应商");branch.ForeColor=blue;
                    foreach(var groupRows in src.GroupBy(row=>row.Provider)){
                        var node=branch.Nodes.Add(ProviderName(groupRows.Key)+"   ·   "+groupRows.Count()+" 个模型");
                        foreach(var row in groupRows){var leaf=node.Nodes.Add(row.Id);leaf.Tag=row;leaf.Checked=chosen.Contains(row);}
                        node.Checked=groupRows.All(chosen.Contains);if(words.Length>0 || rows.Count<=6)node.Expand();
                    }
                    branch.Checked=src.All(chosen.Contains);branch.Expand();
                }
                quick.EndUpdate();
                empty.Text=rows.Count==0?(busy?"正在查找本机模型…":"未找到可用模型。\n点「扫描电脑配置」选择喜鹊或 CC Switch 中的供应商。 "):"没有匹配的模型，请换个关键词。";
                empty.Visible=quick.Nodes.Count==0 && !manual && models==null;
                count();
            };
            TreeChecks(quick,(leaf,value)=>{if(value)chosen.Add((SourceChoice)leaf.Tag);else chosen.Remove((SourceChoice)leaf.Tag);},count);
            search.TextChanged+=(s,e)=>filter();
            Action render=()=>{
                bool live=models!=null, simple=!live && !manual;
                titleLabel.Visible=help.Visible=!manual || live;
                titleLabel.Text=live?"已共享 "+sharedIds.Length+" 个模型":"让手机使用电脑上的模型";
                help.Text=live?"在糖点的模型服务中扫码添加。关闭窗口后继续共享，停止共享后二维码失效。":"勾选模型后开始共享，再用手机扫码。可扫描电脑配置，直连来源无需启动原软件。";
                search.Visible=queryLabel.Visible=quick.Visible=simple;
                scan.Visible=view.Visible=pick.Visible=simple;
                scan.Enabled=view.Enabled=pick.Enabled=quick.Enabled=search.Enabled=!busy;
                editor.Visible=list.Visible=manual && !live;
                editor.Enabled=canEdit && !busy;list.Enabled=!busy;
                endpoint.Visible=key.Visible=reveal.Visible=label.Visible=sub.Visible=manual || live;
                endpoint.Enabled=key.Enabled=reveal.Enabled=!busy;endpoint.ReadOnly=key.ReadOnly=live;
                network.Visible=bind.Visible=manage.Visible=refresh.Visible=!live;
                bind.Enabled=manage.Enabled=refresh.Enabled=start.Enabled=!busy;
                manage.Text=manual?"返回模型列表":"管理供应商";
                group.Visible=!live && (manual?list.Items.Count>0:chosen.Count>0);
                group.Enabled=!busy;group.Text=manual?"按分组选择":"清空选择";
                code.Visible=liveList.Visible=live;
                if(live){
                    label.Text="手动添加 · OpenAI 兼容地址";sub.Text="本次共享密钥 · 填入手机 API Key";
                    endpoint.Text=shareUrl;key.Text=shareKey;liveList.Items.Clear();liveList.Items.AddRange(sharedIds);
                    hint.Text="退出助手也会停止共享。重新开启后，请使用新的共享码。";
                }
                if(simple)filter();else empty.Visible=false;
                count();
            };
            view.Click+=(o,e)=>{
                var option=quick.SelectedNode==null?null:quick.SelectedNode.Tag as SourceChoice;
                if(option==null){hint.Text="请先选中模型行，再查看详情或设置默认值。";return;}
                EditDefaults(f,option,prefs);
            };
            pick.Click+=(o,e)=>{
                var picked=ChooseCatalog(f,rows.Select(x=>x.Provider).Distinct(),new HashSet<string>(chosen.Select(x=>x.ToString())));
                if(picked==null)return;
                chosen.Clear();foreach(var row in rows)if(picked.Any(x=>x.Provider==row.Provider && x.Id==row.Id))chosen.Add(row);
                filter();
            };
            Func<bool,System.Threading.Tasks.Task> discover=async choose=>{
                if(busy || manual || models!=null)return;
                var previous=chosen.ToArray();busy=true;render();hint.Text="正在读取电脑上的配置…";
                var sources=new List<ModelProfile>();int failed=0;
                try{
                    var saved=editor.Entries.Where(p=>p!=null && !String.IsNullOrWhiteSpace(p.Name) && !String.IsNullOrWhiteSpace(p.Endpoint)).ToArray();
                    if(choose || refs.Length>0){
                        var found=json.Deserialize<ScanResult>(await QueryWorker(new {Operation="scan"}));
                        if(f.IsDisposed || exiting)return;
                        var imported=found.Items.Where(x=>refs.Contains(x.Reference)).ToArray();
                        if(choose){
                            var original=portableDir;
                            while(true){
                                imported=ChooseProviders(f,found,refs);
                                if(found.Items!=null)break;
                                found=json.Deserialize<ScanResult>(await QueryWorker(new {Operation="scan"}));
                                if(f.IsDisposed||exiting)return;
                            }
                            if(imported==null){portableDir=original;hint.Text="已保留原来的选择。";return;}
                            var next=imported.Select(x=>x.Reference).ToArray();
                            if(!String.IsNullOrEmpty(portableDir))WriteModels("model-location",portableDir);
                            WriteModels("model-sources",next);refs=next;
                        }
                        failed=refs.Length-imported.Length;
                        foreach(var p in imported){
                            p.Name=p.Source+" · "+p.Name;
                            while(saved.Concat(sources).Any(x=>AliasFor(x)==AliasFor(p)))p.Name+=" · 2";
                            sources.Add(p);
                        }
                    }
                    const string local="http://127.0.0.1:3425/v1";
                    if(refs.Length==0 && Listening(3425) && !saved.Any(x=>x.Endpoint.TrimEnd('/')==local)){
                        var p=new ModelProfile{Name="喜鹊 · 需运行",Protocol="local",Endpoint=local};
                        while(saved.Any(x=>AliasFor(x)==AliasFor(p)))p.Name+=" · 本机";
                        sources.Add(p);
                    }
                    hint.Text="正在查询已选供应商的模型…";
                    for(int i=0;i<sources.Count;i+=4){
                        var results=await System.Threading.Tasks.Task.WhenAll(sources.Skip(i).Take(4).Select(RefreshProfile));
                        failed+=results.Count(ok=>!ok);if(f.IsDisposed||exiting)return;
                    }
                    rows.Clear();chosen.Clear();RefreshNetworks(bind);
                    foreach(var p in saved.Concat(sources))foreach(var id in (p.Models??new string[0]).Where(x=>!String.IsNullOrWhiteSpace(x)).Distinct()){
                        var row=new SourceChoice{Provider=p,Id=id,Alias=AliasFor(p)};rows.Add(row);
                        if(previous.Any(x=>PreferenceKey(x.Provider,x.Id)==PreferenceKey(p,id) && x.Provider.Cipher==p.Cipher))chosen.Add(row);
                    }
                    hint.Text=failed>0?failed+" 个来源不可用，请检查配置或重新扫描。其余模型仍可选择。":
                        bind.SelectedIndex<0?"请连接 Wi-Fi 或网线后刷新。":"共 "+rows.Select(x=>x.Provider).Distinct().Count()+" 个来源，"+rows.Count+" 个模型。只共享勾选的模型。";
                }catch{if(!f.IsDisposed)hint.Text="读取配置失败，请检查本机供应商设置。";}
                finally{busy=false;if(!f.IsDisposed&&!exiting)render();}
            };
            scan.Click+=async(o,e)=>await discover(true);
            manage.Click+=async(s,e)=>{
                if(busy || models!=null)return;
                manual=!manual;reveal.Checked=false;
                if(!manual){await discover(false);return;}
                render();hint.Text=canEdit?"选供应商并刷新模型。勾选后保存，可在模型列表中一起共享。":"无法读取供应商配置，原文件已保留。";
            };
            group.Click+=(s,e)=>{
                if(!manual){chosen.Clear();filter();return;}
                var profiles=list.Items.Cast<string>().GroupBy(x=>x.Contains("/")?x.Split('/')[0]:"其他").Select(g=>new ModelProfile{Name=g.Key,Endpoint=endpoint.Text,Models=g.ToArray()});
                var result=ChooseCatalog(f,profiles,new HashSet<string>(profiles.SelectMany(p=>p.Models.Where(id=>list.CheckedItems.Contains(id)).Select(id=>AliasFor(p)+"/"+id))));
                if(result==null)return;
                var ids=new HashSet<string>(result.Select(x=>x.Id));
                for(int i=0;i<list.Items.Count;i++)list.SetItemChecked(i,ids.Contains((string)list.Items[i]));
            };
            code.Click+=(s,e)=>{
                try{using(var img=ModelCode(shareUrl,shareKey))using(var dialog=new Form{Text="在手机的模型服务中扫码",ClientSize=new Size(420,430),BackColor=Color.White,StartPosition=FormStartPosition.CenterParent}){
                    dialog.Controls.Add(new PictureBox{Image=img,Dock=DockStyle.Fill,SizeMode=PictureBoxSizeMode.CenterImage});
                    dialog.Controls.Add(new Label{Text="仅向可信手机展示。停止共享后此码失效。",Dock=DockStyle.Bottom,TextAlign=ContentAlignment.MiddleCenter,Height=54});dialog.ShowDialog(f);
                }}catch{hint.Text="无法生成共享码，可手动填写地址和本次密钥。";}
            };
            EventHandler run=async(s,e)=>{
                if(busy)return;
                if(models!=null){StopModels();f.Close();return;}
                bool share=s==start;
                if(!share && !manual){await discover(false);return;}
                if(!share)RefreshNetworks(bind);
                var selected=rows.Where(chosen.Contains).ToArray();
                bool multi=!manual && selected.Select(x=>x.Provider).Distinct().Count()>1;
                var ids=!share?new string[0]:manual?list.CheckedItems.Cast<string>().ToArray():selected.Select(x=>multi?x.ToString():x.Id).ToArray();
                if(share && ids.Length==0){hint.Text="请先勾选要共享的模型。";return;}
                if(share && bind.SelectedIndex<0){hint.Text="没有可用的局域网地址。连接 Wi-Fi 或网线后点刷新。";return;}
                busy=true;render();hint.Text=share?"正在核对所选模型…":"正在读取该供应商的模型…";
                Process p=null;
                try{
                    var settings=new Dictionary<string,ModelDefault>();
                    foreach(var row in selected){ModelDefault pref;if(prefs.TryGetValue(PreferenceKey(row.Provider,row.Id),out pref))settings[multi?row.ToString():row.Id]=pref;}
                    if(multi){
                        var sources=selected.GroupBy(x=>x.Provider).Select(g=>new {Alias=g.First().Alias,Reference=g.Key.Reference,Protocol=g.Key.Protocol,Endpoint=g.Key.Endpoint,Key=g.Key.Unlock(),Models=g.Select(x=>x.Id).ToArray()}).ToArray();
                        p=ModelWorker(json.Serialize(new {Bind=bind.Text,Sources=sources,Defaults=settings}));
                    }else if(!manual){
                        var source=selected[0].Provider;
                        p=ModelWorker(json.Serialize(new {Defaults=settings,Reference=source.Reference,Protocol=source.Protocol,Endpoint=source.Endpoint,Key=source.Unlock(),Bind=bind.Text,Models=ids}));
                    }else p=ModelWorker(json.Serialize(new {Protocol=editor.Protocol,Endpoint=endpoint.Text.Trim(),Key=key.Text.Trim(),Bind=share?bind.Text:"127.0.0.1",Models=ids}));
                    var line=await p.StandardOutput.ReadLineAsync();if(f.IsDisposed || exiting)return;if(line==null)throw new IOException();
                    if(share){
                        var result=json.Deserialize<Dictionary<string,string>>(line);shareUrl=result["url"];shareKey=result["key"];
                        sharedIds=ids;models=p;p=null;modelButton.Text="停止共享";SetToggle(modelButton,true);reveal.Checked=false;
                    }else{
                        if(list.Items.Count>0)editor.selected=list.CheckedItems.Cast<string>().ToArray();
                        list.Items.Clear();foreach(var id in json.Deserialize<Dictionary<string,string[]>>(line)["models"])list.Items.Add(id,editor.selected.Contains(id));
                        hint.Text="勾选后可直接共享，点「保存」可在模型列表中再次使用。";
                    }
                }catch{if(!f.IsDisposed)hint.Text=share?"共享失败，请检查网络或在「管理供应商」中刷新所选模型。":"读取失败，请检查接口地址和密钥。";}
                finally{StopService(ref p);busy=false;if(!f.IsDisposed && !exiting)render();}
            };
            f.FormClosing+=(s,e)=>{if(busy&&!exiting)e.Cancel=true;};refresh.Click+=run;start.Click+=run;
            f.Shown+=async(s,e)=>{if(models==null)await discover(false);};
            render();f.ShowDialog(panel);
        }
    }
}
