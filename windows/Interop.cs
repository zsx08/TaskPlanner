// Local test peer. Input and output are encrypted in-memory version files, never a real WebDAV server.
sealed class Interop : HttpMessageHandler {
    readonly Row files=new();
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage req,CancellationToken ct){
        var name=req.RequestUri!.Segments.Last();
        string text;
        if(req.Method.Method=="PROPFIND") text="<multistatus xmlns='DAV:'>"+string.Concat(files.Keys.Select(f=>"<response><href>/test/"+f+"</href></response>"))+"</multistatus>";
        else if(req.Method.Method=="GET") text=files[name];
        else if(req.Method.Method=="PUT") {files.Add(name,await req.Content!.ReadAsStringAsync(ct));text="";}
        else throw new InvalidOperationException();
        return new(){Content=new StringContent(text)};
    }
    public static async Task<int> Run(){
        try{
            using var fake=new Interop();
            using var read=new StreamReader(Console.OpenStandardInput());
            using var write=new StreamWriter(Console.OpenStandardOutput(),new UTF8Encoding(false));
            var code=read.ReadLine()!;
            var backup=Portable.Read(read.ReadLine()!,code);
            foreach(var kv in JsonSerializer.Deserialize<Row>(read.ReadLine()!)!)fake.files.Add(kv.Key,kv.Value);
            using var cloud=new Cloud("sample@example.invalid","unused",code,fake);
            var snapshot=await cloud.Fetch();
            Data local=new(backup);
            local["entry/00000000-0000-0000-0000-000000000009"]=new(){["type"]="TASK",["title"]="桌面离线新建",["inbox"]="true",["desc"]=""};
            var merged=Portable.Merge(backup,local,snapshot.Rows,(_,_,_)=>throw new InvalidOperationException());
            var after=await cloud.Publish(snapshot,merged,new string('b',32));
            if(after.Head.Length!=2)return 2;
            var result=await cloud.Fetch();
            await write.WriteLineAsync(JsonSerializer.Serialize(fake.files));
            await write.WriteLineAsync(Portable.Write(result.Rows,code));
            return 0;
        }catch { return 1; }
    }
}
