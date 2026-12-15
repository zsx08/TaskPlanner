global using Row = System.Collections.Generic.Dictionary<string,string>;
global using Data = System.Collections.Generic.Dictionary<string,System.Collections.Generic.Dictionary<string,string>>;
global using System.Text;
global using System.Text.Json;
using System.IO.Compression;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Xml.Linq;

static class Portable
{
    public static string Encode(byte[] bytes)=>Convert.ToBase64String(bytes).Replace('+','-').Replace('/','_');
    public static byte[] Decode(string text){
        var s=text.Trim().Replace('-','+').Replace('_','/');
        return Convert.FromBase64String(s.PadRight((s.Length+3)/4*4,'='));
    }
    public static string NewKey()=>Encode(RandomNumberGenerator.GetBytes(32));
    public static string Lock(string code,string data,string purpose="backup-v1"){
        var key=Decode(code);
        if(key.Length!=32) throw new InvalidDataException("恢复码长度不正确");
        using var cipher=new AesGcm(key,16);
        var bytes=Encoding.UTF8.GetBytes(data);
        var target=new byte[bytes.Length+28];
        RandomNumberGenerator.Fill(target.AsSpan(0,12));
        cipher.Encrypt(target.AsSpan(0,12),bytes,target.AsSpan(12,bytes.Length),target.AsSpan(12+bytes.Length),Encoding.UTF8.GetBytes(purpose));
        return Encode(target);
    }
    public static string Unlock(string code,string text,string purpose="backup-v1"){
        var key=Decode(code);
        if(key.Length!=32) throw new InvalidDataException("恢复码长度不正确");
        using var cipher=new AesGcm(key,16);
        var raw=Decode(text);
        if(raw.Length<28) throw new InvalidDataException("文件不完整");
        var plain=new byte[raw.Length-28];
        cipher.Decrypt(raw.AsSpan(0,12),raw.AsSpan(12,plain.Length),raw.AsSpan(12+plain.Length),plain,Encoding.UTF8.GetBytes(purpose));
        return Encoding.UTF8.GetString(plain);
    }
    public static Data Read(string text,string key){
        if(!text.StartsWith("TP1:",StringComparison.Ordinal)) throw new InvalidDataException("请选择 TP1 加密备份");
        var data=JsonSerializer.Deserialize<Data>(Unlock(key,text[4..]))!;
        if(!data.ContainsKey("term")) throw new InvalidDataException("缺少学期数据");
        return data;
    }
    public static string Write(Data data,string key)=>"TP1:"+Lock(key,JsonSerializer.Serialize(data));
    public static bool Same(Row? a,Row? b)=>a==b || a!=null && b!=null && a.Count==b.Count &&
        a.All(kv=>b.TryGetValue(kv.Key,out var value) && value==kv.Value);
    static readonly string[] StructuralFields=["type","count","ARCHIVED_AT","COMMITMENT"];
    public static Data Merge(Data baseline,Data local,Data cloud,Func<string,Row?,Row?,bool> choose){
        Data result=new();
        foreach(var id in local.Keys.Union(cloud.Keys)){
            var a=local.GetValueOrDefault(id);
            var b=cloud.GetValueOrDefault(id);
            var old=baseline.GetValueOrDefault(id);
            // Match Android's three-way merge for independent edits to the same entry.
            if(id.StartsWith("entry/",StringComparison.Ordinal) && old!=null && a!=null && b!=null &&
               !Same(a,b) && !Same(a,old) && !Same(b,old) &&
               StructuralFields.All(k=>a.GetValueOrDefault(k)==b.GetValueOrDefault(k))){
                Row joined=new();
                foreach(var field in a.Keys.Union(b.Keys)){
                    var left=a.GetValueOrDefault(field);
                    var right=b.GetValueOrDefault(field);
                    var original=old.GetValueOrDefault(field);
                    var value=left==right||right==original?left:left==original?right:choose(id,a,b)?left:right;
                    if(value!=null)joined[field]=value;
                }
                result[id]=joined;
                continue;
            }
            var winner=Same(a,b)||Same(old,b)?a:Same(old,a)?b:choose(id,a,b)?a:b;
            if(winner!=null)result[id]=winner;
        }
        return result;
    }
}
sealed record Snapshot(string[] Head,Data Rows,string[] Deleted,Dictionary<string,long> Edits,bool Concurrent=false){
    public static long Time(Row? row)=>long.TryParse(row?.GetValueOrDefault("TOUCHED"),out var n)?n:0;
    public Data Resolve(Data baseline,Data local){
        var copy=new Data(local);
        foreach(var id in Deleted)
            if(!baseline.ContainsKey(id)&&Time(copy.GetValueOrDefault(id))<=Edits.GetValueOrDefault(id))copy.Remove(id);
        return Portable.Merge(baseline,copy,Rows,(id,a,b)=>Time(a)>Edits.GetValueOrDefault(id));
    }
}
sealed class Cloud : IDisposable {
    const string Root="https://dav.jianguoyun.com/dav/我的坚果云/TaskPlanner-v1/";
    static readonly Regex Pattern=new("^tp1-[0-9a-f]{32}-[1-9][0-9]{0,14}-[0-9a-f]{32}\\.bin$");
    readonly HttpClient http;
    readonly string code,owner;
    public Cloud(string email,string password,string code,HttpMessageHandler? transport=null){
        http=new HttpClient(transport??new HttpClientHandler{AllowAutoRedirect=false}) { Timeout=TimeSpan.FromSeconds(40),MaxResponseContentBufferSize=8388608 };
        email=email.Trim().ToLowerInvariant();
        if(!email.Contains('@')||email.Contains(':')||password.Length==0||Portable.Decode(code).Length!=32)throw new InvalidDataException("请检查邮箱、应用密码及恢复码");
        this.code=code;
        owner=Portable.Encode(SHA256.HashData(Encoding.UTF8.GetBytes(email)));
        http.DefaultRequestHeaders.Authorization=new AuthenticationHeaderValue("Basic",Convert.ToBase64String(Encoding.UTF8.GetBytes(email+":"+password.Trim())));
    }
    public void Dispose()=>http.Dispose();
    static string Writer(string file)=>file.Split('-')[1];
    static long Rev(string file)=>long.Parse(file.Split('-')[2],System.Globalization.CultureInfo.InvariantCulture);
    string Purpose(string file)=>"planner-dav-v1/"+owner+"/"+file;
    async Task<string[]> List(){
        using var req=new HttpRequestMessage(new HttpMethod("PROPFIND"),Root);
        req.Headers.Add("Depth","1");
        req.Content=new StringContent("<D:propfind xmlns:D='DAV:'><D:prop><D:resourcetype/></D:prop></D:propfind>",Encoding.UTF8,"application/xml");
        using var res=await http.SendAsync(req);
        res.EnsureSuccessStatusCode();
        var xml=await res.Content.ReadAsStringAsync();
        if(xml.Contains("<!DOCTYPE",StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException();
        var files=XDocument.Parse(xml).Descendants(XName.Get("href","DAV:")).Select(e=>Uri.UnescapeDataString(e.Value.Split('/').Last()))
            .Where(f=>Pattern.IsMatch(f)).Distinct().ToList();
        if(files.Count==0) throw new InvalidDataException("请先在安卓端完成首次同步");
        var groups=files.GroupBy(Writer).ToList();
        if(groups.Count>32) throw new InvalidDataException("同步设备过多");
        return groups.Select(g=>g.Single(x=>Rev(x)==g.Max(Rev))).Order(StringComparer.Ordinal).ToArray();
    }
    async Task<JsonElement> Payload(string file){
        if(!Pattern.IsMatch(file)) throw new InvalidDataException();
        var bytes=Portable.Decode(Portable.Unlock(code,await http.GetStringAsync(Root+file),Purpose(file)));
        using var input=new GZipStream(new MemoryStream(bytes),CompressionMode.Decompress);
        using var clear=new MemoryStream();
        byte[] buf=new byte[8192];
        int n;
        while((n=input.Read(buf))>0){
            if(clear.Length+n>33554432)throw new InvalidDataException();
            clear.Write(buf,0,n);
        }
        return JsonSerializer.Deserialize<JsonElement>(clear.ToArray());
    }
    public async Task<Snapshot> Fetch(){
        var head=await List();
        var copies=new List<(string File,string[] Seen,JsonElement Payload)>();
        foreach(var f in head){
            var obj=await Payload(f);
            var seen=obj.GetProperty("parents").GetString()!.Split(',',StringSplitOptions.RemoveEmptyEntries);
            if(seen.Any(p=>!head.Any(h=>h==p || Writer(h)==Writer(p)&&Rev(h)>Rev(p))))
                throw new InvalidDataException("云端版本尚未到齐，请稍后重试");
            copies.Add((f,seen,obj));
        }
        var tips=copies.Where(c=>!copies.Any(other=>other.Seen.Contains(c.File))).ToArray();
        if(tips.Length==0)throw new InvalidDataException("云端版本异常");
        Data joined=new();
        Dictionary<string,long> times=new();
        foreach(var (f,_,obj) in tips){
            Data data;
            if(obj.TryGetProperty("anchor",out var a)){
                var anchor=a.GetString()!;
                if(!Pattern.IsMatch(anchor)||Writer(anchor)!=Writer(f)||Rev(anchor)>=Rev(f))throw new InvalidDataException();
                data=(await Payload(anchor)).GetProperty("records").Deserialize<Data>()!;
                foreach(var k in obj.GetProperty("removed").Deserialize<string[]>()!)data.Remove(k);
                foreach(var kv in obj.GetProperty("delta").Deserialize<Data>()!)data[kv.Key]=kv.Value;
            }else data=obj.GetProperty("records").Deserialize<Data>()!;
            if(!data.ContainsKey("term"))throw new InvalidDataException();
            var deleted=obj.GetProperty("deleted").Deserialize<string[]>()!;
            var fallback=obj.TryGetProperty("published",out var p)?p.GetInt64():0L;
            var dates=obj.TryGetProperty("edits",out var e)?e.Deserialize<Dictionary<string,long>>()!:
                data.Keys.Union(deleted).ToDictionary(k=>k,k=>fallback);
            foreach(var id in data.Keys.Union(deleted)){
                long date=dates.GetValueOrDefault(id);
                if(times.TryGetValue(id,out var other)&&other>=date)continue;
                times[id]=date;
                if(data.TryGetValue(id,out var row))joined[id]=row;
                else joined.Remove(id);
            }
        }
        if(!joined.ContainsKey("term"))throw new InvalidDataException("缺少学期数据");
        return new(head,joined,times.Keys.Except(joined.Keys).ToArray(),times,tips.Length>1);
    }
    public async Task<Snapshot> Publish(Snapshot before,Data next,string writer){
        var number=before.Head.Where(x=>Writer(x)==writer).Select(Rev).DefaultIfEmpty().Max()+1;
        var file="tp1-"+writer+"-"+number+"-"+Guid.NewGuid().ToString("N")+".bin";
        var deleted=before.Deleted.Union(before.Rows.Keys).Except(next.Keys).ToArray();
        var now=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var edits=next.Keys.Union(deleted).ToDictionary(k=>k,k=>
            Portable.Same(before.Rows.GetValueOrDefault(k),next.GetValueOrDefault(k)) ? before.Edits.GetValueOrDefault(k) :
            Snapshot.Time(next.GetValueOrDefault(k)) is >0 and var t ? Math.Max(t,before.Edits.GetValueOrDefault(k)) : now);
        var payload=JsonSerializer.SerializeToUtf8Bytes(new {
            edits,
            parents=string.Join(",",before.Head),records=next,deleted,added=next.Keys.Except(before.Rows.Keys).ToArray(),
            replaced=before.Rows.Where(kv=>!Portable.Same(kv.Value,next.GetValueOrDefault(kv.Key))).ToDictionary(),
            published=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
        if(payload.Length>33554432)throw new InvalidDataException();
        using var buf=new MemoryStream();
        using(var zip=new GZipStream(buf,CompressionLevel.Optimal,true))zip.Write(payload);
        var cipher=Portable.Lock(code,Portable.Encode(buf.ToArray()),Purpose(file));
        if(cipher.Length>8388608 || !(await List()).SequenceEqual(before.Head))throw new InvalidDataException("云端已变化或文件过大，未上传");
        using var res=await http.PutAsync(Root+file,new StringContent(cipher,Encoding.UTF8,"application/octet-stream"));
        res.EnsureSuccessStatusCode();
        if(await http.GetStringAsync(Root+file)!=cipher)throw new InvalidDataException("上传回读失败，请重新同步");
        return new(before.Head.Where(x=>Writer(x)!=writer).Append(file).Order(StringComparer.Ordinal).ToArray(),next,deleted,edits);
    }
}
