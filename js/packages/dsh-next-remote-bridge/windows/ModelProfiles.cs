using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Windows.Forms;
using System.Security.Cryptography;
using System.Text;
partial class Bridge {
    sealed class ModelProfile {
        public string Name {get;set;}
        public string Reference {get;set;}
        public string Source {get;set;}
        public string Protocol {get;set;}
        public string Endpoint {get;set;}
        public string Cipher {get;set;}
        public string[] Models {get;set;}
        byte[] Scope(){return Encoding.UTF8.GetBytes("SugarDot/Models/"+Protocol+"/"+Endpoint);}
        public void Protect(string key){Cipher=key.Length==0?"":Convert.ToBase64String(ProtectedData.Protect(Encoding.UTF8.GetBytes(key),Scope(),DataProtectionScope.CurrentUser));}
        public string Unlock(){return String.IsNullOrEmpty(Cipher)?"":Encoding.UTF8.GetString(ProtectedData.Unprotect(Convert.FromBase64String(Cipher),Scope(),DataProtectionScope.CurrentUser));}
        public override string ToString(){return Name;}
    }
    static readonly string[] protocols={"local","openai","anthropic"};
    class ProfileEditor:Panel {
        readonly string file=Path.Combine(Home,"model-providers.json");
        List<ModelProfile> profiles=new List<ModelProfile>();
        readonly ComboBox profile=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList};
        readonly ComboBox protocol=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList};
        public IEnumerable<ModelProfile> Entries {get{return profiles;}}
        public string Protocol {get{return protocols[protocol.SelectedIndex];}}
        public string[] selected=new string[0];
        public ProfileEditor(Bridge owner,TextBox endpoint,TextBox key,CheckBox reveal,Label hint,Label label,Label sub,CheckedListBox list){
            SetBounds(0,0,560,102);
            var codec=new System.Web.Script.Serialization.JavaScriptSerializer();
            var defaults=new[]{endpoint.Text,"https://api.openai.com/v1","https://api.anthropic.com/v1"};
            protocol.Items.AddRange(new[]{"本机 / 喜鹊","OpenAI 兼容","Anthropic"});protocol.SelectedIndex=0;
            var name=new TextBox();var save=new Button{Text="保存"};var remove=new Button{Text="删除"};owner.StyleButton(save,false);owner.StyleButton(remove,false);
            Action<Control,int,int,int,int> add=(c,x,y,w,h)=>{c.SetBounds(x,y,w,h);Controls.Add(c);};
            add(profile,22,14,276,34);add(protocol,310,14,222,34);add(new Label{Text="名称",ForeColor=owner.gray},22,62,56,30);add(name,80,58,218,32);add(save,310,52,104,38);add(remove,428,52,104,38);
            bool loading=false;
            Action captions=()=>{label.Text=Protocol=="local"?"本机接口 · 127.0.0.1":"供应商接口 · HTTPS，地址以 /v1 结尾";sub.Text=Protocol=="local"?"本机密钥 · 可留空":"供应商 API Key · 只在电脑使用";};
            Action load=()=>{
                if(loading)return;
                loading=true;var item=profile.SelectedItem as ModelProfile;remove.Enabled=item!=null;
                try{reveal.Checked=false;key.Clear();list.Items.Clear();selected=new string[0];name.Text=item==null?"":item.Name;
                    protocol.SelectedIndex=item==null?0:Array.IndexOf(protocols,item.Protocol);if(protocol.SelectedIndex<0){protocol.SelectedIndex=0;throw new IOException();}captions();
                    endpoint.Text=item==null?defaults[0]:item.Endpoint;
                    if(item!=null){key.Text=item.Unlock();selected=item.Models??new string[0];}
                    hint.Text="读取模型并勾选。保存时按 Windows 用户加密密钥。仅在可信局域网共享，HTTP 明文，调用可能计费。";
                }catch{key.Clear();hint.Text="无法解密此配置，请检查接口并重新输入密钥。";}finally{loading=false;}
            };
            Action<int> rebuild=index=>{loading=true;profile.Items.Clear();profile.Items.Add("＋ 新增供应商");foreach(var item in profiles)profile.Items.Add(item);profile.SelectedIndex=index;loading=false;load();};
            profile.SelectedIndexChanged+=(s,e)=>load();
            protocol.SelectedIndexChanged+=(s,e)=>{if(!loading){endpoint.Text=defaults[protocol.SelectedIndex];key.Clear();reveal.Checked=false;captions();}};
            EventHandler reset=(s,e)=>{if(!loading&&owner.models==null){if(s==endpoint)key.Clear();list.Items.Clear();selected=new string[0];}};endpoint.TextChanged+=reset;key.TextChanged+=reset;
            EventHandler edit=(s,e)=>{
                var index=profile.SelectedIndex-1;var updated=new List<ModelProfile>(profiles);
                try{if(s==remove){if(index<0||MessageBox.Show(this,"删除此供应商及本机保存的密钥？","模型共享",MessageBoxButtons.YesNo)!=DialogResult.Yes)return;updated.RemoveAt(index);index=-1;}
                else{
                    var item=new ModelProfile{Name=name.Text.Trim(),Protocol=Protocol,Endpoint=endpoint.Text.Trim(),Models=list.Items.Count==0?selected:list.CheckedItems.Cast<string>().ToArray()};
                    Uri uri;if(!Uri.TryCreate(item.Endpoint,UriKind.Absolute,out uri)||uri.UserInfo!=""||uri.Query!=""||uri.Fragment!=""||!uri.AbsolutePath.TrimEnd('/').EndsWith("/v1")||(item.Protocol=="local"?(uri.Scheme!="http"||uri.Host!="127.0.0.1"):uri.Scheme!="https"||key.Text.Trim()=="")){hint.Text="请检查接口地址和密钥，云端仅支持 HTTPS。";return;}
                    if(item.Name=="")item.Name=uri.Host;
                    if(updated.Where((x,i)=>i!=index).Any(x=>String.Equals(x.Name,item.Name,StringComparison.OrdinalIgnoreCase))){hint.Text="该名称已存在，请换一个名称。";return;}
                    item.Protect(key.Text.Trim());if(index<0){index=updated.Count;updated.Add(item);}else updated[index]=item;
                }
                var tmp=file+"."+Guid.NewGuid().ToString("N");
                try{File.WriteAllText(tmp,codec.Serialize(updated));if(File.Exists(file))File.Replace(tmp,file,null);else File.Move(tmp,file);}finally{if(File.Exists(tmp))File.Delete(tmp);}
                profiles=updated;rebuild(index+1);hint.Text=index<0?"已删除。":"已保存。点击读取模型，核对最新目录后开始共享。";
                }catch{hint.Text="无法保存，请检查本机用户和目录权限。";}
            };save.Click+=edit;remove.Click+=edit;
            try{if(File.Exists(file))profiles=codec.Deserialize<List<ModelProfile>>(File.ReadAllText(file));rebuild(0);}
            catch{Enabled=false;save.Enabled=remove.Enabled=false;hint.Text="无法读取供应商列表，原文件已保留。";}
        }
    }
}
