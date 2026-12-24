package dev.doit.orbit;
import java.nio.file.*;
import java.util.*;
// Test-only: validates screens1815/cases.json A2UI through the real parser.
// Not shipped in the APK.
class Dyn15Test{
 public static void main(String[] args)throws Exception{
  String raw=new String(Files.readAllBytes(Paths.get(args[0])),"UTF-8");
  List<Object> cases=Json.arr(Json.parse(raw));
  int valid=0,emptyTotal=0,inventedTotal=0,toolOk=0;
  for(Object o:cases){
   Map<String,Object> c=Json.obj(o);
   String intent=Json.str(c.get("intent")),tool=Json.str(c.get("tool")),facts=Json.str(c.get("facts"));
   ArrayList<String[]> tools=Dyn.tools(tool);
   boolean tok=tool.equals("!none")?tools.isEmpty():tools.size()==1;
   if(tok)toolOk++;
   Map<String,Object> create=new LinkedHashMap<>();
   Map<String,Object> body=new LinkedHashMap<>();
   body.put("surfaceId","main");body.put("catalogId",A2ui.CATALOG);
   body.put("components",c.get("components"));body.put("dataModel",c.get("dataModel"));
   create.put("version","1.0");create.put("createSurface",body);
   A2ui.Surface s=new A2ui.Surface();
   boolean applied=s.apply(create);
   int before=s.comps.size();
   int pruned=s.pruneEmpty();
   boolean ok=applied&&s.valid();
   if(ok)valid++;
   emptyTotal+=pruned;
   String allowed=intent+"\n"+facts;
   ArrayList<String> bad=s.inventedNumbers(allowed);
   inventedTotal+=bad.size();
   System.out.println((ok?"VALID ":"INVALID ")+intent+" tools="+tools.size()
    +" comps="+before+" pruned="+pruned+" invented="+bad+" errors="+s.errors);
  }
  System.out.println("RESULT cases="+cases.size()+" valid="+valid+"/"+cases.size()
   +" toolParse="+toolOk+"/"+cases.size()+" prunedEmpty="+emptyTotal
   +" inventedNumbers="+inventedTotal);
  if(valid!=cases.size()||inventedTotal>0)System.exit(1);
 }
}
