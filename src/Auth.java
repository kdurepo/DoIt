package dev.doit.orbit;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.spec.*;
import java.util.*;
// ChatGPT subscription sign-in (Sign in with ChatGPT,
 // open-source flow: OAuth 2.0 + PKCE, dynamic client registration,
 // watch loopback callback, Responses API with the plan access
 // token). Since 1.8.62 an API key (Llm.java) is the alternative
 // remote path; either one alone is enough. Since 1.8.63 a third
 // path: Codex device-code login (short code + QR, phone enters
 // the code, watch polls) with the Codex backend Responses API.
 // That flow is undocumented and may break; the official and API
 // paths stay untouched. Tokens and keys live only in app-private
 // preferences, never logged/shown.
final class Auth{
 static final String AUTHORIZE="https://auth.openai.com/api/accounts/authorize";
 static final String TOKEN="https://auth.openai.com/api/accounts/oauth/token";
 static final String JWKS="https://auth.openai.com/.well-known/jwks.json";
 static final String ISSUER="https://auth.openai.com";
 static final String RESOURCE="https://api.openai.com/v1";
 static final String SCOPE="openid profile email offline_access resource.invoke chatgpt.tokens.use.direct";
 static final int CALLBACK_PORT=1455;
 static String redirectUri(){return "http://127.0.0.1:"+CALLBACK_PORT+"/auth/callback";}

 // ---- pure helpers (unit-tested) ----
 static String b64url(byte[] b){
  return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
 }
 static byte[] unb64url(String s){
  String t=s.replace('-','+').replace('_','/');
  while(t.length()%4!=0)t+="=";
  return Base64.getDecoder().decode(t);
 }
 static String randomToken(){
  byte[] b=new byte[32];new SecureRandom().nextBytes(b);return b64url(b);
 }
 static String challenge(String verifier)throws Exception{
  return b64url(MessageDigest.getInstance("SHA-256")
   .digest(verifier.getBytes("UTF-8")));
 }
 static String enc(String s)throws Exception{
  return URLEncoder.encode(s,"UTF-8").replace("+","%20");
 }
 // clientId null/empty = first-time dynamic registration.
 static String authorizeUrl(String hostId,String clientId,String state,
   String nonce,String codeChallenge)throws Exception{
  return authorizeUrl(hostId,clientId,state,nonce,codeChallenge,null);
 }
 // Reauthorization may carry the retained ID token as id_token_hint
 // (official flow: skips account selection, may be expired). Only
 // with an issued client id, never on first dynamic registration.
 static String authorizeUrl(String hostId,String clientId,String state,
   String nonce,String codeChallenge,String idTokenHint)throws Exception{
  boolean fresh=clientId==null||clientId.trim().isEmpty();
  StringBuilder u=new StringBuilder(AUTHORIZE).append('?');
  u.append("client_id=").append(enc(fresh?"dynamic_agent_client":clientId.trim()));
  if(fresh)u.append("&agent_name_hint=").append(enc("DoIt"));
  u.append("&ext_agent_host_id=").append(enc(hostId));
  u.append("&response_type=code");
  u.append("&redirect_uri=").append(enc(redirectUri()));
  u.append("&scope=").append(enc(SCOPE));
  u.append("&resource=").append(enc(RESOURCE));
  u.append("&state=").append(enc(state));
  u.append("&nonce=").append(enc(nonce));
  u.append("&code_challenge_method=S256");
  u.append("&code_challenge=").append(enc(codeChallenge));
  if(!fresh&&idTokenHint!=null&&!idTokenHint.trim().isEmpty())
   u.append("&id_token_hint=").append(enc(idTokenHint.trim()));
  return u.toString();
 }
 static Map<String,String> parseQuery(String q){
  Map<String,String> out=new LinkedHashMap<>();
  if(q==null)return out;
  for(String pair:q.split("&")){
   int eq=pair.indexOf('=');
   if(eq<=0)continue;
   try{out.put(URLDecoder.decode(pair.substring(0,eq),"UTF-8"),
    URLDecoder.decode(pair.substring(eq+1),"UTF-8"));}
   catch(Exception ignored){}
  }
  return out;
 }
 // Loopback redirect target -> query map. State is validated by the
 // caller against the pending attempt before any exchange.
 static Map<String,String> parseCallback(String input){
  if(input==null)return new LinkedHashMap<>();
  String t=input.trim();
  int qm=t.indexOf('?');
  if(qm>=0)t=t.substring(qm+1);
  int hash=t.indexOf('#');
  if(hash>=0)t=t.substring(0,hash);
  return parseQuery(t);
 }
 static String form(Map<String,String> kv)throws Exception{
  StringBuilder b=new StringBuilder();
  for(Map.Entry<String,String> e:kv.entrySet()){
   if(b.length()>0)b.append('&');
   b.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
  }
  return b.toString();
 }
 static Map<String,String> exchangeForm(String clientId,String code,String verifier){
  Map<String,String> m=new LinkedHashMap<>();
  m.put("grant_type","authorization_code");m.put("client_id",clientId);
  m.put("code",code);m.put("code_verifier",verifier);
  m.put("redirect_uri",redirectUri());m.put("resource",RESOURCE);
  return m;
 }
 static Map<String,String> refreshForm(String clientId,String refresh){
  Map<String,String> m=new LinkedHashMap<>();
  m.put("grant_type","refresh_token");m.put("client_id",clientId);
  m.put("refresh_token",refresh);m.put("resource",RESOURCE);
  return m;
 }
 // Token endpoint JSON -> flat credential record (no values logged).
 static Map<String,String> parseTokenResponse(String body)throws IOException{
  Object v;try{v=Json.parse(body);}catch(Exception e){throw new IOException("E_OAUTH_JSON");}
  Map<String,Object> r=Json.obj(v);
  if(r==null)throw new IOException("E_OAUTH_JSON");
  Map<String,String> out=new LinkedHashMap<>();
  for(String k:new String[]{"access_token","refresh_token","id_token","scope","token_type"}){
   String s=Json.str(r.get(k));if(s!=null&&!s.isEmpty())out.put(k,s);
  }
  Object exp=r.get("expires_in");
  if(exp instanceof Number)out.put("expires_in",
   String.valueOf(((Number)exp).longValue()));
  if(!out.containsKey("access_token"))throw new IOException("E_OAUTH_NO_TOKEN");
  return out;
 }
 static boolean planGranted(String scope){
  return scope!=null&&Arrays.asList(scope.split("\\s+"))
   .contains("chatgpt.tokens.use.direct");
 }
 // JWT payload claims without trusting them (validation is separate).
 static Map<String,Object> jwtClaims(String jwt){
  if(jwt==null)return null;
  String[] p=jwt.split("\\.");
  if(p.length!=3)return null;
  try{return Json.obj(Json.parse(new String(unb64url(p[1]),"UTF-8")));}
  catch(Exception e){return null;}
 }
 static String jwtKid(String jwt){
  if(jwt==null)return null;
  String[] p=jwt.split("\\.");
  if(p.length!=3)return null;
  try{
   Map<String,Object> h=Json.obj(Json.parse(new String(unb64url(p[0]),"UTF-8")));
   return h==null?null:Json.str(h.get("kid"));
  }catch(Exception e){return null;}
 }
 // Claims check after signature verification: iss/aud/exp/nonce.
 static boolean claimsOk(Map<String,Object> c,String clientId,String nonce,long nowSec){
  if(c==null)return false;
  if(!ISSUER.equals(Json.str(c.get("iss"))))return false;
  Object aud=c.get("aud");
  boolean audOk=clientId!=null&&clientId.equals(Json.str(aud));
  if(!audOk&&aud instanceof List)
   for(Object a:(List<?>)aud)if(clientId!=null&&clientId.equals(Json.str(a)))audOk=true;
  if(!audOk)return false;
  Object exp=c.get("exp");
  if(!(exp instanceof Number)||((Number)exp).longValue()<=nowSec)return false;
  return nonce!=null&&nonce.equals(Json.str(c.get("nonce")));
 }
 // Responses API request for the plan-usage flow: store=false,
 // stream=true are required by the official contract.
 static String responsesRequest(String model,String system,String user,int maxTokens){
  Map<String,Object> root=new LinkedHashMap<>();
  root.put("model",model);root.put("instructions",system);
  root.put("input",user);root.put("store",false);root.put("stream",true);
  root.put("max_output_tokens",maxTokens);
  return Json.stringify(root);
 }
 // Consume a Responses SSE stream body: text deltas concatenated;
 // success only on response.completed (official contract).
 static String parseResponsesStream(String body)throws IOException{
  StringBuilder text=new StringBuilder();boolean done=false;
  for(String line:body.split("\n")){
   String t=line.trim();
   if(!t.startsWith("data:"))continue;
   String data=t.substring(5).trim();
   if(data.isEmpty()||data.equals("[DONE]"))continue;
   Object v;try{v=Json.parse(data);}catch(Exception e){continue;}
   Map<String,Object> e=Json.obj(v);if(e==null)continue;
   String type=Json.str(e.get("type"));
   if("response.output_text.delta".equals(type)){
    String d=Json.str(e.get("delta"));if(d!=null)text.append(d);
   }else if("response.completed".equals(type)){
    done=true;
    if(text.length()==0){
     Map<String,Object> resp=Json.obj(e.get("response"));
     String full=resp==null?null:responsesOutputText(resp);
     if(full!=null)text.append(full);
    }
   }else if("response.failed".equals(type)||"error".equals(type)){
    throw new IOException("E_RESPONSES_FAILED");
   }
  }
  if(!done)throw new IOException("E_RESPONSES_INCOMPLETE");
  if(text.length()==0)throw new IOException("E_GPT_EMPTY");
  return text.toString();
 }
 static String responsesOutputText(Map<String,Object> resp){
  List<Object> out=Json.arr(resp.get("output"));
  if(out==null)return null;
  StringBuilder b=new StringBuilder();
  for(Object o:out){
   Map<String,Object> item=Json.obj(o);if(item==null)continue;
   List<Object> content=Json.arr(item.get("content"));
   if(content==null)continue;
   for(Object co:content){
    Map<String,Object> part=Json.obj(co);if(part==null)continue;
    String t=Json.str(part.get("text"));
    if(t!=null)b.append(t);
   }
  }
  return b.length()==0?null:b.toString();
 }
 // Model catalog (GET /v1/models with the same access token):
 // first model id, or null. Shape: {"models":[...]} or {"data":[...]}.
 static String firstModelId(String body){
  try{
   Map<String,Object> r=Json.obj(Json.parse(body));
   if(r==null)return null;
   for(String k:new String[]{"models","data"}){
    List<Object> arr=Json.arr(r.get(k));
    if(arr==null)continue;
    for(Object o:arr){
     if(o instanceof String&&!((String)o).isEmpty())return (String)o;
     Map<String,Object> m=Json.obj(o);
     String id=m==null?null:Json.str(m.get("id"));
     if(id!=null&&!id.isEmpty())return id;
    }
   }
  }catch(Exception ignored){}
  return null;
 }



 // ---- Codex device-code login (1.8.63, unit-tested pure part) ----
 // Undocumented Codex CLI flow, added at the wearer's request so
 // phone consent finishes automatically: no LAN page, no copying
 // a dead 127.0.0.1 address. Watch requests a short user code,
 // shows it with a QR of the verification page, polls until the
 // wearer enters the code on the phone, then exchanges the
 // server-issued authorization code + PKCE verifier at the token
 // endpoint. Inference goes to the Codex backend (the device-code
 // token lacks the official plan scope for api.openai.com/v1).
 // Prerequisite on the account: ChatGPT settings -> security ->
 // device-code login enabled. May break if OpenAI changes it.
 static final String DEVICE_CLIENT="app_EMoamEEZ73f0CkXaXp7hrann";
 static final String DEVICE_USERCODE=
  "https://auth.openai.com/api/accounts/deviceauth/usercode";
 static final String DEVICE_POLL=
  "https://auth.openai.com/api/accounts/deviceauth/token";
 static final String DEVICE_VERIFY="https://auth.openai.com/codex/device";
 static final String DEVICE_REDIRECT=
  "https://auth.openai.com/deviceauth/callback";
 static final String OAUTH_TOKEN="https://auth.openai.com/oauth/token";
 static final String CODEX_BASE="https://chatgpt.com/backend-api/codex";
 static final long DEVICE_TTL_MS=15*60*1000L;
 static String deviceUserCodeRequest(){
  Map<String,Object> m=new LinkedHashMap<>();
  m.put("client_id",DEVICE_CLIENT);return Json.stringify(m);
 }
 // usercode response -> {device_auth_id,user_code,interval}.
 // Upstream sends user_code (alias usercode seen) and interval as
 // a string of seconds; clamp it so a bad value cannot spin or
 // outlive the 15-minute grant.
 static Map<String,String> parseDeviceUserCode(String body)throws IOException{
  Object v;try{v=Json.parse(body);}catch(Exception e){throw new IOException("E_DEVICE_JSON");}
  Map<String,Object> r=Json.obj(v);
  if(r==null)throw new IOException("E_DEVICE_JSON");
  String id=Json.str(r.get("device_auth_id"));
  String code=Json.str(r.get("user_code"));
  if(code==null||code.isEmpty())code=Json.str(r.get("usercode"));
  if(id==null||id.isEmpty()||code==null||code.isEmpty())
   throw new IOException("E_DEVICE_NO_CODE");
  long interval=5;
  Object iv=r.get("interval");
  try{
   if(iv instanceof Number)interval=((Number)iv).longValue();
   else if(iv!=null)interval=Long.parseLong(String.valueOf(iv).trim());
  }catch(Exception ignored){}
  if(interval<1)interval=1;
  if(interval>60)interval=60;
  Map<String,String> out=new LinkedHashMap<>();
  out.put("device_auth_id",id);out.put("user_code",code);
  out.put("interval",String.valueOf(interval));
  return out;
 }
 static String devicePollRequest(String deviceAuthId,String userCode){
  Map<String,Object> m=new LinkedHashMap<>();
  m.put("device_auth_id",deviceAuthId);m.put("user_code",userCode);
  return Json.stringify(m);
 }
 // Poll 200 body -> {authorization_code,code_verifier}, or null
 // when the grant is not there yet.
 static Map<String,String> parseDevicePoll(String body){
  try{
   Map<String,Object> r=Json.obj(Json.parse(body));
   if(r==null)return null;
   String code=Json.str(r.get("authorization_code"));
   String verifier=Json.str(r.get("code_verifier"));
   if(code==null||code.isEmpty()||verifier==null||verifier.isEmpty())
    return null;
   Map<String,String> out=new LinkedHashMap<>();
   out.put("authorization_code",code);out.put("code_verifier",verifier);
   return out;
  }catch(Exception e){return null;}
 }
 static Map<String,String> deviceExchangeForm(String code,String verifier){
  Map<String,String> m=new LinkedHashMap<>();
  m.put("grant_type","authorization_code");m.put("client_id",DEVICE_CLIENT);
  m.put("code",code);m.put("code_verifier",verifier);
  m.put("redirect_uri",DEVICE_REDIRECT);
  return m;
 }
 static String deviceRefreshRequest(String refresh){
  Map<String,Object> m=new LinkedHashMap<>();
  m.put("grant_type","refresh_token");m.put("client_id",DEVICE_CLIENT);
  m.put("refresh_token",refresh);return Json.stringify(m);
 }
 // chatgpt_account_id from the https://api.openai.com/auth claim
 // (id token first, access token as fallback). Header value only.
 static String accountId(String jwt){
  Map<String,Object> c=jwtClaims(jwt);
  if(c==null)return "";
  Map<String,Object> auth=Json.obj(c.get("https://api.openai.com/auth"));
  String id=auth==null?null:Json.str(auth.get("chatgpt_account_id"));
  return id==null?"":id;
 }
 static long jwtExpMs(String jwt){
  Map<String,Object> c=jwtClaims(jwt);
  Object exp=c==null?null:c.get("exp");
  return exp instanceof Number?((Number)exp).longValue()*1000L:0;
 }
 // Codex backend Responses body: input is a structured array,
 // instructions carries the system text, stream is mandatory,
 // temperature/max tokens are rejected there so they are omitted.
 static String codexRequest(String model,String system,String user){
  Map<String,Object> root=new LinkedHashMap<>();
  root.put("model",model);root.put("instructions",system);
  Map<String,Object> text=new LinkedHashMap<>();
  text.put("type","input_text");text.put("text",user);
  ArrayList<Object> content=new ArrayList<>();content.add(text);
  Map<String,Object> msg=new LinkedHashMap<>();
  msg.put("type","message");msg.put("role","user");msg.put("content",content);
  ArrayList<Object> input=new ArrayList<>();input.add(msg);
  root.put("input",input);
  Map<String,Object> reasoning=new LinkedHashMap<>();
  reasoning.put("effort","low");reasoning.put("summary","auto");
  root.put("reasoning",reasoning);
  ArrayList<Object> include=new ArrayList<>();
  include.add("reasoning.encrypted_content");
  root.put("include",include);
  root.put("store",false);root.put("stream",true);
  return Json.stringify(root);
 }
 // Codex model catalog: first listed (not hidden) slug/id.
 static String firstCodexModel(String body){
  try{
   Map<String,Object> r=Json.obj(Json.parse(body));
   List<Object> arr=r==null?null:Json.arr(r.get("models"));
   if(arr==null)return null;
   String fallback=null;
   for(Object o:arr){
    Map<String,Object> m=Json.obj(o);if(m==null)continue;
    String id=Json.str(m.get("slug"));
    if(id==null||id.isEmpty())id=Json.str(m.get("id"));
    if(id==null||id.isEmpty())continue;
    Object sup=m.get("supported_in_api");
    boolean supported=!(sup instanceof Boolean)||(Boolean)sup;
    if(!supported)continue;
    if(fallback==null)fallback=id;
    String vis=Json.str(m.get("visibility"));
    if(vis==null||"list".equals(vis))return id;
   }
   return fallback;
  }catch(Exception ignored){return null;}
 }

 // ---- connection labels (1.8.65, unit-tested) ----
 // Exactly three connection buttons: GPT (device code), API
 // (key entry page), OpenClaw (gateway pairing). Name only,
 // check when connected; no instruction copy on buttons.
 static String connectLabel(String name,boolean ready){
  return name+(ready?" \u2713":"");
 }
 // ---- QR helpers (1.8.61, unit-tested) ----
 // Short LAN address the QR encodes; a long URL scans poorly
 // on the round face.
 static String qrLoginUrl(String lanIp,String token){
  return "http://"+lanIp+":"+CALLBACK_PORT+"/"+token+"/";
 }
 static String htmlEsc(String s){
  return s.replace("&","&amp;").replace("<","&lt;")
   .replace(">","&gt;").replace("\"","&quot;");
 }
 // API page the watch serves after the QR scan (1.8.66):
 // API only -- no GPT section, no loopback paste step. Grok
 // Bot production style: off-white, white card, black pill,
 // bold title, vivid dot. Saved base/model prefilled; the
 // key field is never prefilled.
 static String apiPage(String token,String base,String model){
  String field="width:100%;font-size:16px;border-radius:12px;"
   +"padding:14px;box-sizing:border-box;margin-top:10px;"
   +"border:1px solid #e8e3da;background:#f9f7f3;color:#161513";
  return "<!doctype html><meta name=viewport "
   +"content='width=device-width,initial-scale=1'>"
   +"<body style='font-family:sans-serif;background:#f4f1ec;"
   +"color:#161513;margin:28px'>"
   +"<div style='background:#fff;border:1px solid #e8e3da;"
   +"border-radius:20px;padding:28px'>"
   +"<div style='font-size:26px;font-weight:800;margin-bottom:6px'>"
   +"API</div>"
   +"<form method=post action='/"+token+"/api'>"
   +"<input name=base inputmode=url autocapitalize=off "
   +"autocorrect=off style='"+field+"' placeholder='https://\u2026/v1' "
   +"value='"+htmlEsc(base==null?"":base)+"'>"
   +"<input name=model autocapitalize=off autocorrect=off "
   +"style='"+field+"' placeholder='model' "
   +"value='"+htmlEsc(model==null?"":model)+"'>"
   +"<input name=key type=password autocapitalize=off "
   +"autocorrect=off style='"+field+"' placeholder='sk-\u2026'>"
   +"<button style='width:100%;background:#161513;color:#fff;"
   +"padding:16px;border:0;border-radius:999px;font-size:20px;"
   +"font-weight:700;margin-top:16px'>\u2713</button>"
   +"</form></div></body>";
 }
 // Pasted callback (full URL or bare query) from the form body.
 static Map<String,String> parseReturnForm(String body){
  Map<String,String> form=parseQuery(body==null?"":body);
  String cb=form.get("cb");
  if(cb==null||cb.trim().isEmpty())return new LinkedHashMap<>();
  return parseCallback(cb.trim());
 }

 // ---- network (watch only; VM proxy cannot reach these) ----
 static String postForm(String url,Map<String,String> kv)throws IOException{
  HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(30000);
  c.setRequestMethod("POST");
  c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
  c.setDoOutput(true);
  try{
   byte[] payload=form(kv).getBytes("UTF-8");
   try(OutputStream os=c.getOutputStream()){os.write(payload);}
   int code=c.getResponseCode();
   InputStream in=code>=400?c.getErrorStream():c.getInputStream();
   String body=readAll(in);
   if(code>=400)throw new IOException("E_OAUTH_HTTP_"+code);
   return body;
  }catch(IOException e){throw e;}
  catch(Exception e){throw new IOException("E_OAUTH");}
  finally{c.disconnect();}
 }
 static String readAll(InputStream in)throws IOException{
  if(in==null)return "";
  try(InputStream src=in){
   ByteArrayOutputStream b=new ByteArrayOutputStream();
   byte[] buf=new byte[8192];int n;
   while((n=src.read(buf))!=-1&&b.size()<2097152)b.write(buf,0,n);
   return b.toString("UTF-8");
  }
 }
 static Map<String,String> exchange(String clientId,String code,String verifier)
   throws IOException{
  return parseTokenResponse(postForm(TOKEN,exchangeForm(clientId,code,verifier)));
 }
 static Map<String,String> refresh(String clientId,String refreshToken)
   throws IOException{
  return parseTokenResponse(postForm(TOKEN,refreshForm(clientId,refreshToken)));
 }
 // RS256 ID-token verification against the published JWKS.
 static boolean verifyIdToken(String jwt,String clientId,String nonce){
  try{
   String kid=jwtKid(jwt);
   String[] parts=jwt.split("\\.");
   HttpURLConnection c=(HttpURLConnection)new URL(JWKS).openConnection();
   c.setConnectTimeout(8000);c.setReadTimeout(15000);
   String body=readAll(c.getInputStream());c.disconnect();
   Map<String,Object> jwks=Json.obj(Json.parse(body));
   List<Object> keys=jwks==null?null:Json.arr(jwks.get("keys"));
   if(keys==null)return false;
   for(Object ko:keys){
    Map<String,Object> k=Json.obj(ko);if(k==null)continue;
    if(kid!=null&&!kid.equals(Json.str(k.get("kid"))))continue;
    String n=Json.str(k.get("n")),e=Json.str(k.get("e"));
    if(n==null||e==null)continue;
    java.math.BigInteger mod=new java.math.BigInteger(1,unb64url(n));
    java.math.BigInteger exp=new java.math.BigInteger(1,unb64url(e));
    PublicKey pub=KeyFactory.getInstance("RSA")
     .generatePublic(new RSAPublicKeySpec(mod,exp));
    Signature sig=Signature.getInstance("SHA256withRSA");
    sig.initVerify(pub);
    sig.update((parts[0]+"."+parts[1]).getBytes("UTF-8"));
    if(!sig.verify(unb64url(parts[2])))return false;
    return claimsOk(jwtClaims(jwt),clientId,nonce,
     System.currentTimeMillis()/1000);
   }
   return false;
  }catch(Exception e){return false;}
 }
 // One Responses inference call with the plan access token.
 static String responsesChat(String accessToken,String model,String system,
   String user,int maxTokens)throws IOException{
  HttpURLConnection c=(HttpURLConnection)
   new URL(RESOURCE+"/responses").openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(90000);
  c.setRequestMethod("POST");
  c.setRequestProperty("Content-Type","application/json");
  c.setRequestProperty("Authorization","Bearer "+accessToken.trim());
  c.setDoOutput(true);
  try{
   byte[] payload=responsesRequest(model,system,user,maxTokens).getBytes("UTF-8");
   try(OutputStream os=c.getOutputStream()){os.write(payload);}
   int code=c.getResponseCode();
   InputStream in=code>=400?c.getErrorStream():c.getInputStream();
   String body=readAll(in);
   if(code>=400)throw new IOException("E_GPT_HTTP_"+code);
   return parseResponsesStream(body);
  }finally{c.disconnect();}
 }
 static String fetchFirstModel(String accessToken)throws IOException{
  HttpURLConnection c=(HttpURLConnection)
   new URL(RESOURCE+"/models").openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(20000);
  c.setRequestProperty("Authorization","Bearer "+accessToken.trim());
  try{
   int code=c.getResponseCode();
   String body=readAll(code>=400?c.getErrorStream():c.getInputStream());
   if(code>=400)throw new IOException("E_GPT_HTTP_"+code);
   return firstModelId(body);
  }finally{c.disconnect();}
 }

 // ---- device-code network (watch only) ----
 // JSON POST returning {httpCode, body}; poll needs the status
 // (403/404 = still waiting), so this one does not throw on 4xx.
 static String[] postJsonRaw(String url,String json,
   Map<String,String> headers)throws IOException{
  HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(30000);
  c.setRequestMethod("POST");
  c.setRequestProperty("Content-Type","application/json");
  // Measured 2026-12-24: without a User-Agent the deviceauth
  // endpoint answers HTTP 530; with one it returns the code.
  c.setRequestProperty("User-Agent","DoIt");
  c.setRequestProperty("Accept","application/json");
  if(headers!=null)for(Map.Entry<String,String> e:headers.entrySet())
   c.setRequestProperty(e.getKey(),e.getValue());
  c.setDoOutput(true);
  try{
   try(OutputStream os=c.getOutputStream()){os.write(json.getBytes("UTF-8"));}
   int code=c.getResponseCode();
   String body=readAll(code>=400?c.getErrorStream():c.getInputStream());
   return new String[]{String.valueOf(code),body};
  }finally{c.disconnect();}
 }
 static Map<String,String> requestDeviceCode()throws IOException{
  String[] r=postJsonRaw(DEVICE_USERCODE,deviceUserCodeRequest(),null);
  if(!"200".equals(r[0]))throw new IOException("E_DEVICE_HTTP_"+r[0]);
  return parseDeviceUserCode(r[1]);
 }
 // One poll: grant map when approved, null while waiting
 // (403/404), throw on anything else.
 static Map<String,String> pollDeviceCode(String deviceAuthId,String userCode)
   throws IOException{
  String[] r=postJsonRaw(DEVICE_POLL,
   devicePollRequest(deviceAuthId,userCode),null);
  if("403".equals(r[0])||"404".equals(r[0]))return null;
  if(!"200".equals(r[0]))throw new IOException("E_DEVICE_HTTP_"+r[0]);
  Map<String,String> grant=parseDevicePoll(r[1]);
  if(grant==null)throw new IOException("E_DEVICE_GRANT");
  return grant;
 }
 static Map<String,String> exchangeDeviceCode(String code,String verifier)
   throws IOException{
  return parseTokenResponse(postForm(OAUTH_TOKEN,
   deviceExchangeForm(code,verifier)));
 }
 static Map<String,String> refreshDevice(String refreshToken)throws IOException{
  String[] r=postJsonRaw(OAUTH_TOKEN,deviceRefreshRequest(refreshToken),null);
  if(!"200".equals(r[0]))throw new IOException("E_DEVICE_HTTP_"+r[0]);
  return parseTokenResponse(r[1]);
 }
 static Map<String,String> codexHeaders(String accessToken,String accountId){
  Map<String,String> h=new LinkedHashMap<>();
  h.put("Authorization","Bearer "+accessToken.trim());
  if(accountId!=null&&!accountId.isEmpty())
   h.put("ChatGPT-Account-Id",accountId);
  h.put("OpenAI-Beta","responses=experimental");
  h.put("originator","codex_cli_rs");
  return h;
 }
 static String codexChat(String accessToken,String accountId,String model,
   String system,String user)throws IOException{
  Map<String,String> h=codexHeaders(accessToken,accountId);
  h.put("Accept","text/event-stream");
  String[] r=postJsonRaw(CODEX_BASE+"/responses",
   codexRequest(model,system,user),h);
  if(!"200".equals(r[0]))throw new IOException("E_CODEX_HTTP_"+r[0]);
  return parseResponsesStream(r[1]);
 }
 static String fetchCodexModel(String accessToken,String accountId)
   throws IOException{
  HttpURLConnection c=(HttpURLConnection)
   new URL(CODEX_BASE+"/models?client_version=1.0.0").openConnection();
  c.setConnectTimeout(8000);c.setReadTimeout(20000);
  c.setRequestProperty("User-Agent","DoIt");
  for(Map.Entry<String,String> e:codexHeaders(accessToken,accountId).entrySet())
   c.setRequestProperty(e.getKey(),e.getValue());
  try{
   int code=c.getResponseCode();
   String body=readAll(code>=400?c.getErrorStream():c.getInputStream());
   if(code>=400)throw new IOException("E_CODEX_HTTP_"+code);
   return firstCodexModel(body);
  }finally{c.disconnect();}
 }
}
