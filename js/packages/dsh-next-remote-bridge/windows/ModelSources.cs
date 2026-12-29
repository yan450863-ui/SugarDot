using System;
using System.Linq;
using System.IO;
using System.Windows.Forms;
using System.Drawing;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading.Tasks;
partial class Bridge {
    string portableDir;
    string PortableMagpie(){
        if(portableDir!=null)return portableDir;
        var saved=ModelFile("model-location");
        if(File.Exists(saved))return portableDir=json.Deserialize<string>(File.ReadAllText(saved));
        foreach(var proc in Process.GetProcessesByName("magpie-windows-amd64"))using(proc){
            try{var dir=Path.Combine(Path.GetDirectoryName(proc.MainModule.FileName),"data");
                if(File.Exists(Path.Combine(dir,"providers.json")))return portableDir=dir;
            }catch(System.ComponentModel.Win32Exception){}catch(InvalidOperationException){}
        }
        return "";
    }
    sealed class ScanResult { public ModelProfile[] Items {get;set;} public string[] Warnings {get;set;} }
    sealed class ModelDefault { public int Context {get;set;} public string Effort {get;set;} }
    static string PreferenceKey(ModelProfile p,string id){return (p.Reference??(p.Name+"\n"+p.Protocol+"\n"+p.Endpoint))+"\n"+id;}
    static string ModelFile(string file){return Path.Combine(Home,file+".json");}
    T ReadModels<T>(string file) where T:class,new(){
        var path=ModelFile(file);
        if(!File.Exists(path))return new T();
        return json.Deserialize<T>(File.ReadAllText(path))??new T();
    }
    void WriteModels(string file,object value){
        var path=ModelFile(file);var tmp=path+"."+Guid.NewGuid().ToString("N");
        try{File.WriteAllText(tmp,json.Serialize(value));if(File.Exists(path))File.Replace(tmp,path,null);else File.Move(tmp,path);}
        finally{if(File.Exists(tmp))File.Delete(tmp);}
    }
    async Task<string> QueryWorker(object request){
        Process p=null;
        try{p=ModelWorker(json.Serialize(request));var line=await p.StandardOutput.ReadLineAsync();if(line==null)throw new IOException();return line;}
        finally{StopService(ref p);}
    }
    async Task<bool> RefreshProfile(ModelProfile p){
        try{
            var line=await QueryWorker(new {p.Protocol,p.Endpoint,p.Reference,Key=p.Unlock(),Bind="127.0.0.1"});
            p.Models=json.Deserialize<Dictionary<string,string[]>>(line)["models"];return true;
        }catch{return false;}
    }
    ModelProfile[] ChooseProviders(Form parent,ScanResult result,string[] saved){
        using(var f=new Form{Text="扫描电脑配置",ClientSize=new Size(580,456),Font=panel.Font,StartPosition=FormStartPosition.CenterParent,BackColor=paper,AutoScaleMode=AutoScaleMode.Dpi,MaximizeBox=false,FormBorderStyle=FormBorderStyle.FixedDialog}){
            var caption=new Label{Text="选择要直连的供应商",Font=new Font(panel.Font.FontFamily,13,FontStyle.Bold),ForeColor=ink,Left=20,Top=16,Width=540,Height=30};
            var hint=new Label{Text="只读取喜鹊和 CC Switch 的配置。勾选后查询模型，不用启动原软件。",Left=20,Top=54,Width=540,Height=40,ForeColor=gray};
            var list=new TreeView{Left=20,Top=96,Width=540,Height=222,CheckBoxes=true,ShowLines=false,ShowNodeToolTips=true,ItemHeight=28,AccessibleName="按来源选择供应商"};
            var selected=new HashSet<ModelProfile>();
            foreach(var group in result.Items.GroupBy(SourceOf)){
                var parentNode=list.Nodes.Add(group.Key+"    ·    "+group.Count()+" 家供应商");parentNode.ForeColor=blue;
                foreach(var p in group.OrderBy(x=>x.Name)){
                    Uri uri;var host=Uri.TryCreate(p.Endpoint,UriKind.Absolute,out uri)?uri.Host:"";
                    var node=parentNode.Nodes.Add(p.Name+"    ·    "+host);node.Tag=p;node.ToolTipText=p.Endpoint;
                    if(saved.Contains(p.Reference)){node.Checked=true;selected.Add(p);}
                }
                parentNode.Checked=group.All(selected.Contains);parentNode.Expand();
            }
            var note=new Label{Top=326,Left=20,Width=540,Height=56,ForeColor=gray,Text=(result.Items.Length==0?"没有找到可直连的 API 配置。 ":"")+String.Join("。",result.Warnings)};
            var all=new SoftButton{Text="全选",Left=20,Top=396,Width=100,Height=38};StyleButton(all,false);
            var locate=new SoftButton{Text="选择喜鹊配置…",Left=132,Top=396,Width=198,Height=38};StyleButton(locate,false);
            locate.Click+=(o,e)=>{
                using(var file=new OpenFileDialog{Title="选择喜鹊配置文件（便携版在 data 目录）",Filter="喜鹊配置|providers.json",FileName="providers.json"}){
                    if(file.ShowDialog(f)!=DialogResult.OK || !String.Equals(Path.GetFileName(file.FileName),"providers.json",StringComparison.OrdinalIgnoreCase))return;
                    portableDir=Path.GetDirectoryName(file.FileName);f.DialogResult=DialogResult.Retry;
                }
            };
            var ok=new SoftButton{Left=354,Top=396,Width=206,Height=38,DialogResult=DialogResult.OK};StyleButton(ok,true);
            Action<int> update=n=>{all.Text=n==result.Items.Length?"清空":"全选";ok.Text=n==0?"不使用扫描来源":"读取模型 · "+n;};
            TreeChecks(list,(leaf,value)=>{if(value)selected.Add((ModelProfile)leaf.Tag);else selected.Remove((ModelProfile)leaf.Tag);},()=>update(selected.Count));
            all.Enabled=result.Items.Length>0;
            all.Click+=(o,e)=>{
                bool check=selected.Count!=result.Items.Length;
                selected.Clear();foreach(TreeNode source in list.Nodes){source.Checked=check;foreach(TreeNode item in source.Nodes){item.Checked=check;if(check)selected.Add((ModelProfile)item.Tag);}}
                update(selected.Count);
            };
            update(selected.Count);f.Controls.AddRange(new Control[]{caption,hint,list,note,all,locate,ok});
            var answer=f.ShowDialog(parent);
            if(answer==DialogResult.Retry)return result.Items=null;
            if(answer!=DialogResult.OK)return null;
            return result.Items.Where(selected.Contains).ToArray();
        }
    }
    void EditDefaults(Form parent,SourceChoice row,Dictionary<string,ModelDefault> map){
        var id=PreferenceKey(row.Provider,row.Id);ModelDefault d;if(!map.TryGetValue(id,out d))d=new ModelDefault();
        using(var f=new Form{Text="查看与设置",ClientSize=new Size(488,328),Font=panel.Font,StartPosition=FormStartPosition.CenterParent,BackColor=paper,AutoScaleMode=AutoScaleMode.Dpi,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false}){
            var name=new TextBox{Text=row.Id,ReadOnly=true,BorderStyle=BorderStyle.None,BackColor=paper,ForeColor=ink,Left=22,Top=20,Width=442,Font=new Font(panel.Font.FontFamily,13,FontStyle.Bold)};
            var host=new TextBox{Text=row.Provider.Name+"  ·  "+row.Provider.Endpoint,ReadOnly=true,BorderStyle=BorderStyle.None,BackColor=paper,ForeColor=gray,Left=22,Top=59,Width=442};
            var ctx=new ComboBox{Left=152,Top=102,Width=310,AccessibleName="上下文上限（token）"};ctx.Items.AddRange(new[]{"自动","272K","512K","1M"});
            int[] windows={0,272000,512000,1000000};int index=Array.IndexOf(windows,d.Context);if(index<0)ctx.Text=d.Context.ToString();else ctx.SelectedIndex=index;
            var effort=new ComboBox{Left=152,Top=147,Width=310,DropDownStyle=ComboBoxStyle.DropDownList,AccessibleName="默认思考强度",Enabled=row.Provider.Protocol!="anthropic"};
            var levels=new[]{"","low","medium","high"};effort.Items.AddRange(new[]{"跟随模型","低","中","高"});effort.SelectedIndex=Math.Max(0,Array.IndexOf(levels,d.Effort));
            var tip=new Label{Left=22,Top=196,Width=442,Height=60,ForeColor=gray,Text=(effort.Enabled?"手机手动设置优先。思考强度仅适用于支持它的模型。":"此 Messages 接口不指定思考强度。")+"\n上下文可输入 token 数，不会扩大模型实际容量。"};
            var save=new SoftButton{Text="保存默认值",Left=297,Top=270,Width=165,Height=38};StyleButton(save,true);
            save.Click+=(o,e)=>{
                int n=0;int i=ctx.FindStringExact(ctx.Text.Trim());
                if(i>=0)n=windows[i];else if(!Int32.TryParse(ctx.Text.Trim(),out n)||n<1024||n>10000000){tip.Text="请选择预设或输入 1024 至 10000000 的整数。";return;}
                var copy=new Dictionary<string,ModelDefault>(map);var next=new ModelDefault{Context=n,Effort=effort.Enabled?levels[effort.SelectedIndex]:""};
                copy[id]=next;try{WriteModels("model-defaults",copy);map[id]=next;f.DialogResult=DialogResult.OK;}catch{tip.Text="保存失败，原设置已保留。";}
            };
            f.Controls.AddRange(new Control[]{name,host,ctx,effort,tip,save,new Label{Text="上下文",Left=22,Top=106,Width=118},new Label{Text="思考强度",Left=22,Top=151,Width=118}});f.ShowDialog(parent);
        }
    }
}
