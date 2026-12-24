package dev.doit.orbit;
import java.util.*;
// 1.8.63: Codex device-code login as third remote path. Watch
// shows short code + QR, phone enters code, watch polls and
// finishes alone; inference via Codex backend Responses.
public class Final1863Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 static String jwt(String payloadJson)throws Exception{
  return Auth.b64url("{\"alg\":\"none\"}".getBytes("UTF-8"))+"."
   +Auth.b64url(payloadJson.getBytes("UTF-8"))+".x";}
 public static void main(String[] a)throws Exception{
  // User-code request/response shaping.
  ok(Auth.deviceUserCodeRequest().contains(Auth.DEVICE_CLIENT),
   "usercode request carries client id");
  Map<String,String> g=Auth.parseDeviceUserCode(
   "{\"device_auth_id\":\"d1\",\"user_code\":\"ABCD-EFGHI\",\"interval\":\"5\"}");
  ok(g.get("device_auth_id").equals("d1")
   &&g.get("user_code").equals("ABCD-EFGHI")
   &&g.get("interval").equals("5"),"usercode parses, string interval");
  Map<String,String> alias=Auth.parseDeviceUserCode(
   "{\"device_auth_id\":\"d2\",\"usercode\":\"WXYZ-12345\",\"interval\":9999}");
  ok(alias.get("user_code").equals("WXYZ-12345")
   &&alias.get("interval").equals("60"),"usercode alias + interval clamped");
  boolean bad=false;
  try{Auth.parseDeviceUserCode("{\"interval\":5}");}
  catch(Exception e){bad=true;}
  ok(bad,"missing code rejected");
  // Poll shaping: pending handled by status in network layer;
  // grant body must carry code + verifier.
  ok(Auth.devicePollRequest("d1","ABCD-EFGHI").contains("device_auth_id")
   &&Auth.devicePollRequest("d1","ABCD-EFGHI").contains("ABCD-EFGHI"),
   "poll request carries both fields");
  Map<String,String> grant=Auth.parseDevicePoll(
   "{\"authorization_code\":\"ac\",\"code_verifier\":\"cv\"}");
  ok(grant!=null&&grant.get("authorization_code").equals("ac")
   &&grant.get("code_verifier").equals("cv"),"poll grant parses");
  ok(Auth.parseDevicePoll("{}")==null
   &&Auth.parseDevicePoll("not json")==null,"empty poll = not granted");
  // Exchange + refresh shaping.
  Map<String,String> form=Auth.deviceExchangeForm("ac","cv");
  ok(form.get("grant_type").equals("authorization_code")
   &&form.get("redirect_uri").equals(Auth.DEVICE_REDIRECT)
   &&form.get("client_id").equals(Auth.DEVICE_CLIENT),
   "exchange form shape");
  ok(Auth.deviceRefreshRequest("r1").contains("\"refresh_token\":\"r1\""),
   "refresh request shape");
  // Account id + expiry from JWT claims (fixture tokens only).
  String id=jwt("{\"exp\":2000000000,\"https://api.openai.com/auth\":"
   +"{\"chatgpt_account_id\":\"acc-1\"}}");
  ok(Auth.accountId(id).equals("acc-1"),"account id from auth claim");
  ok(Auth.accountId(jwt("{}")).isEmpty()&&Auth.accountId(null).isEmpty(),
   "missing account claim = empty");
  ok(Auth.jwtExpMs(id)==2000000000000L,"jwt exp to ms");
  // Codex backend request shape: structured input, stream, no
  // temperature/max tokens (rejected there).
  String req=Auth.codexRequest("m-1","sys","hi");
  ok(req.contains("\"instructions\":\"sys\"")
   &&req.contains("\"type\":\"input_text\"")
   &&req.contains("\"stream\":true")&&req.contains("\"store\":false"),
   "codex request shape");
  ok(!req.contains("temperature")&&!req.contains("max_output_tokens")
   &&!req.contains("max_tokens"),"codex request omits rejected fields");
  Map<String,String> h=Auth.codexHeaders("tok","acc-1");
  ok(h.get("Authorization").equals("Bearer tok")
   &&h.get("ChatGPT-Account-Id").equals("acc-1")
   &&h.get("originator").equals("codex_cli_rs"),"codex headers, codex originator");
  ok(!Auth.codexHeaders("tok","").containsKey("ChatGPT-Account-Id"),
   "account header omitted when unknown");
  // Model catalog: first listed slug, hidden skipped.
  ok(Auth.firstCodexModel("{\"models\":[{\"slug\":\"hidden-1\","
   +"\"visibility\":\"hide\"},{\"slug\":\"m-2\",\"visibility\":\"list\"}]}")
   .equals("m-2"),"codex model skips hidden");
  ok(Auth.firstCodexModel("{\"models\":[]}")==null,"empty catalog = null");
  // Three-path preference: any one alone, last configured wins.
  ok(Llm.preferred("",false,false,true).equals("code"),"code alone runs");
  ok(Llm.preferred("code",true,true,true).equals("code"),
   "last configured code wins");
  ok(Llm.preferred("api",true,false,true).equals("api"),
   "last configured api still wins");
  ok(Llm.preferred("code",true,false,false).equals("api"),
   "preferred missing falls back");
  String[] order=Llm.remoteOrder("code",true,true,true);
  ok(order.length==3&&order[0].equals("code"),"fallback order code first");
  ok(Llm.preferred("",false,false,false).equals("none"),"none = none");
  // QR target is the short verification page, code shown as text.
  ok(Auth.DEVICE_VERIFY.equals("https://auth.openai.com/codex/device")
   &&Auth.DEVICE_TTL_MS==900000L,"verify page + 15min ttl");
  System.out.println("Final1863 PASS "+n);
 }
}
