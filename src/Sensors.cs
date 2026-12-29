using System.IO.MemoryMappedFiles;
using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32;
using LibreHardwareMonitor.Hardware;
using System.Text.Json;

record Reading(string cpu,string gpu,int? ct,int? gt,int? cl,int? gl,long ts,
    double? cw=null,int? cf=null,double? gw=null,int? gf=null,
    ulong? memUsed=null,ulong? memTotal=null,long? down=null,long? up=null);

record CpuReading(int Temp=-1,float Watts=float.NaN,float Clock=float.NaN);

sealed class SystemStats {
    [DllImport("kernel32.dll")] static extern bool GlobalMemoryStatusEx([In,Out] ulong[] values);
    [DllImport("iphlpapi.dll")] static extern uint GetIfTable2(out IntPtr table);
    [DllImport("iphlpapi.dll")] static extern void FreeMibTable(IntPtr table);
    Dictionary<long,(long rx,long tx)> previous=new();
    long last;
    public (long? down,long? up) Traffic(){
        if(GetIfTable2(out var table)!=0)return(null,null);
        var current=new Dictionary<long,(long rx,long tx)>();
        try{
            // MIB_IF_TABLE2 is 8-byte aligned on x64. Filter operational hardware links.
            for(int i=0;i<Marshal.ReadInt32(table);i++){
                var row=table+8+1352*i;
                if(Marshal.ReadInt32(row,1156)!=1 || (Marshal.ReadByte(row,1152)&3)!=1 ||
                   Marshal.ReadInt32(row,1128) is not (6 or 71 or 243 or 244))continue;
                current[Marshal.ReadInt64(row)]=(Marshal.ReadInt64(row,1208),Marshal.ReadInt64(row,1280));
            }
        }finally{FreeMibTable(table);}
        long now=Environment.TickCount64;
        double seconds=(now-last)/1000d;
        long rx=0,tx=0;bool valid=false;
        foreach(var (id,v) in current){
            if(!previous.TryGetValue(id,out var old)||v.rx<old.rx||v.tx<old.tx)continue;
            rx+=v.rx-old.rx;tx+=v.tx-old.tx;valid=true;
        }
        last=now;previous=current;
        if(!valid||seconds<=0||seconds>=10)return(null,null);
        return ((long)Math.Round(rx/seconds),(long)Math.Round(tx/seconds));
    }
    public static (ulong? used,ulong? total) Memory(){
        ulong[] values=new ulong[8];values[0]=64;
        if(!GlobalMemoryStatusEx(values)||values[1]==0)return(null,null);
        return(values[1]-values[2],values[1]);
    }
}
static class Sensors {
    [DllImport("kernel32.dll")] static extern bool GetSystemTimes(out long idle,out long kernel,out long user);
    public static volatile Reading Current=new("CPU","GPU",null,null,null,null,0);
    public static string Json=>JsonSerializer.Serialize(Current);
    public static CpuReading Local=>local; static volatile CpuReading local=new();
    public static volatile string Info="正在检测温度传感器…";
    public static CpuReading Shared(string mapName=@"Local\LX04CpuTemp_v1"){
        try{
            using var m=MemoryMappedFile.OpenExisting(mapName,MemoryMappedFileRights.Read);
            using var v=m.CreateViewAccessor(0,0,MemoryMappedFileAccess.Read);
            var stamp=v.ReadInt64(8);var t=v.ReadSingle(0);var w=v.ReadSingle(4);var f=v.Capacity>=20?v.ReadSingle(16):float.NaN;
            if(t is >0 and <130 && stamp>0 && stamp==v.ReadInt64(8) && Environment.TickCount64-stamp is >=0 and <6000) return new((int)Math.Round(t),w,f);
        }catch{}
        return new();
    }
    public static int? ParseMetric(string text)=>double.TryParse(text,System.Globalization.NumberStyles.Float,System.Globalization.CultureInfo.InvariantCulture,out var value)&&value is >=0 and <=200?(int)Math.Round(value):null;
    public static int Rank(string name){
        string n=name.ToLowerInvariant();
        return n.Contains("tctl/tdie")?0:n.Contains("package")?1:n.Contains("tdie")?2:n.Contains("core max")?3:n.Contains("core average")?4:5;
    }
    public static async Task Thermal(CancellationToken token,bool helper=false){
        var pc=new Computer{IsCpuEnabled=true};
        try{
            while(!token.IsCancellationRequested){
                if(!helper && Shared().Temp>0){await Task.Delay(2000,token);continue;}
                try{
                    pc.Open();
                    while(!token.IsCancellationRequested){
                        var list=new List<ISensor>();var all=new List<ISensor>();
                        foreach(var h in pc.Hardware.Where(h=>h.HardwareType==HardwareType.Cpu)){
                            h.Update();all.AddRange(h.Sensors);
                            list.AddRange(h.Sensors.Where(s=>s.SensorType==SensorType.Temperature && s.Value is >0 and <130));
                        }
                        var best=list.OrderBy(s=>Rank(s.Name)).ThenByDescending(s=>s.Value).FirstOrDefault();
                        var power=all.FirstOrDefault(s=>s.SensorType==SensorType.Power && s.Name is "Package" or "CPU Package")?.Value;
                        var clocks=all.Where(s=>s.SensorType==SensorType.Clock && s.Value is >0 and <10000);
                        var average=clocks.FirstOrDefault(s=>s.Name=="Cores (Average)")?.Value ??
                            clocks.Where(s=>System.Text.RegularExpressions.Regex.IsMatch(s.Name,@"^(CPU )?Core #[0-9]+$"))
                            .Select(s=>s.Value).Average();
                        local=new(best==null?-1:(int)Math.Round(best.Value.Value),power??float.NaN,average??float.NaN);
                        
                        await Task.Delay(2000,token);
                        if(!helper && Shared().Temp>0){pc.Close();local=new();break;}
                    }
                }catch(OperationCanceledException){break;}
                catch{local=new();pc.Close();await Task.Delay(10000,token);}
            }
        }finally{pc.Close();}
    }
    public static async Task Sample(CancellationToken token){
        var cpu=Registry.GetValue(@"HKEY_LOCAL_MACHINE\HARDWARE\DESCRIPTION\System\CentralProcessor\0","ProcessorNameString","CPU")?.ToString()?.Trim()??"CPU";
        var stats=new SystemStats();stats.Traffic();
        string smi=Path.Combine(Environment.SystemDirectory,"nvidia-smi.exe");
        GetSystemTimes(out var i,out var k,out var u);
        while(!token.IsCancellationRequested){
            await Task.Delay(1000,token);
            string gpu="GPU"; int? gt=null,gl=null,gf=null;double? gw=null;
            if(File.Exists(smi))try{
                Task<string> Query(string extra)=>Runner.Run(smi,4000,"--query-gpu=name,temperature.gpu,utilization.gpu"+extra,"--format=csv,noheader,nounits");
                string result;
                try{result=await Query(",power.draw.instant,clocks.current.graphics");}
                catch(IOException){result=await Query("");}
                var row=result.Split('\n')[0].Split(',');
                gpu=row[0].Trim().Replace("NVIDIA GeForce ","");
                gt=ParseMetric(row[1]);
                gl=ParseMetric(row[2]);
                if(row.Length>=5){
                    if(double.TryParse(row[3],System.Globalization.NumberStyles.Float,System.Globalization.CultureInfo.InvariantCulture,out var w)&&w>=0&&w<2000)gw=Math.Round(w,2);
                    if(int.TryParse(row[4],out var mhz)&&mhz is >0 and <10000)gf=mhz;
                }
            }catch{}
            GetSystemTimes(out var a,out var b,out var c);
            int load=Math.Clamp((int)Math.Round(100-100.0*(a-i)/Math.Max(1,b+c-k-u)),0,100);
            (i,k,u)=(a,b,c);
            var metrics=Shared();int temp=metrics.Temp;
            if(temp>0) Info="CPU 温度来自本机测温服务";
            else {metrics=local;temp=metrics.Temp;Info=temp>0?"CPU 温度来自 LibreHardwareMonitor":"温度不可用 · 检查 PawnIO 和管理员权限";}
            var (used,total)=SystemStats.Memory();var (down,up)=stats.Traffic();
            Current=new(cpu,gpu,temp>0?temp:null,gt,load,gl,DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                metrics.Watts is >0 and <1000?Math.Round(metrics.Watts,2):null,
                metrics.Clock is >0 and <10000?(int)Math.Round(metrics.Clock):null,
                gw,gf,used,total,down,up);
            await Task.Delay(800,token);
        }
    }
}



