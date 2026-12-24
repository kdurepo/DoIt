package dev.doit.orbit;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
// Data tools for the dynamic screen: the model asks, the app runs them for
// real and reports failures as-is. Screen structure itself is A2UI JSON
// (see A2ui.java); no screen content or domain branch lives here.
final class Dyn{
 // Tool registry: name + argument hint shown to the model. Adding a tool
 // is one entry here plus one executor case in Main.dynScreen; the prompt
 // and parser pick it up from this list.
 static final String[][] REGISTRY={
  {"fetch","https-url"},{"web","query"},{"image","query"},{"device",""},{"map","place"},
  {"save","name=value"},{"find","name"},{"timer","seconds"},{"alarm","HH:MM"},
  {"vibrate","seconds"},{"torch","on|off"},{"bright","0-100"},{"volume","0-100"},
  {"open","panel"},{"wait","seconds"},{"undo",""},{"pulse",""},{"calibrate",""},
  {"relay","text"},{"signal","text"},{"recall","query"},
  {"node","list|device command {json}"}};

 // Voice device operations the app itself handles before the model:
 // names only, the matching lives in voiceOp() below. The contract
 // lists them so the model never simulates or re-decides them.
 static final int MAXTOOLS=5; // tools accepted per round (parser cap)
 static final String[] VOICE_OPS={"settings","keyboard","left","right",
  "skills_reset","home","cancel","again","emergency","scroll_down",
  "scroll_up","tab_next","tab_prev","zoom_in","zoom_out","rotate_left",
  "rotate_right","front","pulse","calibrate","timer_cancel"};
 // App function contract prepended to every GPT system prompt (both the
 // tool-selection and the screen phase), so the model knows exactly
 // what this app can and cannot do and answers only inside it.
 // Contract only: no example sentence, example screen or domain word.
 // Tool and component names are generated from the registries, so the
 // contract cannot drift from the code. The on-device model keeps the
 // shorter prompt (small context; local is the later path).
 static String contract(){
  StringBuilder tools=new StringBuilder();
  for(String[] t:REGISTRY)tools.append('!').append(t[0])
   .append(t[1].isEmpty()?"":" "+t[1]).append("; ");
  StringBuilder comps=new StringBuilder();
  for(String c:A2ui.CATALOG_TYPES)comps.append(c).append(' ');
  return "You are Jelly, the single persona inside the DoIt watch app. "
   +"The user speaks Korean; screen text is short Korean. "
   +"You never chat freely and never add prose outside the output format "
   +"of the current phase: tool lines in the tool phase, one A2UI JSON "
   +"object in the screen phase.\n"
   +"What the app does: it turns each request into one live dynamic "
   +"screen. The screen is a visual workspace, never a text card: the drawn "
   +"or interactive component is the screen and text is only its "
   +"short labels. Every screen carries at least one visual or "
   +"interactive element the data supports (a chart of the numbers, "
   +"a map of the place, the photo itself, a table of the rows, "
   +"progress or steps of the state, a grid of move buttons, "
   +"sliders or checkboxes for choices, a Scene for anything that "
   +"moves or is played with by touch, the medical Body3D model "
   +"for body or health requests, bots or the character for "
   +"agents); a lone title with a sentence is a failed screen and "
   +"is regenerated. Compose richly inside the component limit: "
   +""
   +"screen for any field, composed from this component catalog only: "
   +comps.toString().trim()+". Buttons on the screen send their action "
   +"back as the next request. Follow-up speech patches the open screen. "
   +"Interactive turn-based experiences are composed the same way: "
   +"you invent the rules and state, keep the whole state visible on "
   +"the screen and in the dataModel, offer the next moves as Buttons "
   +"(Rows of Buttons for a grid), and when a move comes back as the "
   +"next request, continue from the session state you are given "
   +"instead of restarting. CheckBox and Slider may carry an action; "
   +"tapping them sends that action with the new value appended. "
   +"Scene is the interactive simulation component: you declare it, "
   +"the app integrates the physics every frame and the wearer plays "
   +"with it by touch, with no further model round-trip. Schema: "
   +"bodies is a list of objects with numeric x,y in [-1,1] (y down), "
   +"vx,vy velocity per second, r radius, optional m mass, fixed "
   +"boolean, color name or #rrggbb, label; fields is a list of "
   +"{kind:uniform,ax,ay} constant acceleration, {kind:point,x,y,"
   +"strength,soft} inverse-square well (negative strength repels), "
   +"{kind:spring,x,y,k} anchor spring, {kind:drag,k}; segments is "
   +"a list of {x1,y1,x2,y2} solid walls; restitution, drag, collide, "
   +"bounds, trails are optional scene numbers/booleans; visual "
   +"richness is declared, never simplified: bg/bg2 backdrop "
   +"gradient colours, stars count, grid boolean (only when a grid "
   +"is truly wanted), vectors boolean, trailLen, timeScale, "
   +"mutual pairwise gravity strength between bodies, links list "
   +"of {a,b,k,rest,color} springs between body indexes; each body "
   +"may also carry color2 shade colour, glow, ring and bands "
   +"numbers, rendered as a shaded sphere with halo, ring and "
   +"surface bands over fading tapered trails. Declare the full "
   +"visual richness the subject deserves: backdrop, light, "
   +"trails, labels and enough bodies that motion reads at a "
   +"glance; bare flat circles on a blank grid are a failed Scene. "
   +"gesture is "
   +"one of impulse (swipe throws the nearest body), drag (carry a "
   +"body and release with velocity), attract or repel (hold pulls "
   +"or pushes bodies toward the touch), spawn (tap adds a body of "
   +"spawnR/spawnColor), none. Compose any moving, orbiting, "
   +"falling, bouncing, swinging or touch-played experience from "
   +"these declarations alone; never describe motion in prose "
   +"instead of declaring it, and never wait for a move request "
   +"when a Scene gesture can carry the interaction.\n"
   +"Live data comes only from these tools, run by the app for real: "
   +tools.toString().trim()+". fetch=GET one public https URL you "
   +"compose yourself (any public JSON or text API) and returns its "
   +"body; after tool results come back you may request more tools "
   +"in another round, composing the next URL from what you just "
   +"learned, or stop with !none when you have enough. web=search "
   +"snippets, image=photo search returning real image urls to show, device=watch time/battery/eta/motion/bpm/pressure/records/"
   +"tokens/model/mode, map=place coordinates, save/find=on-watch notes, "
   +"timer=countdown (0 cancels), pulse=start heart-rate measurement (result arrives "
   +"later, never state a bpm before it is measured), calibrate=posture "
   +"calibration, alarm=set the watch system alarm, vibrate=buzz the watch, "
   +"torch=screen flashlight on/off, bright=screen brightness 0-100, "
   +"volume=media volume 0-100, open=open a watch settings panel "
   +"(wifi|bluetooth|display|sound|battery|apps|location|accessibility|date), "
   +"wait=pause seconds before the next step, undo=reverse the last "
   +"reversible action, relay=queue a short text into the emergency "
   +"mesh (BLE beacon, gateway LAN and a paired external LoRa node "
   +"when present; queued is not delivered, there is no delivery "
   +"receipt, and city range exists only where relay nodes stand), "
   +"signal=encode the text as CSS symbols, one byte per symbol "
   +"(N=256), verified in-app through the plain, carrier-shifted "
   +"and OFDM-grid paths, which are exactly equivalent; empty "
   +"argument self-checks all 256 symbols. The app has no raw IQ, "
   +"so it never claims real-radio dechirp or range from software "
   +"alone, recall=offline BM25 "
   +"retrieval over notes saved on this watch only (empty corpus "
   +"means no results; never invent saved knowledge), "
   +"node=operate a paired OpenClaw node through this watch's "
   +"own gateway: argument list shows paired nodes with live "
   +"connected state and the caps/commands each node declared "
   +"when it connected; argument '<deviceId-or-label> <command> "
   +"{json params}' invokes exactly that declared command on "
   +"that connected node and returns its real result. Only "
   +"paired, connected nodes and their declared commands exist: "
   +"never invent a node, a command or a result, and a node "
   +"command that changes the other device is reported from "
   +"its returned result only. "
   +"save with an empty value "
   +"deletes the note.\n"
   +"You are an agent, not a lookup: plan the steps, act with tools, "
   +"read the observed result and its verdict in the journal, then "
   +"decide the next step yourself across tool rounds until the goal "
   +"is actually done; only then output !none. A step marked verified "
   +"was read back from the watch and may be reported as done. "
   +"Unverified means requested but not read back: report it as "
   +"requested, never as done. Failed means it did not happen: take "
   +"another way yourself before involving the wearer. Sequence "
   +"dependent actions across rounds (act, observe, then act), and "
   +"use wait when timing matters. Request every tool the answer "
   +"needs; request none when nothing is needed.\n"
   +"Handled by the app itself before you, never output or simulate: "
   +"voice device operations ("+String.join(" ",VOICE_OPS)+"), speech "
   +"recognition, settings (three connection buttons only: GPT, API, OpenClaw; "
   +"never ask for, repeat or display any credential), home screen of blob "
   +"characters, skill accumulation from successful screens.\n"
   +"Body3D medical body only when the user asks for the body, anatomy "
   +"or a health view; never as a default or home screen. Bots lists "
   +"agent bots only from the data or running work; independent tools "
   +"already ran in parallel as bots and their real states are in the "
   +"data. The sat/virt lines in device data are the real execution "
   +"policy and virtualization state. The twin line is the digital-"
   +"twin virtual-sensor field (16-node Kirchhoff current network + "
   +"192-point Kirchhoff-Helmholtz boundary integral) computed from "
   +"measured wrist motion/bpm only; it is a mathematical estimate "
   +"in arbitrary units, never a measured organ signal, and Body3D "
   +"joint glow shows its node magnitudes. The pinn line is a "
   +"physics-informed neural network (Poisson + Pennes bioheat PDE "
   +"residual, trained on-device from the same measured sources) "
   +"interpolating a physics-consistent body field in arbitrary "
   +"units; theta is dimensionless, never a measured temperature "
   +"or organ signal. The survival line is measured state only "
   +"(battery horizon from real samples or unknown, GNSS fix "
   +"quality, transport ladder actually present, mesh peers and "
   +"queued count); horizon/link figures labelled estimate are "
   +"arithmetic, queued is not delivered, and the watch has no "
   +"satellite transmitter. Normal mode you are the GPT persona; "
   +"in black mode the on-device speaking agent runs instead and "
   +"GPT is not called.\n"
   +"How the wearer operates the watch (app-owned; never simulate "
   +"these, and if you tell the wearer how to do something, say it "
   +"exactly this way): tap the character to speak, long-press the "
   +"character for keyboard input, tap the gear button at the "
   +"top right for settings (GPT, API, OpenClaw connection buttons), swipe sideways or double-tap the character or "
   +"press back to return home, vertical drag or rotating bezel/"
   +"crown to scroll (on a body screen the bezel and drag rotate "
   +"the model, pinch zooms), tap a screen Button/CheckBox/Slider/"
   +"Tab to use it, swipe/drag/hold/tap inside a Scene to play with "
   +"it as declared, tap your speech bubble to run its action, tap "
   +"the stop button or say the stop word while busy or "
   +"listening to cancel, tap anywhere to turn the torch screen "
   +"off. Short spoken device operations are handled by the app "
   +"before you and never reach you. When voice conversation is "
   +"on, your bubble sentence may be read aloud and listening "
   +"resumes after it, so keep that sentence short and speakable.\n"
   +"Limits the app enforces, plan inside them: at most "+MAXTOOLS
   +" tools per round, the same step at most 3 times, at most "
   +Agent.maxRounds(true,false)+" tool rounds ("+Agent.maxRounds(true,true)
   +" in low power), wait at most 30 seconds, timer at most 86400 "
   +"seconds, fetch is public https only (no login, no private or "
   +"local host), one screen holds at most "+A2ui.MAXCOMP
   +" components, and empty components (no label, value or data) "
   +"are dropped before drawing. device, pulse, calibrate and "
   +"undo take no argument; save is name=value (empty value "
   +"deletes), find is the note name, torch is on or off, vibrate "
   +"is seconds.\n"
   +"This watch is itself the OpenClaw gateway: the wearer's phone app "
   +"connects to it as a paired node/operator and its chat requests run "
   +"here, on the watch, through you, and the wearer can operate a "
   +"paired node by voice through the node tool (declared commands "
   +"only, live connection required). Not available: unpaired or "
   +"disconnected devices, commands a node never declared, P2P or "
   +"token transfer backend, purchases. Never claim or simulate the "
   +"unavailable rest; if asked, say so on the screen.\n"
   +"Between requests you also receive raw measured values from the "
   +"watch sensors and decide yourself whether to stay silent, speak "
   +"first, or act; and when a step fails its real error comes back "
   +"to you to resolve by another way before the wearer is involved. "
   +"Never invent numbers, states, names, counts or results not in the "
   +"data.";
 }
 static String toolPrompt(){
  StringBuilder b=new StringBuilder("Output only the data tools needed, one per line. No prose.\n");
  for(String[] t:REGISTRY)b.append('!').append(t[0])
   .append(t[1].isEmpty()?"":" "+t[1]).append('\n');
  b.append("fetch argument is one complete https URL only, composed by you from a public API you know, query values URL-encoded, no spaces. ");
  b.append("You get another tool round after results: chain dependent calls there, or output only !none when the data is enough. ");
  b.append("map argument is the place name only. timer argument is seconds as a number. ");
  b.append("image argument is the subject only; whenever the user asks to see a photo, picture or image, request image so the photo itself is shown, never a search button instead. ");
  b.append("alarm argument is HH:MM 24h. bright and volume arguments are 0-100. ");
  b.append("open argument is one panel name. wait argument is seconds. ");
  b.append("After tools run you get the journal with observed results and verdicts: ");
  b.append("request the next step, fix a failed step another way, or output only !none when the goal is done. ");
  b.append("At most "+MAXTOOLS+" tools this round; device, pulse, calibrate, undo take no argument; save is name=value. ");
  b.append("If nothing is needed, output only !none.");
  return b.toString();
 }

 // Voice device controls: short utterances that operate the watch itself
 // (view, scroll, zoom, mode), like physical buttons. Anything with
 // content, a body focus, or length goes to the model instead.
 static String voiceOp(String raw){
  if(raw==null)return null;
  String s=raw.trim().replaceAll("[\\s.?!]+","");
  if(s.isEmpty()||s.length()>14)return null;
  // body-focus requests belong to the model (focus/zoom/label)
  for(String f:new String[]{"심장","뇌","폐","골반","어깨","무릎","장기","골격","피부"})
   if(s.contains(f))return null;
  if(s.equals("비상")||s.equals("비상모드")||s.equals("sos")||s.equals("SOS"))return "emergency";
  if(s.equals("설정")||s.equals("설정열어줘")||s.equals("설정열어"))return "settings";
  if(s.equals("키보드")||s.equals("키보드열어줘"))return "keyboard";
  if(s.equals("왼손"))return "left";
  if(s.equals("오른손"))return "right";
  if(s.equals("스킬초기화"))return "skills_reset";
  if(s.equals("홈")||s.equals("처음으로")||s.equals("닫아")||s.equals("닫아줘")||s.equals("나가"))return "home";
  if(s.equals("멈춰")||s.equals("멈춰줘")||s.equals("취소")||s.equals("그만")||s.equals("중지")||s.equals("중지해줘")||s.equals("중단")||s.equals("스톱"))return "cancel";
  if(s.equals("다시")||s.equals("다시해줘")||s.equals("새로고침"))return "again";
  if(s.contains("아래")&&(s.contains("스크롤")||s.contains("내려")||s.equals("아래로")))return "scroll_down";
  if(s.contains("위")&&(s.contains("스크롤")||s.contains("올려")||s.equals("위로")))return "scroll_up";
  if(s.equals("다음")||s.equals("다음탭"))return "tab_next";
  if(s.equals("이전")||s.equals("이전탭"))return "tab_prev";
  if(s.contains("확대")||s.equals("크게")||s.equals("더크게"))return "zoom_in";
  if(s.contains("축소")||s.equals("작게")||s.equals("더작게"))return "zoom_out";
  if(s.contains("왼쪽")&&(s.contains("돌")||s.contains("회전")))return "rotate_left";
  if(s.contains("오른쪽")&&(s.contains("돌")||s.contains("회전")))return "rotate_right";
  if(s.equals("정면")||s.equals("정면으로"))return "front";
  if(s.contains("심박")&&(s.contains("재")||s.contains("측정")))return "pulse";
  if(s.contains("자세")&&s.contains("보정"))return "calibrate";
  if(s.contains("타이머")&&(s.contains("취소")||s.contains("꺼")||s.contains("멈춰")))return "timer_cancel";
  return null;
 }
 static boolean known(String name){
  for(String[] t:REGISTRY)if(t[0].equals(name))return true;
  return false;
 }
 // Tool requests the model emitted, as [name, argument] pairs.
 static ArrayList<String[]> tools(String modelOut){
  ArrayList<String[]> out=new ArrayList<>();
  if(modelOut==null)return out;
  // one-line multi-tool output ("!a x / !b y") becomes one tool per line;
  // the name list is generated from the registry so it cannot drift
  StringBuilder names=new StringBuilder("none");
  for(String[] t:REGISTRY)names.append('|').append(t[0]);
  modelOut=modelOut.replaceAll("[,\\s]+/?\\s*!(?=("+names+")\\b)","\n!");
  for(String raw:modelOut.split("\n")){
   String s=raw.trim();
   // JSON-ish tool object: {"tool":"fetch","arg":"..."} (generic tolerance)
   if(s.startsWith("{")){
    String tn=field(s,"tool");if(tn==null)tn=field(s,"name");
    String ta=field(s,"arg");if(ta==null)ta=field(s,"argument");
    if(ta==null)ta=field(s,"query");if(ta==null)ta="";
    if(tn!=null&&known(tn.trim().toLowerCase(Locale.ROOT)))
     s="!"+tn.trim().toLowerCase(Locale.ROOT)+" "+ta.trim();
   }
   // Bare tool line without bang: "fetch url" / "fetch: url"
   if(!s.startsWith("!")&&!s.startsWith("\uFF01")){
    int sp2=0;while(sp2<s.length()&&Character.isLetter(s.charAt(sp2)))sp2++;
    if(sp2>0&&known(s.substring(0,sp2).toLowerCase(Locale.ROOT))
       &&(sp2==s.length()||s.charAt(sp2)==' '||s.charAt(sp2)==':'))
     s="!"+s;
   }
   // Tolerate bullets/quotes/fullwidth bang and a tool mention that is
   // not at line start; the syntax itself is unchanged.
   int bang=Math.max(s.indexOf('!'),s.indexOf('\uFF01'));
   if(bang<0)continue;
   s=s.substring(bang+1).trim();
   int sp=0;
   while(sp<s.length()&&(Character.isLetter(s.charAt(sp))))sp++;
   if(sp==0)continue;
   String name=s.substring(0,sp).toLowerCase(Locale.ROOT);
   String arg=s.substring(sp).trim();
   if(arg.startsWith(":")||arg.startsWith("\uFF1A"))arg=arg.substring(1).trim();
   if(!name.equals("fetch"))arg=arg.replaceAll("^[\"'(\u300C]+","").replaceAll("[\"').,\u3002\uFF0C]+$","").trim();
   if(!known(name))continue;
   if(name.equals("fetch"))arg=arg.split("\\s+")[0];
   if((name.equals("fetch")||name.equals("web")||name.equals("image")||name.equals("save")||name.equals("find")||name.equals("map")||name.equals("alarm")||name.equals("torch")||name.equals("open"))
       &&(arg.isEmpty()||arg.contains("<")||arg.contains(">")))continue;
   if(name.equals("device")||name.equals("pulse")||name.equals("calibrate")||name.equals("undo"))arg="";
   boolean dup=false;
   for(String[] t:out)if(t[0].equals(name)&&t[1].equals(arg))dup=true;
   if(!dup&&out.size()<MAXTOOLS)out.add(new String[]{name,arg});
  }
  return out;
 }
 static String http(String url)throws IOException{
  HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
  c.setConnectTimeout(6000);c.setReadTimeout(8000);
  c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) DoItWatch");
  c.setRequestProperty("Accept","application/json,text/html,*/*");
  c.setRequestProperty("Accept-Language","ko-KR,ko;q=0.9,en;q=0.5");
  try{URL u=new URL(url);c.setRequestProperty("Referer",u.getProtocol()+"://"+u.getHost()+"/");}catch(Exception ignored){}
  try{
   int code=c.getResponseCode();
   InputStream in=code>=400?c.getErrorStream():c.getInputStream();
   if(in==null)throw new IOException("HTTP "+code);
   ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
   try(InputStream src=in){while((n=src.read(buf))!=-1&&b.size()<262144)b.write(buf,0,n);}
   if(code>=400)throw new IOException("HTTP "+code);
   return b.toString("UTF-8");
  }finally{c.disconnect();}
 }
 static String field(String json,String key){
  Matcher m=Pattern.compile("\""+key+"\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
  return m.find()?m.group(1):null;
 }
 static String enc(String s)throws IOException{return URLEncoder.encode(s,"UTF-8");}
 // Generic fetch primitive: the model composes one public https
 // URL (any public JSON/text API it knows), the app GETs it and
 // hands the body back as facts. No domain endpoint, parameter or
 // field name lives here; chaining dependent calls is the model's
 // job across tool rounds. Private/local hosts are refused.
 static boolean fetchUrlOk(String url){
  if(url==null||!url.startsWith("https://"))return false;
  try{
   String host=new URL(url).getHost().toLowerCase(Locale.ROOT);
   if(host.isEmpty()||!host.contains("."))return false;
   if(host.equals("localhost")||host.endsWith(".local")
      ||host.endsWith(".internal"))return false;
   if(host.matches("[0-9.]+")){
    String[] o=host.split("\\.");
    if(o.length!=4)return false;
    int a=Integer.parseInt(o[0]),b=Integer.parseInt(o[1]);
    if(a==10||a==127||a==0||(a==172&&b>=16&&b<=31)
       ||(a==192&&b==168)||(a==169&&b==254))return false;
   }
   return true;
  }catch(Exception e){return false;}
 }
 // Body -> facts. HTML is reduced to text; JSON/text passes through
 // trimmed and capped. False when nothing usable came back.
 static boolean fetchApply(String body,String url,
     Map<String,String> data,StringBuilder report,String key){
  if(body==null)return false;
  String t=body.trim();
  if(t.startsWith("<")&&t.toLowerCase(Locale.ROOT).contains("<html")){
   t=t.replaceAll("(?is)<script.*?</script>"," ")
      .replaceAll("(?is)<style.*?</style>"," ");
   t=cleanSnippet(t);
  }
  if(t.isEmpty())return false;
  if(t.length()>5000)t=t.substring(0,5000);
  data.put(key+".url",url);
  report.append("fetch ").append(url).append("\n").append(t).append("\n");
  return true;
 }
 static void fetch(String url,Map<String,String> data,
     StringBuilder report,String key){
  if(!fetchUrlOk(url)){
   report.append("fetch error: bad-url (").append(url).append(")\n");return;
  }
  try{
   if(!fetchApply(http(url),url,data,report,key))
    report.append("fetch error: empty (").append(url).append(")\n");
  }catch(Exception e){
   report.append("fetch error: ").append(e.getClass().getSimpleName())
    .append(" ").append(String.valueOf(e.getMessage()))
    .append(" (").append(url).append(")\n");
  }
 }
 // Proactive (Hermes-style) pre-work, honest scope: the watch checks on
 // open/home whether a proactive pass is due; true 24h background work
 // needs a server/WorkManager pass and is not claimed here.
 static boolean proactiveDue(long lastMs,long nowMs){
  return lastMs<=0||nowMs-lastMs>=6L*3600*1000;
 }
 // Model output: line1 = bubble sentence, line2 = request to run on tap.
 static String[] parseProactive(String out){
  if(out==null)return null;
  String[] lines=out.trim().split("\n");
  if(lines.length<2)return null;
  String say=lines[0].trim(),act=lines[1].trim();
  if(say.isEmpty()||act.isEmpty()||say.length()>80||act.length()>100)return null;
  return new String[]{say,act};
 }
 // Place -> coordinates for the Map component (OpenStreetMap Nominatim).
 static void map(String query,Map<String,String> data,StringBuilder report){
  try{
   String body=http("https://nominatim.openstreetmap.org/search?format=json&limit=1&q="+enc(query));
   Object v=Json.parse(body);
   List<Object> list=Json.arr(v);
   Map<String,Object> hit=(list==null||list.isEmpty())?null:Json.obj(list.get(0));
   String lat=hit==null?null:Json.str(hit.get("lat"));
   String lng=hit==null?null:Json.str(hit.get("lon"));
   if(lat==null||lng==null){report.append("map error: not-found (").append(query).append(")\n");return;}
   String label=Json.str(hit.get("display_name"));
   data.put("map.lat",lat);data.put("map.lng",lng);
   if(label!=null)data.put("map.label",label.length()>60?label.substring(0,60):label);
   report.append("map ").append(query).append(" ").append(lat).append(",").append(lng).append("\n");
  }catch(Exception e){
   report.append("map error: network ").append(e.getClass().getSimpleName())
    .append(" (").append(query).append(")\n");
  }
 }
 // Photo search: subject -> real image urls (DuckDuckGo image index).
 // The watch shows the photo itself; a search button is not a result.
 // Thumbnail url preferred (sized for the face, same picture).
 static void image(String query,Map<String,String> data,StringBuilder report){
  try{
   String page=http("https://duckduckgo.com/?q="+enc(query)+"&iax=images&ia=images");
   Matcher vm=Pattern.compile("vqd=([0-9-]+)").matcher(page);
   if(!vm.find()){report.append("image error: no-token (").append(query).append(")\n");return;}
   String js=http("https://duckduckgo.com/i.js?l=ko-kr&o=json&q="+enc(query)
    +"&vqd="+vm.group(1)+"&f=,,,,,&p=1");
   Map<String,Object> root=Json.obj(Json.parse(js));
   List<Object> results=root==null?null:Json.arr(root.get("results"));
   int n=0;
   if(results!=null)for(Object o:results){
    if(n>=3)break;
    Map<String,Object> r=Json.obj(o);if(r==null)continue;
    String thumb=Json.str(r.get("thumbnail"));
    String full=Json.str(r.get("image"));
    String url=thumb!=null&&thumb.startsWith("https://")?thumb
     :full!=null&&full.startsWith("https://")?full:null;
    if(url==null)continue;
    String title=Json.str(r.get("title"));
    if(title!=null&&title.length()>80)title=title.substring(0,80);
    String key=n==0?"image":"image"+(n+1);
    data.put(key+".url",url);
    if(title!=null&&!title.isEmpty())data.put(key+".title",title);
    report.append(key).append(" ").append(title==null?"":title)
     .append(" ").append(url).append("\n");
    n++;
   }
   if(n==0)report.append("image error: not-found (").append(query).append(")\n");
  }catch(Exception e){
   report.append("image error: network ").append(e.getClass().getSimpleName())
    .append(" (").append(query).append(")\n");
  }
 }
 // Generic web search snippets, three independent sources tried in
 // order until one returns results: DuckDuckGo HTML, Bing RSS,
 // Wikipedia search snippets. A blocked/empty source falls through
 // to the next instead of failing the tool; total failure is
 // reported as-is, never faked.
 static String cleanSnippet(String t){
  t=t.replaceAll("<[^>]+>","").replace("&quot;","\"")
   .replace("&#x27;","'").replace("&amp;","&").replace("&lt;","<")
   .replace("&gt;",">").replaceAll("\\s+"," ").trim();
  return t.length()>180?t.substring(0,180):t;
 }
 static int webAdd(ArrayList<String> out,String text){
  text=cleanSnippet(text);
  if(!text.isEmpty()&&!out.contains(text)&&out.size()<3)out.add(text);
  return out.size();
 }
 static ArrayList<String> webDdg(String query)throws IOException{
  return webDdgParse(http("https://html.duckduckgo.com/html/?q="+enc(query)));
 }
 static ArrayList<String> webDdgParse(String html){
  ArrayList<String> out=new ArrayList<>();
  Matcher m=Pattern.compile("result__snippet[^>]*>(.*?)</a>",Pattern.DOTALL).matcher(html);
  while(m.find()&&out.size()<3)webAdd(out,m.group(1));
  return out;
 }
 static ArrayList<String> webBing(String query)throws IOException{
  return webBingParse(http("https://www.bing.com/search?format=rss&q="+enc(query)));
 }
 static ArrayList<String> webBingParse(String rss){
  ArrayList<String> out=new ArrayList<>();
  Matcher m=Pattern.compile("<item><title>(.*?)</title>.*?<description>(.*?)</description>",Pattern.DOTALL).matcher(rss);
  while(m.find()&&out.size()<3){
   String title=cleanSnippet(m.group(1)),desc=cleanSnippet(m.group(2));
   webAdd(out,desc.isEmpty()?title:title+" - "+desc);
  }
  return out;
 }
 static ArrayList<String> webWiki(String query)throws IOException{
  return webWikiParse(http("https://ko.wikipedia.org/w/api.php?action=query&list=search&srlimit=3&format=json&srsearch="+enc(query)));
 }
 static ArrayList<String> webWikiParse(String js){
  // Real JSON parse (1.8.55): the old regex stopped snippets at
  // the first escaped quote and left unicode escapes undecoded.
  ArrayList<String> out=new ArrayList<>();
  try{
   Map<String,Object> root=Json.obj(Json.parse(js));
   Map<String,Object> query=root==null?null:Json.obj(root.get("query"));
   Object search=query==null?null:query.get("search");
   if(search instanceof List)for(Object o:(List<?>)search){
    if(out.size()>=3)break;
    Map<String,Object> hit=Json.obj(o);
    if(hit==null)continue;
    String title=Json.str(hit.get("title"));
    String snip=Json.str(hit.get("snippet"));
    if(title==null)title="";if(snip==null)snip="";
    webAdd(out,snip.isEmpty()?title:title+" - "+snip);
   }
  }catch(Exception ignored){}
  return out;
 }
 static void web(String query,Map<String,String> data,StringBuilder report){
  ArrayList<String> out=new ArrayList<>();String src="";
  try{out=webDdg(query);if(!out.isEmpty())src="ddg";}catch(Exception ignored){}
  if(out.isEmpty())try{out=webBing(query);if(!out.isEmpty())src="bing";}catch(Exception ignored){}
  if(out.isEmpty())try{out=webWiki(query);if(!out.isEmpty())src="wiki";}catch(Exception ignored){}
  if(out.isEmpty()){report.append("web error: not-found (").append(query).append(")\n");return;}
  for(int i=0;i<out.size();i++){
   report.append("web ").append(out.get(i)).append("\n");
   data.put("web."+(i+1),out.get(i));
  }
  data.put("web.source",src);
 }
 // ---- Autonomous realtime assistant (1.8.24) ----
 // The app never classifies a situation and never holds a scenario,
 // phrase or threshold for any named event. It only (a) measures,
 // (b) notices that the measured stream deviates from its own recent
 // baseline (generic statistics, no domain meaning), and (c) hands
 // the raw measured values to the model. Whether anything is wrong,
 // urgent, worth saying first, or worth acting on -- and what to say
 // or do -- is decided by the model alone, whatever the situation is.
 static final class Novelty{
  final HashMap<String,double[]> ch=new HashMap<>(); // name -> mean,var,n
  // Returns |z| of this value against the channel's own baseline,
  // then folds the value into the baseline. Warmup returns 0.
  double observe(String name,double v){
   double[] s=ch.get(name);
   if(s==null){ch.put(name,new double[]{v,0,1});return 0;}
   double z=0;
   if(s[2]>=8&&s[1]>1e-9)z=Math.abs(v-s[0])/Math.sqrt(s[1]);
   double k=0.08; // slow baseline: minutes-scale adaptation
   double d=v-s[0];s[0]+=k*d;s[1]=(1-k)*(s[1]+k*d*d);s[2]++;
   return z;
  }
 }
 // Ask the model when the stream deviates strongly from its own
 // baseline, or on a slow heartbeat so it can also speak first in
 // an unchanged situation. Cooldown bounds cost; SAT gates it above.
 // Day-sim audit (1.8.38): a 15-minute heartbeat was 71 of 90 daily
 // asks and almost all silent, so the heartbeat is 30 minutes; a
 // very strong deviation (z>=8) no longer waits out the full 90s
 // cooldown (15s floor), which was delaying sharp events.
 static boolean shouldAsk(double maxZ,long sinceLastMs){
  if(sinceLastMs<15000)return false;
  if(maxZ>=8.0)return true;
  if(sinceLastMs<90000)return false;
  return maxZ>=4.0||sinceLastMs>=30L*60*1000;
 }
 // Strong enough to reach the model even when SAT has proactive off
 // for idle alone (sleep/idle saving must not swallow a sharp
 // deviation). Low battery and heat still gate it in Main; this is
 // a generic deviation magnitude, not a named-event threshold.
 static boolean strongNovelty(double maxZ){return maxZ>=6.0;}
 // Output format only. No situation list, no example, no phrase.
 static String autonomousPrompt(){
  return "You are the realtime assistant on the wearer's watch, awake "
   +"between requests. Below are only measured values and their "
   +"changes; nothing has been classified for you. Judge the "
   +"situation yourself, whatever it is. Prefer silence. Speak "
   +"first or act only when it genuinely serves the wearer now; "
   +"when something needs handling, handle it yourself through an "
   +"action request instead of asking the wearer to do it. An "
   +"action request is one short Korean request that will run "
   +"through the normal tool and screen phases, so it may use any "
   +"tool in the contract. Never state a value that is not in the "
   +"measurements.\n"
   +"Output exactly three lines, no prose:\n"
   +"line1: silent|say|act\n"
   +"line2: one short Korean sentence to show the wearer, or - \n"
   +"line3: the action request to run now, or -";
 }
 // Problem self-resolution: a failed tool/screen/API step is handed
 // back to the model with the real error; it chooses a different way
 // itself. The wearer is involved only if the model decides to say so.
 static String resolvePrompt(){
  return "A step you asked for just failed; the real error and data "
   +"are below. Resolve it yourself: choose a different way to "
   +"reach the same goal through one action request (different "
   +"tool, different argument, or a narrower goal), without asking "
   +"the wearer. Only if it truly cannot be resolved by you, say "
   +"one short Korean sentence. Never repeat the exact request "
   +"that failed, and never invent a result.\n"
   +"Output exactly three lines, no prose:\n"
   +"line1: silent|say|act\n"
   +"line2: one short Korean sentence to show the wearer, or - \n"
   +"line3: the action request to run now, or -";
 }
 // [mode, say, action]; null when invalid or silent-with-nothing.
 static String[] parseAutonomous(String out){
  if(out==null)return null;
  String[] lines=out.trim().split("\n");
  if(lines.length<1)return null;
  String mode=lines[0].trim().toLowerCase(Locale.ROOT);
  if(!mode.equals("silent")&&!mode.equals("say")&&!mode.equals("act"))
   return null;
  String say=lines.length>1?lines[1].trim():"-";
  String act=lines.length>2?lines[2].trim():"-";
  if(say.equals("-"))say="";if(act.equals("-"))act="";
  if(say.length()>80)say=say.substring(0,80);
  if(act.length()>100||act.contains("\n"))return null;
  if(mode.equals("say")&&say.isEmpty())return null;
  if(mode.equals("act")&&act.isEmpty())return null;
  return new String[]{mode,say,act};
 }
}
