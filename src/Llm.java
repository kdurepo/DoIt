package dev.doit.orbit;
import java.io.*;
import java.net.*;
import java.util.*;
// OpenAI-compatible API-key client (1.8.62, restored at the
// wearer's request as the alternative to ChatGPT sign-in:
// either one alone is enough). Base address, key and model are
// entered by the wearer (phone QR page or settings) and live
// only in app-private preferences; never compiled in, logged,
// or shown. Empty base = the public OpenAI API base; empty
// model = discovered from the provider's /models list.
final class Llm{
 static final String BASE="https://api.openai.com/v1";
 // Normalize a user-entered base: strip trailing slash and a
 // pasted /chat/completions suffix, add https:// if missing.
 static String effectiveBase(String base){
  if(base==null||base.trim().isEmpty())return BASE;
  String b=base.trim();
  while(b.endsWith("/"))b=b.substring(0,b.length()-1);
  if(b.endsWith("/chat/completions"))
   b=b.substring(0,b.length()-"/chat/completions".length());
  while(b.endsWith("/"))b=b.substring(0,b.length()-1);
  if(!b.contains("://"))b="https://"+b;
  return b;
 }
 static boolean configured(String key){
  return key!=null&&!key.trim().isEmpty();
 }
 // Which remote path runs when both are configured: the one
 // configured most recently ("api" or "gpt"); the other is the
 // fallback if the preferred call fails. Pure, unit-tested.
 static String preferred(String pref,boolean apiReady,boolean gptReady){
  return preferred(pref,apiReady,gptReady,false);
 }
 // Three paths since 1.8.63: "code" is the Codex device-code
 // login. Most recently configured first, others are fallback.
 static String preferred(String pref,boolean apiReady,boolean gptReady,
   boolean codeReady){
  if("api".equals(pref)&&apiReady)return "api";
  if("gpt".equals(pref)&&gptReady)return "gpt";
  if("code".equals(pref)&&codeReady)return "code";
  if(apiReady)return "api";
  if(gptReady)return "gpt";
  if(codeReady)return "code";
  return "none";
 }
 // Fallback order: preferred first, then the rest in fixed order.
 static String[] remoteOrder(String pref,boolean apiReady,
   boolean gptReady,boolean codeReady){
  String first=preferred(pref,apiReady,gptReady,codeReady);
  ArrayList<String> out=new ArrayList<>();
  if(!first.equals("none"))out.add(first);
  for(String p:new String[]{"api","gpt","code"})
   if(!out.contains(p))out.add(p);
  return out.toArray(new String[0]);
 }
 // Phone QR page API form -> {base,key,model}; empty key = null
 // (rejected, nothing stored). Values are never logged here.
 static Map<String,String> parseApiForm(String body){
  Map<String,String> form=Auth.parseQuery(body==null?"":body);
  String key=form.get("key");
  if(key==null||key.trim().isEmpty())return null;
  Map<String,String> out=new LinkedHashMap<>();
  out.put("base",effectiveBase(form.get("base")));
  out.put("key",key.trim());
  String model=form.get("model");
  out.put("model",model==null?"":model.trim());
  return out;
 }
 // Pure request/response shaping, unit-tested without network.
 static String buildRequest(String model,String system,String user,int maxTokens){
  Map<String,Object> root=new LinkedHashMap<>();
  root.put("model",model);
  ArrayList<Object> msgs=new ArrayList<>();
  Map<String,Object> sys=new LinkedHashMap<>();
  sys.put("role","system");sys.put("content",system);msgs.add(sys);
  Map<String,Object> usr=new LinkedHashMap<>();
  usr.put("role","user");usr.put("content",user);msgs.add(usr);
  root.put("messages",msgs);
  root.put("temperature",0);
  root.put("max_tokens",maxTokens);
  return Json.stringify(root);
 }
 static String parseResponse(String body)throws IOException{
  Object v;
  try{v=Json.parse(body);}catch(Exception e){throw new IOException("E_API_JSON");}
  Map<String,Object> root=Json.obj(v);
  if(root==null)throw new IOException("E_API_JSON");
  if(Json.obj(root.get("error"))!=null)throw new IOException("E_API_ERROR");
  List<Object> choices=Json.arr(root.get("choices"));
  if(choices==null||choices.isEmpty())throw new IOException("E_API_EMPTY");
  Map<String,Object> first=Json.obj(choices.get(0));
  Map<String,Object> msg=first==null?null:Json.obj(first.get("message"));
  String content=msg==null?null:contentText(msg.get("content"));
  if((content==null||content.isEmpty())&&msg!=null){
   // Some models put the answer in reasoning_content; use it only
   // when it actually carries a screen envelope, never raw prose.
   String r=contentText(msg.get("reasoning_content"));
   if(r!=null&&(r.contains("createSurface")||r.contains("updateComponents")
      ||r.contains("\"components\"")))content=r;
  }
  if(content==null||content.isEmpty())throw new IOException("E_API_EMPTY");
  return content;
 }
 static String contentText(Object v){
  if(v instanceof String)return (String)v;
  if(v instanceof List){
   StringBuilder b=new StringBuilder();
   for(Object o:(List<?>)v){
    String t=contentText(o);
    if(t!=null&&!t.isEmpty()){if(b.length()>0)b.append('\n');b.append(t);}
   }
   return b.toString();
  }
  Map<String,Object> m=Json.obj(v);
  if(m!=null)for(String k:new String[]{"text","content","message","value"}){
   String t=contentText(m.get(k));
   if(t!=null&&!t.isEmpty())return t;
  }
  return null;
 }
 // Model discovery + key verification in one call: GET /models
 // with the entered key. Throws on HTTP error (bad key/base),
 // returns the first model id or null.
 static String fetchFirstModel(String base,String key)throws IOException{
  HttpURLConnection c=(HttpURLConnection)
   new URL(effectiveBase(base)+"/models").openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(20000);
  c.setRequestProperty("Authorization","Bearer "+key.trim());
  try{
   int code=c.getResponseCode();
   String body=Auth.readAll(code>=400?c.getErrorStream():c.getInputStream());
   if(code>=400)throw new IOException("E_API_HTTP_"+code);
   return Auth.firstModelId(body);
  }finally{c.disconnect();}
 }
 static String chat(String key,String base,String model,String system,
   String user,int maxTokens)throws IOException{
  IOException last=null;
  for(int attempt=0;attempt<2;attempt++){
   try{return chatOnce(key,effectiveBase(base),model.trim(),system,user,maxTokens);}
   catch(IOException e){
    last=e;String m=e.getMessage();
    boolean retryable=m!=null&&(m.contains("429")||m.contains("500")
     ||m.contains("502")||m.contains("503")||m.contains("E_API_EMPTY"));
    if(!retryable||attempt==1)throw e;
    try{Thread.sleep(1200);}catch(InterruptedException ie){
     Thread.currentThread().interrupt();throw e;}
   }
  }
  throw last;
 }
 static String chatOnce(String key,String base,String model,String system,
   String user,int maxTokens)throws IOException{
  HttpURLConnection c=(HttpURLConnection)
   new URL(base+"/chat/completions").openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(90000);
  c.setRequestMethod("POST");
  c.setRequestProperty("Content-Type","application/json");
  c.setRequestProperty("Authorization","Bearer "+key.trim());
  c.setDoOutput(true);
  byte[] payload=buildRequest(model,system,user,maxTokens).getBytes("UTF-8");
  try{
   try(OutputStream os=c.getOutputStream()){os.write(payload);}
   int code=c.getResponseCode();
   InputStream in=code>=400?c.getErrorStream():c.getInputStream();
   String body=Auth.readAll(in);
   if(code>=400)throw new IOException("E_API_HTTP_"+code);
   return parseResponse(body);
  }finally{c.disconnect();}
 }
}
