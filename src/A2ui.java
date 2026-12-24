package dev.doit.orbit;
import java.util.*;
// A2UI v1.0 renderer state for the watch (https://a2ui.org/specification/v1.0-a2ui/).
// The agent (on-device model) sends JSON message envelopes; this class owns
// only the surface, the catalog trust boundary and data binding. No screen
// content, example or domain branch lives here.
//
// Watch catalog = A2UI Basic Catalog subset that fits a round watch
// (Column Row List Card Tabs Text Divider Button CheckBox Slider Image Icon)
// plus three extension components defined the same way (Stat Chart Progress).
// Anything outside the catalog is rejected/normalised, never executed.
final class A2ui{
 static final String CATALOG="dev.doit.orbit/catalogs/watch/1.0";
 static final String BASIC="https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json";
 static final Set<String> CATALOG_TYPES=new LinkedHashSet<>(Arrays.asList(
  "Column","Row","List","Card","Tabs","Text","Divider","Button","CheckBox",
  "Slider","Image","Icon","Stat","Chart","Table","Progress","Steps","Body","Body3D","Jelly","Bots","Map","Scene"));
 static final int MAXCOMP=24;

 static final class Surface{
  String surfaceId;
  boolean created;
  final LinkedHashMap<String,Map<String,Object>> comps=new LinkedHashMap<>();
  final ArrayList<String> order=new ArrayList<>();
  final LinkedHashMap<String,Object> data=new LinkedHashMap<>();
  final ArrayList<String> errors=new ArrayList<>();
  String prose=""; // model prose separated from JSON, shown as bubble

  void err(String m){if(errors.size()<32)errors.add(m);} // bounded: resolve() runs per frame
  Surface copy(){
   Surface s=new Surface();
   s.surfaceId=surfaceId;s.created=created;
   for(Map.Entry<String,Map<String,Object>> e:comps.entrySet())
    s.comps.put(e.getKey(),new LinkedHashMap<>(e.getValue()));
   s.order.addAll(order);s.data.putAll(data);s.prose=prose;
   return s;
  }

  // Apply one agent-to-renderer envelope. Returns true when accepted.
  // Models (observed Solar) sometimes pack several message kinds into one
  // envelope, e.g. a patch carrying updateDataModel AND updateComponents.
  // Split it and apply each part in dependency order (create, data,
  // components, delete) instead of rejecting the whole patch.
  boolean apply(Map<String,Object> msg){
   if(msg==null){err("E_MSG");return false;}
   ArrayList<String> kinds=new ArrayList<>();
   for(String k:new String[]{"createSurface","updateDataModel","updateComponents",
       "deleteSurface","callRendererFunction","agentFunctionResponse"})
    if(msg.containsKey(k))kinds.add(k);
   if(kinds.isEmpty()){err("E_ENVELOPE 0");return false;}
   boolean ok=true;
   for(String kind:kinds)ok=applyOne(kind,msg)&ok;
   return ok;
  }
  boolean applyOne(String kind,Map<String,Object> msg){
   Map<String,Object> body=Json.obj(msg.get(kind));
   if(body==null){err(kind+" E_BODY");return false;}
   switch(kind){
    case "createSurface":return create(body);
    case "updateComponents":return updateComponents(body);
    case "updateDataModel":return updateData(body);
    case "deleteSurface":{
     String id=Json.str(body.get("surfaceId"));
     if(created&&id!=null&&id.equals(surfaceId)){
      created=false;surfaceId=null;comps.clear();order.clear();data.clear();
     }
     return true; // unknown id is a no-op per spec
    }
    default:
     err(kind+" E_UNSUPPORTED");
     return false;
   }
  }

  boolean create(Map<String,Object> body){
   String id=Json.str(body.get("surfaceId"));
   if(id==null||id.isEmpty()){err("E_SURFACE_ID");return false;}
   if(created&&id.equals(surfaceId)){
    err("E_SURFACE_EXISTS");
    return false;
   }
   created=true;surfaceId=id;comps.clear();order.clear();data.clear();
   Map<String,Object> dm=Json.obj(body.get("dataModel"));
   if(dm!=null)data.putAll(dm); // data first, then components bind against it
   List<Object> list=Json.arr(body.get("components"));
   if(list!=null)putComponents(list);
   return true;
  }

  boolean updateComponents(Map<String,Object> body){
   if(!created){err("E_NO_SURFACE");return false;}
   String id=Json.str(body.get("surfaceId"));
   if(id!=null&&!id.equals(surfaceId)){err("E_SURFACE_MISMATCH");return false;}
   List<Object> list=Json.arr(body.get("components"));
   if(list==null){err("E_NO_COMPONENTS");return false;}
   putComponents(list);
   return true;
  }

  boolean updateData(Map<String,Object> body){
   if(!created){err("E_NO_SURFACE");return false;}
   String id=Json.str(body.get("surfaceId"));
   if(id!=null&&!id.equals(surfaceId)){err("E_SURFACE_MISMATCH");return false;}
   if(!body.containsKey("value")){err("E_NO_VALUE");return false;}
   String path=Json.str(body.get("path"));
   String top=path==null?"":path.split("/").length>1?path.split("/")[1]:"";
   if(data.size()>=64&&!top.isEmpty()&&!data.containsKey(top)){
    err("E_DATA_LIMIT");return false; // patch follow-ups cannot grow data forever
   }
   Json.pointerSet(data,path,body.get("value"));
   return true;
  }

  // Recovery: models often nest child components inside children/child/
  // dataModel instead of the flat adjacency list. Collect every object
  // carrying id+component, wherever it sits, and rewrite nested refs to
  // id strings. No content is invented; structure is normalised.
  void flattenInto(Object o,ArrayList<Map<String,Object>> out){
   Map<String,Object> c=Json.obj(o);
   if(c==null){
    List<Object> l=Json.arr(o);
    if(l!=null)for(Object e:l)flattenInto(e,out);
    return;
   }
   // Tolerate "kind" as the component-type key (observed from API models).
   if(!(c.get("component") instanceof String)&&c.get("kind") instanceof String)
    c.put("component",c.get("kind"));
   if(c.get("id") instanceof String&&!(c.get("component") instanceof String)){
    // infer the container/leaf kind from the props the model did emit
    if(c.get("children") instanceof List)c.put("component","Column");
    else if(c.get("text")!=null)c.put("component","Text");
    else if(c.get("label")!=null&&c.get("value")!=null)c.put("component","Stat");
    else if(c.get("label")!=null){c.put("component","Text");c.put("text",c.get("label"));}
   }
   if(c.get("id") instanceof String&&c.get("component") instanceof String){
    // lift props the model hid in a nested dataModel object
    Map<String,Object> dm=Json.obj(c.get("dataModel"));
    if(dm!=null)for(String k:new String[]{"text","label","value","title","subtitle","icon","url"})
     if(c.get(k)==null&&dm.get(k)!=null)c.put(k,dm.get(k));
    if("Text".equals(c.get("component"))&&c.get("text")==null&&c.get("title")!=null)
     c.put("text",c.get("title"));
    if("Stat".equals(c.get("component"))&&c.get("label")==null&&c.get("title")!=null)
     c.put("label",c.get("title"));
    out.add(c);
   }
   for(Object v:new ArrayList<>(c.values()))flattenInto(v,out);
  }
  void putComponents(List<Object> list){
   ArrayList<Map<String,Object>> flat=new ArrayList<>();
   for(Object o:list)flattenInto(o,flat);
   // rewrite nested child objects to id references
   Set<String> flatIds=new HashSet<>();
   for(Map<String,Object> c:flat)flatIds.add(Json.str(c.get("id")));
   ArrayList<Map<String,Object>> extra=new ArrayList<>();
   for(Map<String,Object> c:flat){
    List<Object> children=Json.arr(c.get("children"));
    if(children==null)continue;
    ArrayList<Object> ids=new ArrayList<>();
    int n=0;
    for(Object o:children){
     if(o instanceof String&&!flatIds.contains(o)&&!((String)o).isEmpty()){
      String nid=Json.str(c.get("id"))+"_t"+(n++);
      Map<String,Object> t=new LinkedHashMap<>();
      t.put("id",nid);t.put("component","Text");t.put("text",o);
      extra.add(t);flatIds.add(nid);ids.add(nid);
     }else ids.add(o);
    }
    c.put("children",ids);
   }
   flat.addAll(extra);
   for(Map<String,Object> c:flat){
    List<Object> children=Json.arr(c.get("children"));
    if(children!=null){
     ArrayList<Object> ids=new ArrayList<>();
     for(Object o:children){
      Map<String,Object> kid=Json.obj(o);
      if(kid!=null&&kid.get("id") instanceof String)ids.add(kid.get("id"));
      else ids.add(o);
     }
     c.put("children",ids);
    }
    Map<String,Object> dm=Json.obj(c.get("dataModel"));
    if(dm!=null){
     List<Object> dk=Json.arr(dm.get("children"));
     if(dk!=null&&c.get("children")==null){
      ArrayList<Object> ids=new ArrayList<>();
      for(Object o:dk){
       Map<String,Object> kid=Json.obj(o);
       if(kid!=null&&kid.get("id") instanceof String)ids.add(kid.get("id"));
       else if(o instanceof String)ids.add(o);
      }
      if(!ids.isEmpty())c.put("children",ids);
     }
     Object dchild=dm.get("child");
     if(c.get("child")==null){
      if(dchild instanceof String)c.put("child",dchild);
      else{
       List<Object> dl=Json.arr(dchild);
       if(dl!=null&&!dl.isEmpty()){
        ArrayList<Object> ids=new ArrayList<>();
        for(Object o:dl){
         Map<String,Object> kid=Json.obj(o);
         if(kid!=null&&kid.get("id") instanceof String)ids.add(kid.get("id"));
        }
        if(!ids.isEmpty())c.put("children",ids);
       }
      }
     }
     c.remove("dataModel");
    }
   }
   for(Map<String,Object> c:flat){
    String id=Json.str(c.get("id")),type=Json.str(c.get("component"));
    if(id==null||id.isEmpty()||type==null){
     err("E_COMPONENT_ID");
     continue;
    }
    if(type.equals("Surface")){err("E_SURFACE_IMMUTABLE");continue;}
    Map<String,Object> norm=normalise(new LinkedHashMap<>(c));
    if(!comps.containsKey(id)){
     if(comps.size()>=MAXCOMP){err("E_COMPONENT_LIMIT");continue;}
     order.add(id);
    }
    comps.put(id,norm);
   }
  }

  // Tolerate imperfect model output without inventing content: legacy
  // {"path":...} bindings become {"@path":...}, a lone child string becomes
  // a children list, unknown enum values fall back to the catalog default,
  // unknown component types become Text carrying their own text/label prop.
  Map<String,Object> normalise(Map<String,Object> c){
   String type=Json.str(c.get("component"));
   if(type!=null&&!CATALOG_TYPES.contains(type))
    for(String t:CATALOG_TYPES)if(t.equalsIgnoreCase(type)){type=t;c.put("component",t);break;}
   if("Text".equals(type)&&c.get("text")==null&&c.get("label")!=null)c.put("text",c.get("label"));
   if("Stat".equals(type)&&c.get("value")==null&&c.get("text")!=null)c.put("value",c.get("text"));
   if("Progress".equals(type)&&c.get("value")==null&&c.get("text")!=null)c.put("value",c.get("text"));
   for(Map.Entry<String,Object> e:new ArrayList<>(c.entrySet())){
    Map<String,Object> v=Json.obj(e.getValue());
    if(v!=null&&v.containsKey("path")&&!v.containsKey("@path")){
     Map<String,Object> b=new LinkedHashMap<>();
     b.put("@path",v.get("path"));
     c.put(e.getKey(),b);
    }
   }
   Object ch=c.get("children");
   if(ch instanceof String)c.put("children",new ArrayList<>(Arrays.asList(ch)));
   String variant=Json.str(c.get("variant"));
   if(variant!=null){
    Set<String> ok=new HashSet<>(Arrays.asList(
     "h1","h2","h3","h4","h5","h6","body","caption","primary","default","borderless"));
    if(!ok.contains(variant))c.put("variant","body");
   }
   if(!CATALOG_TYPES.contains(type)){
    err("E_CATALOG "+type);
    String text=Json.str(c.get("text"));
    if(text==null)text=Json.str(c.get("label"));
    String keepId=Json.str(c.get("id"));
    c.clear();
    c.put("id",keepId);
    c.put("component","Text");
    c.put("text",text==null?type:text);
   }
   return c;
  }

  // Child ids referenced by a component (adjacency list edges).
  static List<String> childIds(Map<String,Object> c){
   ArrayList<String> out=new ArrayList<>();
   List<Object> children=Json.arr(c.get("children"));
   if(children!=null)for(Object o:children){
    if(out.size()>=128)break; // hostile/huge adjacency lists stay bounded
    if(o instanceof String)out.add((String)o);
    else{
     Map<String,Object> t=Json.obj(o);
     if(t!=null&&t.get("componentId") instanceof String)
      out.add((String)t.get("componentId"));
    }
   }
   if(c.get("child") instanceof String)out.add((String)c.get("child"));
   List<Object> tabs=Json.arr(c.get("tabs"));
   if(tabs!=null)for(Object o:tabs){
    Map<String,Object> t=Json.obj(o);
    if(t!=null&&t.get("child") instanceof String)out.add((String)t.get("child"));
   }
   return out;
  }

  Set<String> reachable(){
   HashSet<String> seen=new HashSet<>();
   ArrayDeque<String> stack=new ArrayDeque<>();
   if(comps.containsKey("root"))stack.push("root");
   while(!stack.isEmpty()){
    String id=stack.pop();
    if(!seen.add(id))continue;
    Map<String,Object> c=comps.get(id);
    if(c!=null)for(String k:childIds(c))if(comps.containsKey(k))stack.push(k);
   }
   return seen;
  }

  // Valid means renderable content, not just structure: an empty root or
  // empty Text shells must fail so generation retries instead of showing
  // a blank screen as success.
  boolean valid(){
   if(!created||comps.isEmpty()||!comps.containsKey("root"))return false;
   for(String id:reachable()){
    Map<String,Object> c=comps.get(id);
    if(c==null)continue;
    String type=Json.str(c.get("component"));
    if("Body".equals(type)||"Body3D".equals(type)||"Jelly".equals(type)||"Bots".equals(type)||"Steps".equals(type)||"Map".equals(type)||"Image".equals(type))return true;
    if("Scene".equals(type)&&Scene.parse(c,this)!=null)return true;
    if("Chart".equals(type)&&resolveNumbers(c.get("values")).length>=2)return true;
    if("Table".equals(type)&&resolveString(c.get("rows")).contains("|"))return true;
    for(String k:new String[]{"text","label","value","title","description"})
     if(!resolveString(c.get(k)).trim().isEmpty())return true;
   }
   return false;
  }
  // Visual workspace, not a text card: a screen counts as visual
  // when it carries a drawn component, an interactive grid, or a
  // pair of stats. Text-only screens trigger one regeneration.
  boolean visual(){
   int buttons=0,stats=0;
   for(String id:reachable()){
    Map<String,Object> c=comps.get(id);if(c==null)continue;
    String t=Json.str(c.get("component"));
    if("Chart".equals(t)&&resolveNumbers(c.get("values")).length>=2)return true;
    if("Table".equals(t)&&resolveString(c.get("rows")).contains("|"))return true;
    if("Map".equals(t)||"Image".equals(t)||"Body".equals(t)||"Body3D".equals(t)
     ||"Bots".equals(t)||"Jelly".equals(t)||"Steps".equals(t)||"Scene".equals(t)
     ||"Progress".equals(t)||"Slider".equals(t)||"CheckBox".equals(t)
     ||"Tabs".equals(t))return true;
    if("Button".equals(t))buttons++;
    if("Stat".equals(t))stats++;
   }
   return buttons>=3||stats>=2;
  }
  // Numbers the model wrote literally that appear nowhere in the allowed
  // text (intent + real tool facts + bound data). Stat values are always
  // checked; prose numbers only when they carry a unit/decimal/percent or
  // are >=13, so ordinary counting words are not flagged. Bound (@path)
  // values are real data and never flagged.
  static final java.util.regex.Pattern NUM=
   java.util.regex.Pattern.compile("[0-9][0-9,]*(?:\\.[0-9]+)?%?");
  static String normNum(String n){
   n=n.replace(",","").replace("%","");
   if(n.contains("."))n=n.replaceAll("0+$","").replaceAll("\\.$","");
   return n;
  }
  // Comma forms of the same value must compare equal (observed Solar):
  // thousands grouping "186,200" == 186200, decimal comma "21,5" == 21.5,
  // and a comma-joined series in the facts ("70100,70500,71200") grounds
  // each of its members. A 3-digit group after the comma is thousands
  // grouping, never a decimal comma, so invented values stay flagged.
  static boolean thousands(String n){
   return n.replace("%","").matches("[0-9]{1,3}(,[0-9]{3})+(\\.[0-9]+)?");
  }
  static boolean decimalComma(String n){
   return n.replace("%","").matches("[0-9]+,[0-9]{1,2}");
  }
  static Set<String> numForms(String n){
   Set<String> out=new HashSet<>();
   out.add(normNum(n));
   if(decimalComma(n))out.add(normNum(n.replace(",",".")));
   return out;
  }
  static boolean groundedNum(String n,Set<String> ok){
   for(String f:numForms(n))if(ok.contains(f))return true;
   // Series written as one comma run: grounded when every member is.
   String bare=n.replace("%","");
   if(bare.contains(",")&&!thousands(n)&&!decimalComma(n)){
    for(String part:bare.split(",")){
     if(part.isEmpty())continue;
     boolean g=false;
     for(String f:numForms(part))if(ok.contains(f))g=true;
     if(!g)return false;
    }
    return true;
   }
   return false;
  }
  static boolean strongNum(String type,String k,String n){
   boolean strong="Stat".equals(type)&&k.equals("value")
    ||n.contains(",")||n.contains(".")||n.endsWith("%");
   if(!strong){
    try{strong=Long.parseLong(normNum(n))>=13;}catch(Exception ignored){}
   }
   return strong;
  }
  static Set<String> allowedNumbers(String allowed){
   Set<String> out=new HashSet<>();
   if(allowed==null)return out;
   java.util.regex.Matcher m=NUM.matcher(allowed);
   while(m.find()){
    String n=m.group();
    out.addAll(numForms(n));
    String bare=n.replace("%","");
    if(bare.contains(",")&&!thousands(n)&&!decimalComma(n))
     for(String part:bare.split(","))if(!part.isEmpty())out.addAll(numForms(part));
   }
   return out;
  }
  ArrayList<String> inventedNumbers(String allowed){
   Set<String> ok=allowedNumbers(allowed);
   ArrayList<String> bad=new ArrayList<>();
   for(Map<String,Object> c:comps.values()){
    String type=Json.str(c.get("component"));
    for(String k:new String[]{"text","label","value","title","description"}){
     Object v=c.get(k);
     // A Stat value written as a JSON number is still a literal claim;
     // it must not slip past the check just for not being a string.
     if(v instanceof Number&&"Stat".equals(type)&&k.equals("value")){
      String n=Json.str(v);
      if(n!=null&&!groundedNum(n,ok)&&!bad.contains(n))bad.add(n);
      continue;
     }
     if(!(v instanceof String))continue;
     java.util.regex.Matcher m=NUM.matcher((String)v);
     while(m.find()){
      String n=m.group();
      if(strongNum(type,k,n)&&!groundedNum(n,ok)&&!bad.contains(n))bad.add(n);
     }
    }
   }
   return bad;
  }
  // Last resort after a retry: replace invented numbers with the unknown
  // marker instead of showing a fabricated value.
  void scrubNumbers(String allowed){
   Set<String> ok=allowedNumbers(allowed);
   for(Map<String,Object> c:comps.values()){
    String type=Json.str(c.get("component"));
    for(String k:new String[]{"text","label","value","title","description"}){
     Object v=c.get(k);
     if(v instanceof Number&&"Stat".equals(type)&&k.equals("value")){
      String n=Json.str(v);
      if(n!=null&&!groundedNum(n,ok))c.put(k,"—");
      continue;
     }
     if(!(v instanceof String))continue;
     java.util.regex.Matcher m=NUM.matcher((String)v);
     StringBuffer sb=new StringBuffer();
     while(m.find()){
      String n=m.group();
      m.appendReplacement(sb,java.util.regex.Matcher.quoteReplacement(
       strongNum(type,k,n)&&!groundedNum(n,ok)?"—":n));
     }
     m.appendTail(sb);
     c.put(k,sb.toString());
    }
   }
  }

  // Recovery: synthesise a root when missing and reattach orphan components
  // under root in their original order, so one model mistake does not drop
  // content. Returns true when the surface is renderable afterwards.
  boolean repair(){
   if(!created||comps.isEmpty())return false;
   for(Map<String,Object> c:comps.values()){
    List<Object> children=Json.arr(c.get("children"));
    if(children!=null){
     ArrayList<Object> keep=new ArrayList<>();
     for(Object o:children)
      if(o instanceof String&&comps.containsKey(o)&&!keep.contains(o))keep.add(o);
      else if(!(o instanceof String))keep.add(o);
     if(keep.size()!=children.size())errors.add("orphan-ref");
     c.put("children",keep);
    }
    Object child=c.get("child");
    if(child instanceof String&&!comps.containsKey(child))c.remove("child");
   }
   if(!comps.containsKey("root")){
    Map<String,Object> root=new LinkedHashMap<>();
    root.put("id","root");root.put("component","Column");
    root.put("children",new ArrayList<>(order));
    comps.put("root",root);order.add(0,"root");
    err("root-synth");
    return true;
   }
   Set<String> seen=reachable();
   ArrayList<String> orphans=new ArrayList<>();
   for(String id:order)if(!seen.contains(id))orphans.add(id);
   if(!orphans.isEmpty()){
    Map<String,Object> root=comps.get("root");
    List<Object> children=Json.arr(root.get("children"));
    if(children==null){
     // Wrap a non-container root in a Column that keeps it first.
     Map<String,Object> old=new LinkedHashMap<>(root);
     String wrapId="root_content";int wn=2;
     while(comps.containsKey(wrapId))wrapId="root_content"+(wn++);
     old.put("id",wrapId);
     comps.put(wrapId,old);
     root.clear();root.put("id","root");root.put("component","Column");
     children=new ArrayList<>();children.add(wrapId);
     root.put("children",children);
     order.add(1,wrapId);
    }
    for(String id:orphans)if(!children.contains(id))children.add(id);
    err("orphan "+orphans.size()+" reattached");
   }
   return valid();
  }

  // Empty-state quality gate: a component with nothing to show (blank
  // Button pill, valueless Stat, dataless Chart/Table/Map/Image, empty
  // Text/Steps/Bots/Card) is removed from its parent instead of being
  // drawn as a hollow shell. The model states missing data in a Text
  // sentence with a labelled Button; shells never reach the screen.
  boolean emptyComp(Map<String,Object> c){
   String type=Json.str(c.get("component"));
   if(type==null)return true;
   switch(type){
    case "Button":return buttonText(c).isEmpty();
    case "Text":return resolveString(c.get("text")).trim().isEmpty();
    case "Stat":return resolveString(c.get("value")).trim().isEmpty();
    case "Chart":return resolveNumbers(c.get("values")).length<2;
    case "Table":return !resolveString(c.get("rows")).contains("|");
    case "Steps":case "Bots":
     return resolveString(c.get("items")).trim().isEmpty();
    case "Map":return resolveString(c.get("lat")).trim().isEmpty()
      ||resolveString(c.get("lng")).trim().isEmpty();
    case "Image":return !resolveString(c.get("url")).startsWith("https://");
    case "Scene":return Scene.parse(c,this)==null;
    case "Card":{
     String child=Json.str(c.get("child"));
     Map<String,Object> kid=child==null?null:comps.get(child);
     return kid==null||emptyComp(kid);
    }
    default:return false;
   }
  }
  int pruneEmpty(){
   int removed=0;
   for(Map<String,Object> c:comps.values()){
    List<Object> children=Json.arr(c.get("children"));
    if(children!=null){
     ArrayList<Object> keep=new ArrayList<>();
     for(Object o:children){
      Map<String,Object> kid=o instanceof String?comps.get(o):null;
      if(kid!=null&&emptyComp(kid)){removed++;continue;}
      keep.add(o);
     }
     c.put("children",keep);
    }
    String child=Json.str(c.get("child"));
    Map<String,Object> kid=child==null?null:comps.get(child);
    if(kid!=null&&emptyComp(kid)&&!"Button".equals(Json.str(c.get("component")))){
     c.remove("child");removed++;
    }
   }
   if(removed>0)err("pruned-empty "+removed);
   return removed;
  }

  // Dynamic value resolution: literal, {"@path": pointer} binding.
  // {"@call":...} function calls are outside the watch catalog subset.
  Object resolve(Object v){
   Map<String,Object> m=Json.obj(v);
   if(m!=null){
    if(m.containsKey("@path"))return Json.pointerGet(data,Json.str(m.get("@path")));
    if(m.containsKey("@call"))return null; // per-frame path: never log here
   }
   return v;
  }
  String resolveString(Object v){
   Object r=resolve(v);
   return r==null?"":humanText(r,0);
  }
  // Structured prop values are never drawn as raw JSON. A list becomes
  // lines (nested lists pipe cells, matching Table/Steps string form);
  // a map contributes only its human text fields, if any.
  static String humanText(Object r,int depth){
   if(r==null||depth>4)return "";
   if(r instanceof String)return cleanProse((String)r);
   if(r instanceof Number||r instanceof Boolean)return Json.str(r);
   if(r instanceof List){
    StringBuilder b=new StringBuilder();
    for(Object o:(List<?>)r){
     String t=o instanceof List?joinCells((List<?>)o,depth+1):humanText(o,depth+1);
     if(t.trim().isEmpty())continue;
     if(b.length()>0)b.append('\n');
     b.append(t.trim());
     if(b.length()>600)break;
    }
    return b.toString();
   }
   Map<String,Object> m=Json.obj(r);
   if(m!=null){
    for(String k:new String[]{"text","content","label","title","value",
        "message","name","description","state"}){
     Object v=m.get(k);
     if(v instanceof String||v instanceof Number||v instanceof Boolean){
      String t=humanText(v,depth+1);
      if(!t.trim().isEmpty())return t;
     }
    }
   }
   return "";
  }
  static String joinCells(List<?> row,int depth){
   StringBuilder b=new StringBuilder();
   for(Object o:row){
    if(b.length()>0)b.append(" | ");
    b.append(humanText(o,depth+1).trim());
   }
   return b.toString();
  }
  // Remove embedded JSON objects from a display string, collecting any
  // A2UI envelopes/components found inside it for the surface itself.
  // Returns the remaining prose. Only quoted-key JSON is touched, so
  // ordinary braces in text survive.
  String sanitizeRaw(){
   ArrayList<Map<String,Object>> found=new ArrayList<>();
   StringBuilder said=new StringBuilder();
   for(Map<String,Object> c:new ArrayList<>(comps.values())){
    for(String k:new String[]{"text","label","value","title","description","items","rows"}){
     Object v=c.get(k);
     if(!(v instanceof String))continue;
     String t=(String)v;
     if(!t.contains("```")&&!(t.contains("{")&&t.contains("\"")))continue;
     Split sp=split(t);
     if(sp.msgs.isEmpty()&&sp.prose.equals(cleanProse(t)))continue;
     found.addAll(sp.msgs);
     c.put(k,sp.prose);
     if(!sp.prose.isEmpty()&&("text".equals(k)||"label".equals(k))){
      if(said.length()>0)said.append(' ');
      said.append(sp.prose);
     }
    }
   }
   for(Map<String,Object> m:found){
    Map<String,Object> create=Json.obj(m.get("createSurface"));
    if(create!=null&&created){
     Map<String,Object> dm=Json.obj(create.get("dataModel"));
     if(dm!=null)data.putAll(dm);
     List<Object> list=Json.arr(create.get("components"));
     if(list!=null)putComponents(list);
    }else apply(m);
   }
   if(said.length()>0)prose=(prose.isEmpty()?"":prose+" ")+said;
   return prose;
  }
  double resolveNumber(Object v,double fallback){
   Object r=resolve(v);
   if(r instanceof Number){
    double d=((Number)r).doubleValue();
    return Double.isFinite(d)?d:fallback;
   }
   if(r instanceof String){
    try{
     double d=Double.parseDouble(((String)r).replace(",","").replace("%",""));
     if(Double.isFinite(d))return d;
    }catch(Exception ignored){}
   }
   return fallback;
  }
  boolean resolveBool(Object v){
   Object r=resolve(v);
   if(r instanceof Boolean)return (Boolean)r;
   if(r instanceof String)return r.equals("true");
   if(r instanceof Number)return ((Number)r).doubleValue()!=0;
   return false;
  }
  float[] resolveNumbers(Object v){
   Object r=resolve(v);
   ArrayList<Float> out=new ArrayList<>();
   if(r instanceof List){
    for(Object o:(List<?>)r){
     if(o instanceof Number){
      float fv=((Number)o).floatValue();
      if(Float.isFinite(fv))out.add(fv);
     }else if(o instanceof String){
      try{
       float fv=Float.parseFloat(((String)o).replace(",",""));
       if(Float.isFinite(fv))out.add(fv);
      }catch(Exception ignored){}
     }
     if(out.size()>=40)break;
    }
   }else if(r instanceof String){
    for(String part:((String)r).split("[, ]+")){
     if(part.isEmpty())continue;
     try{
      float fv=Float.parseFloat(part.replace(",",""));
      if(Float.isFinite(fv))out.add(fv);
     }catch(Exception ignored){}
     if(out.size()>=40)break;
    }
   }
   float[] a=new float[out.size()];
   for(int i=0;i<a.length;i++)a[i]=out.get(i);
   return a;
  }
  // Bound data path of a prop, or null when the prop is a literal.
  static String boundPath(Object v){
   Map<String,Object> m=Json.obj(v);
   if(m!=null&&m.get("@path") instanceof String)return (String)m.get("@path");
   return null;
  }
  // Button label: child Text component per catalog, but models also emit
  // label/text/title directly or a literal child string. Accept all;
  // empty means the renderer must skip the button, never draw a blank pill.
  String buttonText(Map<String,Object> c){
   String child=Json.str(c.get("child"));
   Map<String,Object> label=child==null?null:comps.get(child);
   if(label!=null){
    String t=resolveString(label.get("text"));
    if(!t.trim().isEmpty())return t.trim();
   }
   for(String k:new String[]{"label","text","title","value"}){
    String t=resolveString(c.get(k));
    if(!t.trim().isEmpty())return t.trim();
   }
   if(child!=null&&label==null&&child.length()>1&&!child.matches("[A-Za-z0-9_\\-]+"))
    return child.trim();
   return "";
  }
  // Button action -> intent text for the agent (renderer_to_agent action).
  String actionIntent(Map<String,Object> c){
   Map<String,Object> action=Json.obj(c.get("action"));
   if(action!=null){
    Map<String,Object> event=Json.obj(action.get("event"));
    if(event!=null){
     String user=resolveString(event.get("userMessage"));
     if(!user.isEmpty())return user;
     String name=resolveString(event.get("name"));
     Map<String,Object> ctx=Json.obj(event.get("context"));
     if(ctx!=null&&!ctx.isEmpty()){
      StringBuilder b=new StringBuilder(name);
      for(Object v:ctx.values())b.append(' ').append(resolveString(v));
      return b.toString().trim();
     }
     if(!name.isEmpty())return name;
    }
   }
   return buttonText(c);
  }
 }

 // Split raw model output into A2UI envelopes and the prose around
 // them. Models (observed: Solar) often emit a sentence plus JSON, a
 // code fence, or the envelope stringified inside another object;
 // the JSON is rendered, the prose goes to the speech bubble, and
 // neither is ever drawn raw. Generic: no domain or phrase rules.
 static final class Split{
  final ArrayList<Map<String,Object>> msgs=new ArrayList<>();
  String prose="";
 }
 static ArrayList<Map<String,Object>> extract(String out){return split(out).msgs;}
 static String prose(String out){return split(out).prose;}
 // Strip code fences / markdown wrappers from prose; JSON spans are
 // removed by split() before this is used for display text.
 static String cleanProse(String t){
  if(t==null)return "";
  String r=t.replaceAll("(?m)^\\s*```[A-Za-z0-9_-]*\\s*$","")
   .replace("```","").trim();
  return r;
 }
 static Split split(String out){
  Split sp=new Split();
  if(out==null)return sp;
  StringBuilder prose=new StringBuilder();
  int i=0,attempts=0;
  // Bounded work: without a cap, deeply nested / brace-filled output makes
  // extract retry repair() at every '{' (quadratic hang on the UI path).
  while(i<out.length()&&attempts++<64){
   int st=out.indexOf('{',i);
   if(st<0){prose.append(out.substring(i));break;}
   Object v=null;int end=-1;
   try{
    Json.P p=new Json.P(out,st);v=p.value();end=p.i;
   }catch(Exception e){
    // Streaming/truncated tail: try a repaired parse of the remainder.
    if(out.length()-st>8192){prose.append(out,i,st+1);i=st+1;continue;}
    try{v=Json.parse(Json.repair(out.substring(st)));end=out.length();}
    catch(Exception ignored){prose.append(out,i,st+1);i=st+1;continue;}
   }
   Map<String,Object> m=Json.obj(v);
   boolean consumed=false;
   if(m!=null){
    if(m.containsKey("createSurface")||m.containsKey("updateComponents")
       ||m.containsKey("updateDataModel")||m.containsKey("deleteSurface")){
     sp.msgs.add(m);consumed=true;
    }else if(m.containsKey("components")){
     Map<String,Object> wrap=new LinkedHashMap<>();
     Map<String,Object> body=new LinkedHashMap<>();
     body.put("surfaceId","main");body.put("components",m.get("components"));
     wrap.put("version","1.0");wrap.put("updateComponents",body);
     sp.msgs.add(wrap);consumed=true;
    }else if(m.containsKey("component")&&m.containsKey("id")){
     Map<String,Object> wrap=new LinkedHashMap<>();
     Map<String,Object> body=new LinkedHashMap<>();
     body.put("surfaceId","main");
     body.put("components",new ArrayList<>(Arrays.asList(m)));
     wrap.put("version","1.0");wrap.put("updateComponents",body);
     sp.msgs.add(wrap);consumed=true;
    }else{
     // Envelope stringified inside a wrapper object (content/text/
     // message/...): unwrap one level generically.
     ArrayList<Map<String,Object>> inner=new ArrayList<>();
     unwrapStrings(m,inner,0);
     if(!inner.isEmpty()){sp.msgs.addAll(inner);consumed=true;}
    }
   }
   if(consumed){
    prose.append(out,i,st);
    i=Math.max(end,st+1);
   }else{
    // Parsed JSON that is not A2UI (tool object, data dump): never
    // prose, never drawn. Drop the whole span.
    prose.append(out,i,st);
    i=Math.max(end,st+1);
   }
  }
  sp.prose=cleanProse(prose.toString())
   .replaceAll("[ \\t]+"," ").replaceAll("\\n{3,}","\\n\\n").trim();
  if(sp.prose.length()>240)sp.prose=sp.prose.substring(0,240).trim();
  return sp;
 }
 static void unwrapStrings(Object v,ArrayList<Map<String,Object>> out,int depth){
  if(depth>3||out.size()>=8)return;
  if(v instanceof String){
   String t=(String)v;
   if(t.contains("{")&&(t.contains("createSurface")||t.contains("updateComponents")
      ||t.contains("\"components\"")))
    out.addAll(split(t).msgs);
   return;
  }
  Map<String,Object> m=Json.obj(v);
  if(m!=null){for(Object x:m.values())unwrapStrings(x,out,depth+1);return;}
  List<Object> l=Json.arr(v);
  if(l!=null)for(Object x:l)unwrapStrings(x,out,depth+1);
 }

 // Flat tool data (fetch.url) -> nested data model ({fetch:{url:...}}).
 // A comma series becomes a number array so Chart can bind to it.
 static LinkedHashMap<String,Object> dataModel(Map<String,String> flat){
  LinkedHashMap<String,Object> root=new LinkedHashMap<>();
  for(Map.Entry<String,String> e:flat.entrySet()){
   Object value=e.getValue();
   if(e.getKey().endsWith(".series")){
    ArrayList<Object> nums=new ArrayList<>();
    for(String part:e.getValue().split(",")){
     try{nums.add(Double.parseDouble(part.trim()));}catch(Exception ignored){}
    }
    value=nums;
   }
   Json.pointerSet(root,"/"+e.getKey().replace('.','/'),value);
  }
  return root;
 }
 static ArrayList<String> paths(Map<String,Object> model,String prefix){
  ArrayList<String> out=new ArrayList<>();
  for(Map.Entry<String,Object> e:model.entrySet()){
   String p=prefix+"/"+e.getKey();
   Map<String,Object> child=Json.obj(e.getValue());
   if(child!=null)out.addAll(paths(child,p));else out.add(p);
  }
  return out;
 }

}
