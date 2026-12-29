using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Collections.Generic;
using System.Windows.Forms;
partial class Bridge {
    sealed class SourceChoice {
        public ModelProfile Provider;
        public string Id,Alias;
        public override string ToString(){return Alias+"/"+Id;}
    }
    static string SourceOf(ModelProfile p){return !String.IsNullOrWhiteSpace(p.Source)?p.Source:p.Protocol=="local"?"本机接口":"手动添加";}
    static string ProviderName(ModelProfile p){var prefix=SourceOf(p)+" · ";return p.Name.StartsWith(prefix)?p.Name.Substring(prefix.Length):p.Name;}
    static TreeNode[] Leaves(TreeNode n){return n.Tag!=null?new[]{n}:n.Nodes.Cast<TreeNode>().SelectMany(Leaves).ToArray();}
    static void TreeChecks(TreeView tree,Action<TreeNode,bool> change,Action refresh){
        tree.AfterCheck+=(o,e)=>{
            if(e.Action==TreeViewAction.Unknown)return;
            var n=e.Node;bool enabled=n.Checked;
            tree.BeginUpdate();
            try{
                foreach(var leaf in Leaves(n)){leaf.Checked=enabled;change(leaf,enabled);}
                foreach(TreeNode branch in n.Nodes)branch.Checked=enabled;
                for(var parent=n.Parent;parent!=null;parent=parent.Parent)parent.Checked=parent.Nodes.Cast<TreeNode>().All(child=>child.Checked);
                refresh();
            }finally{tree.EndUpdate();}
        };
    }
    static string AliasFor(ModelProfile p){
        var safe=new string(p.Name.Where(ch=>ch<128 && (Char.IsLetterOrDigit(ch)||ch=='-'||ch=='_')).Take(28).ToArray());
        if(safe==p.Name && safe.Length>0)return safe;
        using(var sha=System.Security.Cryptography.SHA256.Create()){
            var suffix=BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(p.Name)),0,4).Replace("-","").ToLowerInvariant();
            return (safe.Length>0?safe:"pc")+"-"+suffix;
        }
    }
    SourceChoice[] ChooseCatalog(Form parent,IEnumerable<ModelProfile> entries,HashSet<string> initial=null){
        var selected=new HashSet<SourceChoice>();
        var all=entries.SelectMany(p=>(p.Models??new string[0]).Distinct().Select(id=>new SourceChoice{Provider=p,Alias=AliasFor(p),Id=id})).ToArray();
        if(initial!=null)foreach(var row in all)if(initial.Contains(row.ToString()))selected.Add(row);
        if(all.Length==0){MessageBox.Show(parent,"请先读取模型，勾选需要的模型后保存供应商。");return null;}
        using(var f=new Form{Text="共享目录 · 来源 / 供应商 / 模型",ClientSize=new Size(650,518),Font=panel.Font,StartPosition=FormStartPosition.CenterParent,BackColor=paper,AutoScaleMode=AutoScaleMode.Dpi}){
            var query=new TextBox{Left=20,Top=42,Width=610};
            var tree=new TreeView{Left=20,Top=84,Width=610,Height=356,CheckBoxes=true,ShowLines=false,ItemHeight=27,HideSelection=false};
            var count=new Label{Left=20,Top=460,Width=350,Height=42};var ok=new Button{Text="使用所选模型",Left=450,Top=454,Width=180,Height=42};StyleButton(ok,true);
            f.Controls.AddRange(new Control[]{new Label{Text="搜索来源、供应商或模型 · 勾选分组可选中当前可见项",Left=20,Top=10,Width=610,Height=28},query,tree,count,ok});

            Action refresh=()=>{count.Text=String.Format("已选 {0} 家供应商 · {1} 个模型",selected.Select(x=>x.Provider).Distinct().Count(),selected.Count);ok.Enabled=selected.Count>0;};
            Action render=()=>{tree.BeginUpdate();tree.Nodes.Clear();var words=query.Text.Split(new[]{' '},StringSplitOptions.RemoveEmptyEntries);
                var visible=all.Where(x=>words.All(w=>(SourceOf(x.Provider)+" "+x.Provider.Name+" "+x.Provider.Endpoint+" "+x.Id).IndexOf(w,StringComparison.OrdinalIgnoreCase)>=0));
                foreach(var src in visible.GroupBy(x=>SourceOf(x.Provider))){
                    var branch=tree.Nodes.Add(src.Key+"   ·   "+src.Select(x=>x.Provider).Distinct().Count()+" 家供应商");
                    foreach(var group in src.GroupBy(x=>x.Provider)){
                        var node=branch.Nodes.Add(ProviderName(group.Key)+"   ·   "+group.Count()+" 个模型");
                        foreach(var row in group){var child=node.Nodes.Add(row.Id);child.Tag=row;child.Checked=selected.Contains(row);}
                        node.Checked=group.All(selected.Contains);if(words.Length>0)node.Expand();
                    }
                    branch.Checked=src.All(selected.Contains);branch.Expand();
                }
                tree.EndUpdate();refresh();};
            TreeChecks(tree,(leaf,value)=>{if(value)selected.Add((SourceChoice)leaf.Tag);else selected.Remove((SourceChoice)leaf.Tag);},refresh);
            query.TextChanged+=(s,e)=>render();ok.Click+=(s,e)=>f.DialogResult=DialogResult.OK;render();return f.ShowDialog(parent)==DialogResult.OK?all.Where(selected.Contains).ToArray():null;
        }
    }
    static Bitmap ModelCode(string address,string key){return RenderCode("SugarDotModels/1 "+address+" "+key);}
    static Bitmap RenderCode(string value){
        var si=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"model-code.cjs"){WorkingDirectory=Path.Combine(Runtime,"plugin"),UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        using(var p=Process.Start(si)){
            p.StandardInput.WriteLine(value);p.StandardInput.Close();var line=p.StandardOutput.ReadToEnd();
            using(var stream=new MemoryStream(Convert.FromBase64String(line)))using(var image=Image.FromStream(stream))return new Bitmap(image);
        }
    }
}
