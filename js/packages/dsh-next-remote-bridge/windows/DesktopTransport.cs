using System;
using System.IO;
using System.Diagnostics;
using System.Linq;
using System.Text.RegularExpressions;

class DesktopTransport {
    static System.Threading.Tasks.Task Pump(Stream input, Stream output) {
        return System.Threading.Tasks.Task.Factory.StartNew(()=>{
            var buffer=new byte[65536];int count;
            try{while((count=input.Read(buffer,0,buffer.Length))>0){output.Write(buffer,0,count);output.Flush();}}
            catch(IOException){}finally{output.Dispose();}
        },System.Threading.Tasks.TaskCreationOptions.LongRunning);
    }
    static string Quote(string value) {
        return "\"" + Regex.Replace(value, @"(\\*)(""|$)", m =>
            new String('\\', 2*m.Groups[1].Length)+(m.Groups[2].Length>0?"\\\"":"")) + "\"";
    }
    static int Main(string[] args) {
        string binary=Environment.GetEnvironmentVariable("SUGARDOT_DESKTOP_CLI");
        string name=Environment.GetEnvironmentVariable("SUGARDOT_DESKTOP_ID");
        if(String.IsNullOrEmpty(binary)||!File.Exists(binary)||!String.Equals(Path.GetFileName(binary),"codex.exe",StringComparison.OrdinalIgnoreCase))return 2;
        var runtime=AppDomain.CurrentDomain.BaseDirectory;
        bool relay=args.Contains("app-server") && !args.Any(a=>a.StartsWith("--listen")||a.StartsWith("--ws-")||a=="--stdio"||a=="--help"||a=="--print-startup-config") && !args.Contains("daemon") && !args.Contains("proxy") && !args.Contains("generate-ts") && !args.Contains("generate-json-schema");
        var prefix=relay?new[]{Path.Combine(runtime,"plugin","desktop-server.js"),binary,name}:new string[0];
        var info=new ProcessStartInfo(relay?Path.Combine(runtime,"node.exe"):binary,String.Join(" ",prefix.Concat(args).Select(Quote))){UseShellExecute=false,CreateNoWindow=true};
        foreach(var key in new[]{"SUGARDOT_DESKTOP_ID","SUGARDOT_DESKTOP_CLI","CODEX_CLI_PATH","NODE_OPTIONS","NODE_PATH"})info.EnvironmentVariables.Remove(key);
        info.EnvironmentVariables["CODEX_APP_RUNTIME_CLI_PATH"]=binary;
        info.RedirectStandardInput=info.RedirectStandardOutput=info.RedirectStandardError=true;
        using(var child=Process.Start(info)){
            var output=Pump(child.StandardOutput.BaseStream,Console.OpenStandardOutput());
            var errors=Pump(child.StandardError.BaseStream,Console.OpenStandardError());
            Pump(Console.OpenStandardInput(),child.StandardInput.BaseStream);
            child.WaitForExit();output.Wait();errors.Wait();return child.ExitCode;
        }
    }
}
