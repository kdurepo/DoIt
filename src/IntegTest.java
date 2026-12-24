package dev.doit.orbit;
import java.util.*;
// Test-only: ChatGPT OAuth shaping, interactive session
// state. Fixtures live here, never in the app. Not packaged in APK.
class IntegTest{
 static void check(boolean ok,String name){
  if(!ok)throw new AssertionError(name);
  System.out.println("PASS "+name);
 }
 public static void main(String[] args)throws Exception{
  // PKCE S256 known vector (RFC 7636 appendix B).
  check(Auth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
   .equals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"),"pkce s256 vector");
  String url=Auth.authorizeUrl("urn:uuid:host-1",null,"st","nn","ch");
  check(url.startsWith(Auth.AUTHORIZE+"?")
   &&url.contains("client_id=dynamic_agent_client")
   &&url.contains("agent_name_hint=DoIt")
   &&url.contains("ext_agent_host_id=urn%3Auuid%3Ahost-1")
   &&url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback")
   &&url.contains("chatgpt.tokens.use.direct")
   &&url.contains("resource=https%3A%2F%2Fapi.openai.com%2Fv1")
   &&url.contains("code_challenge_method=S256"),"authorize url dynamic");
  String url2=Auth.authorizeUrl("urn:uuid:host-1","oaiapp_x","st","nn","ch");
  check(url2.contains("client_id=oaiapp_x")
   &&!url2.contains("agent_name_hint"),"authorize url reauth");
  Map<String,String> cb=Auth.parseQuery(
   "code=abc&state=st&client_id=oaiapp_x&scope=openid+chatgpt.tokens.use.direct");
  check("abc".equals(cb.get("code"))&&"oaiapp_x".equals(cb.get("client_id"))
   &&Auth.planGranted(cb.get("scope")),"callback parse + plan scope");
  check(!Auth.planGranted("openid profile email"),"identity scope is not plan");
  // Manual callback hand-off: full redirect URL and bare query.
  Map<String,String> manual=Auth.parseCallback(
   "http://127.0.0.1:1455/auth/callback?code=c1&state=st&client_id=oaiapp_x");
  check("c1".equals(manual.get("code"))&&"st".equals(manual.get("state"))
   &&"oaiapp_x".equals(manual.get("client_id")),"loopback callback url");
  check("c2".equals(Auth.parseCallback("code=c2&state=st2").get("code")),
   "loopback callback query");
  check(Auth.parseCallback("barecode").get("code")==null,
   "bare code has no state (rejected by finisher)");
  check(Auth.parseCallback(null).isEmpty(),"loopback callback null");
  // id_token_hint only on reauthorization with an issued client.
  String url3=Auth.authorizeUrl("urn:uuid:host-1","oaiapp_x","st","nn","ch","hint.jwt");
  check(url3.contains("id_token_hint=hint.jwt"),"reauth id_token_hint");
  String url4=Auth.authorizeUrl("urn:uuid:host-1",null,"st","nn","ch","hint.jwt");
  check(!url4.contains("id_token_hint"),"no hint on dynamic registration");
  Map<String,String> ex=Auth.exchangeForm("oaiapp_x","abc","ver");
  check("authorization_code".equals(ex.get("grant_type"))
   &&Auth.redirectUri().equals(ex.get("redirect_uri"))
   &&Auth.RESOURCE.equals(ex.get("resource")),"exchange form");
  Map<String,String> rf=Auth.refreshForm("oaiapp_x","r1");
  check("refresh_token".equals(rf.get("grant_type"))
   &&!rf.containsKey("scope"),"refresh form keeps grant");
  Map<String,String> tok=Auth.parseTokenResponse(
   "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"id_token\":\"i\","
   +"\"scope\":\"openid chatgpt.tokens.use.direct\",\"expires_in\":3600}");
  check("a".equals(tok.get("access_token"))
   &&"3600".equals(tok.get("expires_in")),"token response parse");
  // ID-token claims gate (signature verified separately on device).
  String payload=Auth.b64url(("{\"iss\":\"https://auth.openai.com\","
   +"\"aud\":\"oaiapp_x\",\"exp\":9999999999,\"nonce\":\"nn\",\"sub\":\"u1\"}")
   .getBytes("UTF-8"));
  String jwt="e30."+payload+".sig";
  check(Auth.claimsOk(Auth.jwtClaims(jwt),"oaiapp_x","nn",1000),"claims ok");
  check(!Auth.claimsOk(Auth.jwtClaims(jwt),"other","nn",1000),"claims aud gate");
  check(!Auth.claimsOk(Auth.jwtClaims(jwt),"oaiapp_x","zz",1000),"claims nonce gate");
  // Responses contract: store=false, stream=true; SSE delta assembly.
  String req=Auth.responsesRequest("m","sys","hi",100);
  check(req.contains("\"store\":false")&&req.contains("\"stream\":true")
   &&req.contains("\"instructions\":\"sys\""),"responses request contract");
  String sse="data: {\"type\":\"response.output_text.delta\",\"delta\":\"{\\\"a\\\":\"}\n"
   +"data: {\"type\":\"response.output_text.delta\",\"delta\":\"1}\"}\n"
   +"data: {\"type\":\"response.completed\",\"response\":{}}\n";
  check(Auth.parseResponsesStream(sse).equals("{\"a\":1}"),"responses sse deltas");
  boolean incomplete=false;
  try{Auth.parseResponsesStream(
   "data: {\"type\":\"response.output_text.delta\",\"delta\":\"x\"}\n");}
  catch(Exception e){incomplete=true;}
  check(incomplete,"responses incomplete rejected");
  check("gpt-x".equals(Auth.firstModelId(
   "{\"models\":[{\"id\":\"gpt-x\"}]}")),"model catalog models[]");
  check("gpt-y".equals(Auth.firstModelId(
   "{\"data\":[{\"id\":\"gpt-y\"}]}")),"model catalog data[]");
  // Interactive session: a model-made board surface keeps state in
  // dataModel; button actions return as the next request text.
  A2ui.Surface sf=new A2ui.Surface();
  ArrayList<Map<String,Object>> msgs=A2ui.extract(
   "{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"main\","
   +"\"dataModel\":{\"score\":120,\"turn\":3},\"components\":["
   +"{\"id\":\"root\",\"component\":\"Column\",\"children\":[\"t\",\"row\"]},"
   +"{\"id\":\"t\",\"component\":\"Text\",\"text\":\"점수 120\"},"
   +"{\"id\":\"row\",\"component\":\"Row\",\"children\":[\"b1\",\"b2\"]},"
   +"{\"id\":\"b1\",\"component\":\"Button\",\"child\":\"b1t\","
   +"\"action\":{\"event\":{\"userMessage\":\"왼쪽 칸 선택, 점수 120에서 계속\"}}},"
   +"{\"id\":\"b1t\",\"component\":\"Text\",\"text\":\"←\"},"
   +"{\"id\":\"b2\",\"component\":\"Button\",\"child\":\"b2t\","
   +"\"action\":{\"event\":{\"userMessage\":\"오른쪽 칸 선택, 점수 120에서 계속\"}}},"
   +"{\"id\":\"b2t\",\"component\":\"Text\",\"text\":\"→\"}]}}");
  for(Map<String,Object> m:msgs)sf.apply(m);
  check(sf.created&&sf.valid(),"interactive board surface valid");
  check(sf.actionIntent(sf.comps.get("b1")).contains("점수 120"),
   "button action carries state");
  check(Json.stringify(sf.data).contains("120"),"state kept in dataModel");
  // Contract carries the interactive rule, no domain tool added.
  check(Dyn.contract().contains("Interactive turn-based"),
   "contract interactive rule");
  for(String[] t:Dyn.REGISTRY)
   check(!t[0].equals("game")&&!t[0].equals("weather")
    &&!t[0].equals("quote"),"no domain tool "+t[0]);
  System.out.println("IntegTest ALL PASS");
 }
}
