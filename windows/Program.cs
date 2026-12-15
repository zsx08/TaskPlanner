using System.Security.Cryptography;
using System.Globalization;
using System.Text.Json.Nodes;

static class Program {
    [STAThread] static int Main(string[] args){
        if(args.Contains("--interop-test")) return Interop.Run().GetAwaiter().GetResult();
        if(args.Contains("--self-test")){
            if(Portable.Read("TP1:AAAAAAAAAAAAAAAAtYU0WD8NSVR8bLan24HpOkhCMfoFkAdF44_EulcqF-uzLpMSb3jRSXbFaRVqPAfVOjzfwhE9ngBuffE5xUBxBe3E",Portable.Encode(new byte[32]))["term"]["start"]!="2026-12-14")return 5;
            string code=Portable.NewKey();
            Data rows=new(){["term"]=new(){["start"]="2026-12-14",["end"]="2027-01-01"},["entry/"+Guid.NewGuid()]=new(){["title"]="算法"}};
            var saved=Portable.Write(rows,code);
            if(!Portable.Same(Portable.Read(saved,code)["term"],rows["term"]))return 1;
            try { Portable.Read(saved,Portable.NewKey());return 2;}catch(CryptographicException){}
            if(Portable.Merge(rows,rows,new Data(),(_,_,_)=>true).Count!=0)return 3;
            var merged=Portable.Merge(new Data(),rows,new Data{["term"]=new(){["start"]="a"}},(_,_,_)=>true);
            if(!Portable.Same(rows["term"],merged["term"]))return 4;
            var cloud=new Snapshot([],rows,[],new(){["term"]=20});
            Data local=new(){["term"]=new(){["start"]="new",["TOUCHED"]="30"}};
            if(cloud.Resolve(new(),local)["term"]["start"]!="new")return 7;
            local["term"]["TOUCHED"]="10";
            if(!Portable.Same(cloud.Resolve(new(),local)["term"],rows["term"]))return 8;
            Data original=new(){["entry/test"]=new(){["title"]="A",["desc"]="B"}};
            Data phone=new(){["entry/test"]=new(){["title"]="A1",["desc"]="B"}};
            Data desktop=new(){["entry/test"]=new(){["title"]="A",["desc"]="B1"}};
            var combined=Portable.Merge(original,desktop,phone,(_,_,_)=>throw new InvalidOperationException());
            if(combined["entry/test"]["title"]!="A1"||combined["entry/test"]["desc"]!="B1")return 9;
            ApplicationConfiguration.Initialize();
            using var form=new Planner();
            return form.Smoke() ? 0 : 6;
        }
        ApplicationConfiguration.Initialize();
        Application.Run(new Planner());
        return 0;
    }
}

sealed class Planner:Form {
    Data rows=new(),baseline=new();
    Snapshot? prior;
    string owner="",key="",path="";
    bool dirty,loading;
    bool draft;
    bool Discard()=>!draft||Yes("尚未应用编辑，放弃当前表单内容？");
    readonly ListBox list=new(){Dock=DockStyle.Fill,IntegralHeight=false,BorderStyle=BorderStyle.None,ItemHeight=34};
    readonly TextBox search=new(){PlaceholderText="搜索名称或介绍",Width=240};
    readonly TextBox title=new(){Width=420,PlaceholderText="名称"};
    readonly TextBox desc=new(){Width=420,Height=126,Multiline=true,ScrollBars=ScrollBars.Vertical};
    readonly ComboBox kind=new(){DropDownStyle=ComboBoxStyle.DropDownList,Width=160};
    readonly TextBox plan=new(){PlaceholderText="年月日 · 20261215",Width=220,MaxLength=8};
    readonly TextBox deadline=new(){PlaceholderText="年月日时分 · 202612150930",Width=320,MaxLength=12};
    readonly CheckBox inbox=new(){Text="收集箱",AutoSize=true};
    JsonArray slots=new();
    readonly ListBox blocks=new(){Width=412,Height=100};
    readonly Label status=new(){Dock=DockStyle.Bottom,Height=46,TextAlign=ContentAlignment.MiddleLeft,Padding=new(15,0,0,0)};
    readonly Label info=new(){Text="请选择条目",Width=430,Height=70};
    readonly FlowLayoutPanel editor=new(){Dock=DockStyle.Right,Width=474,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new(16),BackColor=Color.White};
    static readonly Row types=new(){["TASK"]="任务",["PROJECT"]="项目",["GOAL"]="目标",["EVENT"]="日程",["ROUTINE"]="例行事项",["IDEA"]="构想与规划"};
    string filter="全部",id="";
    sealed record Line(string Id,string Label){public override string ToString()=>Label;}
    static Button Btn(string text,Action run){
        var b=new Button{Text=text,FlatStyle=FlatStyle.Flat,AutoSize=true,Height=42,BackColor=Color.FromArgb(222,241,233),ForeColor=Color.FromArgb(16,94,71),Padding=new(7,4,7,4)};
        b.FlatAppearance.BorderSize=0;
        b.Click+=(_,_)=>{try{run();}catch(Exception e){MessageBox.Show(Explain(e));}};
        return b;
    }
    static string Explain(Exception e)=>e is CryptographicException or FormatException ? "密钥不符或文件损坏，请核对恢复码" : e.Message;
    static Label LabelOf(string s)=>new(){Text=s,AutoSize=true,Padding=new(0,6,0,3)};
    static bool Yes(string s)=>MessageBox.Show(s,"个人任务规划",MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)==DialogResult.Yes;
    public Planner(){
        Text="个人任务规划  ·  Windows";Width=1180;Height=800;MinimumSize=new(960,720);
        StartPosition=FormStartPosition.CenterScreen;Font=new Font("Microsoft YaHei UI",10);
        BackColor=Color.FromArgb(245,248,246);ForeColor=Color.FromArgb(22,45,39);
        var top=new FlowLayoutPanel{Dock=DockStyle.Top,Height=69,Padding=new(12,10,5,5)};
        var filters=new FlowLayoutPanel{Dock=DockStyle.Top,Height=108,Padding=new(12,8,8,6)};
        top.Controls.AddRange([Btn("打开加密备份",Open),Btn("另存",()=>Save(true)),Btn("保存",()=>Save(false)),
            Btn("坚果云同步",async()=>await Sync()),Btn("＋ 收集",()=>{if(Discard())SelectRow("");}),search]);
        foreach(var f in new[]{"全部","今日","收集箱","任务","目标","项目","日程","构想与规划","例行事项","归档","课程"})
            filters.Controls.Add(Btn(f,()=>{filter=f;Reload();}));
        var center=new Panel{Dock=DockStyle.Fill,Padding=new(15)};
        center.Controls.Add(list);
        editor.Controls.AddRange([info,LabelOf("名称"),title,kind,inbox,LabelOf("计划执行日期"),plan,LabelOf("截止日期与时间"),deadline,
            LabelOf("介绍"),desc,Btn("应用修改",Apply),Btn("切换子任务完成状态",Check),
            LabelOf("日程安排 · 双击编辑"),blocks,Btn("新增时间段",()=>Slot(-1)),Btn("移除所选时间段",()=>{
                if(blocks.Enabled && blocks.SelectedIndex>=0){slots.RemoveAt(blocks.SelectedIndex);draft=true;RenderBlocks();}
            })]);
        blocks.DoubleClick+=(_,_)=>Slot(blocks.SelectedIndex);
        Controls.AddRange([center,editor,filters,top,status]);
        search.TextChanged+=(_,_)=>Reload();
        kind.Items.AddRange(types.Values.ToArray());
        list.SelectedIndexChanged+=(_,_)=>{if(!loading && list.SelectedItem is Line l){ if(Discard())SelectRow(l.Id);else list.ClearSelected(); }};
        foreach(Control box in new Control[]{title,desc,kind})box.TextChanged+=(_,_)=>draft=true;
        inbox.CheckedChanged+=(_,_)=>draft=true;
        foreach(var input in new[]{plan,deadline}){
            input.TextChanged+=(_,_)=>draft=true;
            input.KeyPress+=(_,e)=>e.Handled=!char.IsControl(e.KeyChar)&&!char.IsAsciiDigit(e.KeyChar);
        }
        editor.Controls.Add(Btn("本机 AI 规划建议",async()=>await Suggest()));
        FormClosing+=(_,e)=>{if(!Discard()||dirty&&!Yes("仍有未保存到文件或云端的修改，放弃并退出？"))e.Cancel=true;};
        var monday=DateTime.Today.AddDays(-(((int)DateTime.Today.DayOfWeek+6)%7));
        rows["term"]=new(){["start"]=monday.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture),["end"]=monday.AddDays(111).ToString("yyyy-MM-dd",CultureInfo.InvariantCulture)};
        Reload();SelectRow("");
    }
    string Ask(string text,bool secret=true){
        using var dlg=new Form{Text="个人任务规划",StartPosition=FormStartPosition.CenterParent,ClientSize=new(540,160),Font=Font,FormBorderStyle=FormBorderStyle.FixedDialog};
        var box=new TextBox{Left=18,Top=58,Width=493,UseSystemPasswordChar=secret};
        var ok=Btn("确定",()=>dlg.DialogResult=DialogResult.OK);ok.Location=new(18,98);
        dlg.Controls.AddRange([new Label{Text=text,Left=16,Top=10,Width=510,Height=45},box,ok]);dlg.AcceptButton=ok;
        return dlg.ShowDialog(this)==DialogResult.OK?box.Text.Trim():"";
    }
    bool EnsureKey(){
        if(key!="")return true;
        var k=Ask("输入安卓端恢复码。首次使用可留空并另行创建。");
        if(k=="" && Yes("创建新的恢复码？已使用安卓端的用户请使用原恢复码。")){
            var generated=Portable.NewKey();
            using var dlg=new Form{Text="请保存恢复码，丢失无法恢复",ClientSize=new(530,85),StartPosition=FormStartPosition.CenterParent};
            dlg.Controls.Add(new TextBox{Text=generated,ReadOnly=true,Left=15,Top=24,Width=500});
            dlg.ShowDialog(this);
            if(Ask("请重新输入刚才保存的恢复码")!=generated)return false;
            k=generated;
        }
        if(k==""||Portable.Decode(k).Length!=32)return false;
        key=k;return true;
    }
    void Open(){
        if(!Discard())return;
        if(dirty&&!Yes("放弃未保存修改并打开另一份文件？"))return;
        using var dialog=new OpenFileDialog{Filter="加密备份|*.tpbackup"};
        if(dialog.ShowDialog()!=DialogResult.OK)return;
        var k=Ask("输入该备份的安卓端恢复码");if(k=="")return;
        var read=Portable.Read(File.ReadAllText(dialog.FileName),k);
        rows=read;baseline=new();prior=null;owner="";path=dialog.FileName;key=k;dirty=false;Reload();SelectRow("");
    }
    void Save(bool choose){
        if(draft){MessageBox.Show("请先点击应用修改");return;}
        if(!EnsureKey())return;
        var dest=path;
        if(dest==""||choose){
            using var dialog=new SaveFileDialog{Filter="加密备份|*.tpbackup",FileName="Planner-"+DateTime.Today.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture)+".tpbackup"};
            if(dialog.ShowDialog()!=DialogResult.OK)return;
            dest=dialog.FileName;
        }
        var temp=dest+"."+Guid.NewGuid().ToString("N")+".tmp";
        File.WriteAllText(temp,Portable.Write(rows,key));
        Portable.Read(File.ReadAllText(temp),key);
        File.Move(temp,dest,true);path=dest;dirty=false;Reload();
    }
    async Task Sync(){
        if(draft){MessageBox.Show("请先点击应用修改");return;}
        try{
            var mail=Ask("坚果云邮箱（请先在安卓端完成首次同步）",false).ToLowerInvariant();
            if(mail=="")return;
            if(owner!=""&&owner!=mail)throw new InvalidDataException("请先打开对应账号的备份");
            var password=Ask("坚果云第三方应用密码，仅本次使用");if(password=="")return;
            var candidate=key==""?Ask("安卓端恢复码"):key;if(candidate=="")return;
            using var cloud=new Cloud(mail,password,candidate);
            Enabled=false;status.Text="正在读取加密版本…";
            var snap=await cloud.Fetch();
            if(prior!=null && prior.Head.Any(f=>!snap.Head.Any(t=>f==t || f.Split('-')[1]==t.Split('-')[1]&&long.Parse(t.Split('-')[2],CultureInfo.InvariantCulture)>long.Parse(f.Split('-')[2],CultureInfo.InvariantCulture))))
                throw new InvalidDataException("检测到云端回退，已停止");
            var local=new Data(rows);
            if(prior==null && !local.Keys.Any(x=>x.StartsWith("course/",StringComparison.Ordinal)))local.Remove("term");
            var next=snap.Resolve(baseline,local);
            int changes=next.Keys.Union(snap.Rows.Keys).Count(x=>!Portable.Same(next.GetValueOrDefault(x),snap.Rows.GetValueOrDefault(x)));
            if(changes>0||snap.Concurrent){
                var folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"TaskPlanner");
                Directory.CreateDirectory(folder);
                var file=Path.Combine(folder,"writer");
                if(!File.Exists(file))File.WriteAllText(file,Guid.NewGuid().ToString("N"));
                var writer=Guid.ParseExact(File.ReadAllText(file),"N").ToString("N");
                snap=await cloud.Publish(snap,next,writer);
            }
            key=candidate;owner=mail;prior=snap;baseline=new Data(next);rows=next;dirty=path!="";Reload();SelectRow("");
            status.Text="同步完成 · 如需保留本地副本请保存";
        }catch(OperationCanceledException){status.Text="已取消或网络超时，请重新同步";}
        catch(Exception e){status.Text="同步未完成";MessageBox.Show(Explain(e));}
        finally {Enabled=true;}
    }
    static DateTime Stamp(string? s)=>long.TryParse(s,out long n)?DateTimeOffset.FromUnixTimeMilliseconds(n).LocalDateTime:DateTime.Today;
    void RenderBlocks(){
        blocks.Items.Clear();
        foreach(var s in slots)blocks.Items.Add(Stamp(s?["start"]?.ToString()).ToString("yyyy-MM-dd HH:mm",CultureInfo.InvariantCulture)+
            (s?["end"]==null?"":"  –  "+Stamp(s["end"]?.ToString()).ToString("MM-dd HH:mm",CultureInfo.InvariantCulture))+"  "+s?["result"]);
    }
    static DateTime? SlotTime(string raw,DateTime date){
        var text=raw.Trim();
        if(DateTime.TryParseExact(text,["HHmm","HH:mm"],CultureInfo.InvariantCulture,DateTimeStyles.None,out var clock))
            return date.Date+clock.TimeOfDay;
        return DateTime.TryParseExact(text,["yyyyMMddHHmm","yyyy-MM-dd HH:mm"],CultureInfo.InvariantCulture,DateTimeStyles.None,out var value)?value:null;
    }
    void Slot(int index){
        if(!blocks.Enabled||kind.Text is not ("日程" or "任务" or "例行事项"))return;
        var s=index<0?new JsonObject{["id"]=Guid.NewGuid().ToString(),["result"]="",["note"]=""}:slots[index]!.AsObject();
        using var dlg=new Form{Text="时间段",ClientSize=new Size(430,252),StartPosition=FormStartPosition.CenterParent,Font=Font};
        TextBox Input(string key)=>new(){Width=390,PlaceholderText="202612150930 或 09:30",
            Text=s[key]==null?"":Stamp(s[key]?.ToString()).ToString("yyyy-MM-dd HH:mm",CultureInfo.InvariantCulture)};
        var a=Input("start");
        var b=Input("end");
        var date=s["start"]!=null?Stamp(s["start"]?.ToString()).Date:
            DateTime.TryParseExact(plan.Text,"yyyyMMdd",CultureInfo.InvariantCulture,DateTimeStyles.None,out var planned)?planned:DateTime.Today;
        var panel=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,Padding=new Padding(12)};
        panel.Controls.AddRange([LabelOf($"开始 · 只填时分使用 {date:yyyy-MM-dd}"),a,LabelOf("结束（选填，默认同一天）"),b,Btn("确定",()=>{
            var start=SlotTime(a.Text,date);
            if(start==null){MessageBox.Show("请填写有效的开始时间");return;}
            var end=SlotTime(b.Text,start.Value);
            if(!string.IsNullOrWhiteSpace(b.Text)&&(end==null||end<=start)){MessageBox.Show("请检查结束时间，应晚于开始时间");return;}
            s["start"]=new DateTimeOffset(start.Value).ToUnixTimeMilliseconds();
            if(end!=null)s["end"]=new DateTimeOffset(end.Value).ToUnixTimeMilliseconds();
            else s.Remove("end");
            if(index<0)slots.Add(s);
            draft=true;RenderBlocks();dlg.Close();
        })]);
        dlg.Controls.Add(panel);dlg.ShowDialog(this);
    }
    void Reload(){
        loading=true;list.Items.Clear();
        foreach(var (key,r) in rows){
            bool course=key.StartsWith("course/",StringComparison.Ordinal);
            if(!course&&!key.StartsWith("entry/",StringComparison.Ordinal))continue;
            string name=r.GetValueOrDefault(course?"name":"title",""),type=types.GetValueOrDefault(r.GetValueOrDefault("type",""),"");
            var cat=course?"课程":r.ContainsKey("ARCHIVED_AT")?"归档":r.GetValueOrDefault("inbox")=="true"?"收集箱":type;
            var today=r.GetValueOrDefault("PLAN_DATE")==DateTime.Today.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture)||r.ContainsKey("DEADLINE")&&Stamp(r["DEADLINE"]).Date==DateTime.Today;
            bool hasSlot=r.TryGetValue("TIME_BLOCKS",out var raw)&&raw!="[]"&&cat!="归档"&&cat!="收集箱";
            if(hasSlot)today|=JsonNode.Parse(raw!)!.AsArray().Any(s=>s?["start"]!=null &&
                (s["end"]==null?Stamp(s["start"]?.ToString()).Date==DateTime.Today:
                Stamp(s["start"]?.ToString())<DateTime.Today.AddDays(1)&&Stamp(s["end"]?.ToString())>DateTime.Today));
            if(filter!="全部"&&filter!=cat&&!(filter=="今日"&&today&&(cat=="任务"||hasSlot))&&!(filter=="日程"&&hasSlot))continue;
            if(!(name+r.GetValueOrDefault("desc")).Contains(search.Text,StringComparison.OrdinalIgnoreCase))continue;
            list.Items.Add(new Line(key,$"  {cat}    {name}    {r.GetValueOrDefault("PLAN_DATE")}"));
        }
        status.Text=filter+"  ·  "+list.Items.Count+" 项     "+(path==""?"工作区":path)+(dirty?"    ● 修改未保存":"");
        loading=false;
    }
    void SelectRow(string key){
        id=key;var r=rows.GetValueOrDefault(id)??new Row();
        title.Text=r.GetValueOrDefault("title",r.GetValueOrDefault("name",""));desc.Text=r.GetValueOrDefault("desc",r.GetValueOrDefault("details",""));
        kind.SelectedItem=types.GetValueOrDefault(r.GetValueOrDefault("type","TASK"));kind.Enabled=key=="";
        inbox.Checked=key==""||r.GetValueOrDefault("inbox")=="true";inbox.Enabled=key==""||inbox.Checked;
        plan.Text=r.GetValueOrDefault("PLAN_DATE","").Replace("-","");
        deadline.Text=r.TryGetValue("DEADLINE",out var due)?Stamp(due).ToString("yyyyMMddHHmm",CultureInfo.InvariantCulture):"";
        info.Text=key==""?"快速收集 · 填写名称后应用修改":key.StartsWith("course/",StringComparison.Ordinal)?"课程 · "+r.GetValueOrDefault("location")+"  周"+r.GetValueOrDefault("weekday")+"  第"+r.GetValueOrDefault("section")+"大节（只读）":
            (r.ContainsKey("ARCHIVED_AT")?"已归档 · 只读":"条目详情  ·  子任务 "+r.GetValueOrDefault("count","1"))+"\n"+r.GetValueOrDefault("NEXT_ACTION");
        bool can=!key.StartsWith("course/",StringComparison.Ordinal)&&!r.ContainsKey("ARCHIVED_AT");
        desc.ReadOnly=title.ReadOnly=!can;
        blocks.Enabled=can;
        slots=JsonNode.Parse(r.GetValueOrDefault("TIME_BLOCKS","[]"))!.AsArray();
        RenderBlocks();
        plan.Enabled=deadline.Enabled=can;
        draft=false;
    }
    void Apply(){
        if(id.StartsWith("course/",StringComparison.Ordinal)||title.Text.Trim()==""||id!=""&&rows[id].ContainsKey("ARCHIVED_AT"))return;
        var type=types.First(x=>x.Value==(string)kind.SelectedItem!).Key;
        if(type=="EVENT"&&!inbox.Checked && slots.Count==0){MessageBox.Show("请先添加日程时间段");return;}
        var r=new Row(rows.GetValueOrDefault(id)??new Row());
        if(slots.Count>0 && type is ("TASK" or "EVENT" or "ROUTINE"))r["TIME_BLOCKS"]=slots.ToJsonString();
        else r.Remove("TIME_BLOCKS");
        r["title"]=title.Text.Trim();r["desc"]=desc.Text;r["type"]=type;r["inbox"]=inbox.Checked?"true":"false";
        if(type=="TASK"){
            if(plan.Text=="")r.Remove("PLAN_DATE");
            else if(DateTime.TryParseExact(plan.Text,"yyyyMMdd",CultureInfo.InvariantCulture,DateTimeStyles.None,out var p))
                r["PLAN_DATE"]=p.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture);
            else {MessageBox.Show("计划日期请填写 8 位年月日");return;}
        }
        if(type is "TASK" or "GOAL" or "PROJECT"){
            if(deadline.Text=="")r.Remove("DEADLINE");
            else if(!DateTime.TryParseExact(deadline.Text,"yyyyMMddHHmm",CultureInfo.InvariantCulture,DateTimeStyles.None,out var time)){
                MessageBox.Show("截止时间请填写 12 位年月日时分");return;
            }else if(!r.TryGetValue("DEADLINE",out var old)||Stamp(old).ToString("yyyyMMddHHmm",CultureInfo.InvariantCulture)!=deadline.Text)
                r["DEADLINE"]=new DateTimeOffset(time).ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);
        }
        if(type=="ROUTINE"&&!inbox.Checked) {
            r.TryAdd("REPEAT_RULE","每天");r.TryAdd("ROUTINE_START",DateTime.Today.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture));
        }
        if(type=="IDEA")r.TryAdd("COMMITMENT","IDEA");
        if(id=="")id="entry/"+Guid.NewGuid();
        r["TOUCHED"]=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);rows[id]=r;dirty=true;Reload();SelectRow(id);
    }
    void Check(){
        if(draft){MessageBox.Show("请先点击应用修改");return;}
        if(!rows.TryGetValue(id,out var row)||row.GetValueOrDefault("type")!="TASK"||row.ContainsKey("ARCHIVED_AT")||row["inbox"]=="true"){MessageBox.Show("请选择未归档任务");return;}
        int count=int.Parse(row.GetValueOrDefault("count","1"),CultureInfo.InvariantCulture);
        if(!int.TryParse(count==1?"1":Ask("子任务序号 1 至 "+count,false),out var i)||i<1||i>count)return;
        string k="sub/"+(i-1);
        var r=new Row(row);
        var mark=System.Text.Json.Nodes.JsonNode.Parse(r.GetValueOrDefault(k,"{}"))!.AsObject();
        if(mark["status"]?.ToString()=="STOPPED")return;
        if(mark["status"]?.ToString() is not ("WAITING" or "DONE") && mark["depends"] is {} dep && System.Text.Json.Nodes.JsonNode.Parse(r.GetValueOrDefault("sub/"+dep,"{}"))?["status"]?.ToString()!="DONE"){
            MessageBox.Show("请先完成前置子任务");return;
        }
        if(mark["status"]?.ToString() is "DONE" or "WAITING"){
            mark["status"]="OPEN";mark.Remove("remind");mark.Remove("completedAt");mark.Remove("completedOn");mark.Remove("remind");mark["condition"]="";
        }else{
            mark["status"]="DONE";mark["completedAt"]=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();mark["completedOn"]=int.Parse(DateTime.Now.ToString("yyyyMMdd",CultureInfo.InvariantCulture),CultureInfo.InvariantCulture);
        }
        r["count"]=count.ToString(CultureInfo.InvariantCulture);r[k]=mark.ToJsonString();r["TOUCHED"]=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);rows[id]=r;dirty=true;Reload();SelectRow(id);
    }
    public bool Smoke(){
        title.Text="数学作业";inbox.Checked=false;plan.Text="20261215";deadline.Text="202612151730";
        slots.Add(new JsonObject{["id"]=Guid.NewGuid().ToString(),["start"]=1780000000000L,["end"]=1780003600000L});
        slots.Add(new JsonObject{["id"]=Guid.NewGuid().ToString(),["start"]=1780000000000L});
        Apply();Check();
        var sample=new DateTime(2026,12,15,9,30,0);
        return SlotTime("0930",sample)==sample && SlotTime("202612150930",DateTime.Today)==sample &&
            SlotTime("202602300930",sample)==null && blocks.Items.Count==2 && !blocks.Items[1]!.ToString()!.Contains('–') &&
            rows[id]["title"]=="数学作业"&&rows[id]["sub/0"].Contains("DONE")&&rows[id]["PLAN_DATE"]=="2026-12-15"&&
            Stamp(rows[id]["DEADLINE"])==new DateTime(2026,12,15,17,30,0);
    }
    async Task Suggest(){
        if(title.Text.Trim()==""||!Yes("将当前名称和介绍交给本机 127.0.0.1:11434 的模型服务，返回任务拆解和时间安排建议。请确认已运行可信的本地模型服务。"))return;
        var model=Ask("本机已安装的 Ollama 模型名称",false);
        if(model=="")return;
        try{
            using var http=new HttpClient(new HttpClientHandler{AllowAutoRedirect=false,UseProxy=false}){Timeout=TimeSpan.FromSeconds(120)};
            var body=JsonSerializer.Serialize(new {model,stream=false,prompt="将以下事项拆成三到七项可验证的下一步，并给出时间安排建议。仅用中文回答。\n"+title.Text+"\n"+desc.Text});
            using var res=await http.PostAsync("http://127.0.0.1:11434/api/generate",new StringContent(body,Encoding.UTF8,"application/json"));
            res.EnsureSuccessStatusCode();
            var result=JsonElement.Parse(await res.Content.ReadAsStringAsync()).GetProperty("response").GetString();
            MessageBox.Show(result,"规划建议");
        }catch(Exception){MessageBox.Show("本机模型不可用，请检查服务和模型名称");}
    }
}
