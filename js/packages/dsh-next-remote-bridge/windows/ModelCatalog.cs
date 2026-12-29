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
        using(var f=new Form{Text="共享目录 · 按供应商选择",ClientSize=new Size(650,518),Font=panel.Font,StartPosition=FormStartPosition.CenterParent,BackColor=paper,AutoScaleMode=AutoScaleMode.Dpi}){
            var query=new TextBox{Left=20,Top=42,Width=610};
            var tree=new TreeView{Left=20,Top=84,Width=610,Height=356,CheckBoxes=true,ShowLines=false,ItemHeight=27,HideSelection=false};
            var count=new Label{Left=20,Top=460,Width=350,Height=42};var ok=new Button{Text="使用所选模型",Left=450,Top=454,Width=180,Height=42};StyleButton(ok,true);
            f.Controls.AddRange(new Control[]{new Label{Text="搜索供应商、主机或模型 · 勾选分组可选中当前可见项",Left=20,Top=10,Width=610,Height=28},query,tree,count,ok});
            bool updating=false;
            Action refresh=()=>{count.Text=String.Format("已选 {0} 家供应商 · {1} 个模型",selected.Select(x=>x.Provider).Distinct().Count(),selected.Count);ok.Enabled=selected.Count>0;};
            Action render=()=>{updating=true;tree.BeginUpdate();tree.Nodes.Clear();var words=query.Text.Split(new[]{' '},StringSplitOptions.RemoveEmptyEntries);
                foreach(var group in all.Where(x=>words.All(w=>(x.Provider.Name+" "+x.Provider.Endpoint+" "+x.Id).IndexOf(w,StringComparison.OrdinalIgnoreCase)>=0)).GroupBy(x=>x.Provider)){
                    var node=tree.Nodes.Add(group.Key.Name+"   ·   "+group.Count()+" 个模型"+(initial==null?"   ·   "+group.First().Alias:""));
                    foreach(var row in group){var child=node.Nodes.Add(row.Id);child.Tag=row;child.Checked=selected.Contains(row);}
                    node.Checked=group.All(selected.Contains);if(words.Length>0||tree.Nodes.Count==1)node.Expand();
                }tree.EndUpdate();updating=false;refresh();};
            tree.AfterCheck+=(s,e)=>{if(updating)return;updating=true;var n=e.Node;var rows=n.Parent==null?n.Nodes.Cast<TreeNode>():new[]{n};foreach(var row in rows){row.Checked=n.Checked;if(n.Checked)selected.Add((SourceChoice)row.Tag);else selected.Remove((SourceChoice)row.Tag);}if(n.Parent!=null)n.Parent.Checked=n.Parent.Nodes.Cast<TreeNode>().All(x=>x.Checked);updating=false;refresh();};
            query.TextChanged+=(s,e)=>render();ok.Click+=(s,e)=>f.DialogResult=DialogResult.OK;render();return f.ShowDialog(parent)==DialogResult.OK?all.Where(selected.Contains).ToArray():null;
        }
    }
    static Bitmap ModelCode(string address,string key){
        var si=new ProcessStartInfo(Path.Combine(Runtime,"node.exe"),"model-code.cjs"){WorkingDirectory=Path.Combine(Runtime,"plugin"),UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        using(var p=Process.Start(si)){
            p.StandardInput.WriteLine("SugarDotModels/1 "+address+" "+key);p.StandardInput.Close();var line=p.StandardOutput.ReadToEnd();
            using(var stream=new MemoryStream(Convert.FromBase64String(line)))using(var image=Image.FromStream(stream))return new Bitmap(image);
        }
    }
}
