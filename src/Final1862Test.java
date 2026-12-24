package dev.doit.orbit;
import java.util.*;
// 1.8.62: API key restored as alternative to ChatGPT sign-in,
// either alone enough. One QR page on the phone carries both:
// ChatGPT consent, or paste base/model/key and submit to finish
// immediately (no 127.0.0.1 callback involved in the API path).
public class Final1862Test{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 public static void main(String[] a)throws Exception{
  // Base normalization.
  ok(Llm.effectiveBase("").equals("https://api.openai.com/v1"),
   "empty base = public OpenAI base");
  ok(Llm.effectiveBase("example.com/v1/").equals("https://example.com/v1"),
   "scheme added, slash stripped");
  ok(Llm.effectiveBase("https://x.test/v1/chat/completions")
   .equals("https://x.test/v1"),"pasted completions suffix stripped");
  // Either alone enough; most recently configured wins.
  ok(Llm.preferred("",true,false).equals("api"),"api alone runs");
  ok(Llm.preferred("",false,true).equals("gpt"),"gpt alone runs");
  ok(Llm.preferred("api",true,true).equals("api"),"last configured api wins");
  ok(Llm.preferred("gpt",true,true).equals("gpt"),"last configured gpt wins");
  ok(Llm.preferred("api",false,true).equals("gpt"),
   "preferred missing falls back to configured");
  ok(Llm.preferred("",false,false).equals("none"),"neither = none");
  ok(!Llm.configured("  ")&&Llm.configured("k"),"configured needs key");
  // Phone API form parsing.
  String form="base="+Auth.enc("https://x.test/v1/")
   +"&model="+Auth.enc("m-1")+"&key="+Auth.enc("  secret-key  ");
  Map<String,String> cfg=Llm.parseApiForm(form);
  ok(cfg!=null&&cfg.get("base").equals("https://x.test/v1")
   &&cfg.get("model").equals("m-1")&&cfg.get("key").equals("secret-key"),
   "api form parses base/model/key trimmed");
  ok(Llm.parseApiForm("base=x&key=")==null,"empty key rejected");
  ok(Llm.parseApiForm("")==null&&Llm.parseApiForm(null)==null,
   "empty form rejected");
  Map<String,String> bare=Llm.parseApiForm("key=abc");
  ok(bare.get("base").equals(Llm.BASE)&&bare.get("model").isEmpty(),
   "key only: default base, model discovered later");
  // Request/response shaping.
  String req=Llm.buildRequest("m-1","sys","hi",100);
  ok(req.contains("\"model\":\"m-1\"")&&req.contains("\"role\":\"system\"")
   &&req.contains("\"max_tokens\":100"),"chat request shape");
  String resp="{\"choices\":[{\"message\":{\"content\":\"hello\"}}]}";
  ok(Llm.parseResponse(resp).equals("hello"),"chat response parses");
  boolean err=false;
  try{Llm.parseResponse("{\"error\":{\"message\":\"x\"}}");}
  catch(Exception e){err=true;}
  ok(err,"api error response rejected");
  // One QR page carries both paths; key never prefilled.
  String page=Auth.apiPage("tok123","https://x.test/v1","m-1");
  ok(!page.contains("GPT")&&!page.contains("/return"),
   "page is API only (1.8.65)");
  ok(page.contains("action='/tok123/api'")&&page.contains("name=key")
   &&page.contains("type=password"),"page has API key form");
  ok(page.contains("value='https://x.test/v1'")
   &&page.contains("value='m-1'"),"saved base/model prefilled");
  ok(!page.contains("secret-key"),"key never rendered in page");
  System.out.println("Final1862 PASS "+n);
 }
}
