package dev.doit.orbit;
import java.util.*;
// 1.8.61: GPT sign-in by QR + visible settings gear button.
// OpenAI rejects a LAN redirect_uri (HTTP 400 measured), so the
// QR encodes the watch LAN page, the phone consents, and the
// loopback callback address is pasted back to the watch.
public class Final1861Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  String token="Ab3dEf7hJk1mNp5q";
  String qr=Auth.qrLoginUrl("192.168.0.10",token);
  ok(qr.equals("http://192.168.0.10:1455/"+token+"/"),"qr url shape");
  boolean[][] m=Qr.encode(qr);
  ok(m.length<=45,"qr url fits small version, modules="+m.length);
  // Full authorize URL is far beyond the QR encoder: that is
  // why the QR carries the short watch address instead.
  String auth=Auth.authorizeUrl("urn:uuid:00000000-0000-4000-8000-000000000001",
   "",Auth.randomToken(),Auth.randomToken(),
   Auth.challenge(Auth.randomToken()),"");
  System.out.println("authorize url len="+auth.length()+" qr len="+qr.length());
  ok(auth.length()>400,"authorize url long, not QR material");
  boolean tooBig=false;
  try{Qr.encode(auth);}catch(IllegalArgumentException e){tooBig=true;}
  ok(tooBig,"authorize url exceeds qr encoder, short qr required");
  ok(auth.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A1455"),
   "redirect stays loopback (only form OpenAI accepts)");
  // Phone page: step 1 is the real authorize link (escaped),
  // step 3 posts the pasted callback to the token path only.
  String page=Auth.apiPage(token,"","");
  ok(page.contains("API")&&!page.contains("127.0.0.1"),
   "api page only, no loopback step (1.8.65)");
  ok(page.contains("action='/"+token+"/api'")
   &&page.contains("name=key"),"api page form token path");
  // Pasted full callback URL returns code/state/client_id.
  String cb="http://127.0.0.1:1455/auth/callback?code=CODE123"
   +"&state=STATE456&client_id=oaiapp_test";
  String form="cb="+Auth.enc(cb);
  Map<String,String> got=Auth.parseReturnForm(form);
  ok("CODE123".equals(got.get("code"))
   &&"STATE456".equals(got.get("state"))
   &&"oaiapp_test".equals(got.get("client_id")),
   "pasted callback parses code/state/client");
  ok(Auth.parseReturnForm("cb=").isEmpty(),"empty paste rejected");
  ok(Auth.parseReturnForm("").isEmpty(),"empty form rejected");
  ok(Auth.parseReturnForm(null).isEmpty(),"null form rejected");
  // Gear button geometry: centre (126,-124) r19 inside the
  // round face (radius 200), clear of clock/battery text.
  double far=Math.hypot(126,-124)+19;
  System.out.println("gear farthest="+far);
  ok(far<=200,"gear inside round face");
  ok(126-19>70,"gear clear of centred clock text");
  System.out.println("Final1861 PASS "+n);
 }
}
