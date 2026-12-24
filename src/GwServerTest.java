package dev.doit.orbit;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
// Watch-as-gateway tests: a simulated phone (node + operator) over
// in-memory streams, same framing as the socket path. Covers setup
// code bootstrap, signature verification, device-token reconnect,
// shared-token pairing approval, scope gates, chat.send final event,
// idempotency, token revoke, and QR structure.
public class GwServerTest{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 static final class Phone{
  final PipedInputStream in;final PipedOutputStream out;
  final byte[] seed;String nonce;
  Phone(GwServer srv,byte[] seed)throws Exception{
   this.seed=seed;
   PipedInputStream srvIn=new PipedInputStream(65536);
   out=new PipedOutputStream(srvIn);
   PipedInputStream phoneIn=new PipedInputStream(65536);
   PipedOutputStream srvOut=new PipedOutputStream(phoneIn);
   in=phoneIn;
   Thread t=new Thread(()->srv.handle(srv.new Conn(srvIn,srvOut,"192.168.0.20")));
   t.setDaemon(true);t.start();
   Map<String,Object> ch=recv();
   ok("connect.challenge".equals(Json.str(ch.get("event"))),
    "gateway sends connect.challenge first");
   nonce=Json.str(Json.obj(ch.get("payload")).get("nonce"));
  }
  void sendFrame(String text)throws Exception{
   byte[] data=text.getBytes(StandardCharsets.UTF_8);
   ByteArrayOutputStream f=new ByteArrayOutputStream();
   f.write(0x81);
   byte[] mask={1,2,3,4};
   if(data.length<126)f.write(0x80|data.length);
   else{f.write(0x80|126);f.write(data.length>>8);f.write(data.length);}
   f.write(mask);
   for(int i=0;i<data.length;i++)f.write(data[i]^mask[i%4]);
   out.write(f.toByteArray());out.flush();
  }
  Map<String,Object> recv()throws Exception{
   ByteArrayOutputStream msg=new ByteArrayOutputStream();
   while(true){
    int b0=in.read();if(b0<0)throw new IOException("closed");
    int b1=in.read();
    boolean fin=(b0&0x80)!=0;int op=b0&0x0f;
    long len=b1&0x7f;
    if(len==126)len=(in.read()<<8)|in.read();
    else if(len==127){len=0;for(int i=0;i<8;i++)len=(len<<8)|in.read();}
    byte[] data=new byte[(int)len];
    int off=0;while(off<data.length)off+=in.read(data,off,data.length-off);
    if(op==1||op==0){msg.write(data);if(fin)break;}
   }
   return Json.obj(Json.parse(msg.toString("UTF-8")));
  }
  Map<String,Object> connect(String role,String[] scopes,
      Map<String,Object> auth,String signToken)throws Exception{
   byte[] pub=Gateway.publicKey(seed);
   String devId=Gateway.deviceId(pub);
   long signedAt=System.currentTimeMillis();
   String payload="v3|"+devId+"|openclaw-android|node|"+role+"|"
    +String.join(",",scopes)+"|"+signedAt+"|"+signToken+"|"+nonce
    +"|android|phone";
   LinkedHashMap<String,Object> device=new LinkedHashMap<>();
   device.put("id",devId);device.put("publicKey",Gateway.b64url(pub));
   device.put("signature",Gateway.b64url(Gateway.sign(seed,
    payload.getBytes(StandardCharsets.UTF_8))));
   device.put("signedAt",(double)signedAt);device.put("nonce",nonce);
   LinkedHashMap<String,Object> client=new LinkedHashMap<>();
   client.put("id","openclaw-android");client.put("version","1.0");
   client.put("platform","android");client.put("mode","node");
   client.put("deviceFamily","phone");
   LinkedHashMap<String,Object> p=new LinkedHashMap<>();
   p.put("minProtocol",3.0);p.put("maxProtocol",4.0);
   p.put("client",client);p.put("role",role);
   p.put("scopes",Arrays.asList(scopes));
   p.put("caps",Arrays.asList("camera","location"));
   p.put("commands",Arrays.asList("camera.snap","location.get"));
   p.put("permissions",new LinkedHashMap<>());
   if(auth!=null)p.put("auth",auth);
   p.put("device",device);
   sendFrame(Json.stringify(Gateway.req("1","connect",p)));
   // skip presence/tick events until res
   while(true){
    Map<String,Object> m=recv();
    if("res".equals(Json.str(m.get("type"))))return m;
   }
  }
  Map<String,Object> rpc(String id,String method,
      Map<String,Object> params)throws Exception{
   sendFrame(Json.stringify(Gateway.req(id,method,params)));
   while(true){
    Map<String,Object> m=recv();
    if("res".equals(Json.str(m.get("type")))
     &&id.equals(Json.str(m.get("id"))))return m;
    if("event".equals(Json.str(m.get("type")))
     &&"chat".equals(Json.str(m.get("event"))))lastChat=m;
   }
  }
  Map<String,Object> lastChat;
  Map<String,Object> waitChatFinal()throws Exception{
   if(lastChat!=null&&"final".equals(Json.str(
     Json.obj(lastChat.get("payload")).get("state"))))return lastChat;
   while(true){
    Map<String,Object> m=recv();
    if("event".equals(Json.str(m.get("type")))
     &&"chat".equals(Json.str(m.get("event")))){
     lastChat=m;
     if("final".equals(Json.str(
       Json.obj(m.get("payload")).get("state"))))return m;
    }
   }
  }
  void close(){try{out.close();}catch(Exception ignored){}}
 }
 static Map<String,Object> map(Object... kv){
  LinkedHashMap<String,Object> m=new LinkedHashMap<>();
  for(int i=0;i+1<kv.length;i+=2)m.put(String.valueOf(kv[i]),kv[i+1]);
  return m;
 }
 public static void main(String[] a)throws Exception{
  final String[] saved={""};
  GwServer srv=new GwServer(new GwServer.Store(){
   public String load(){return saved[0];}
   public void save(String json){saved[0]=json;}
  },new GwServer.Agent(){
   public String chat(String s,String m){return "reply: "+m;}
   public void abort(String s){}
  },null);
  srv.running=true;srv.startedAt=System.currentTimeMillis();

  // setup code shape
  String code=srv.newSetupCode(Arrays.asList(
   "ws://192.168.0.10:18789/"));
  Map<String,Object> payload=Json.obj(Json.parse(new String(
   Base64.getUrlDecoder().decode(code),StandardCharsets.UTF_8)));
  ok(payload!=null&&Json.str(payload.get("url")).contains("18789")
   &&!Json.str(payload.get("bootstrapToken")).isEmpty(),
   "setup code = base64url {url,bootstrapToken}");
  String boot=Json.str(payload.get("bootstrapToken"));

  byte[] seed=new byte[32];for(int i=0;i<32;i++)seed[i]=(byte)(i+7);

  // phone node bootstrap connect
  Phone phone=new Phone(srv,seed);
  Map<String,Object> hello=phone.connect("node",new String[0],
   map("bootstrapToken",boot),boot);
  ok(Boolean.TRUE.equals(hello.get("ok")),"bootstrap node connect ok");
  Map<String,Object> hp=Json.obj(hello.get("payload"));
  ok("hello-ok".equals(Json.str(hp.get("type")))
   &&hp.get("protocol").equals(4.0),"hello-ok protocol 4");
  Map<String,Object> auth=Json.obj(hp.get("auth"));
  String nodeToken=Json.str(auth.get("deviceToken"));
  ok(!nodeToken.isEmpty(),"node deviceToken issued");
  List<?> extra=(List<?>)auth.get("deviceTokens");
  ok(extra!=null&&extra.size()==1,"bounded operator handoff token");
  Map<String,Object> opTok=Json.obj(extra.get(0));
  String operatorToken=Json.str(opTok.get("deviceToken"));
  List<String> opScopes=GwServer.strList(opTok.get("scopes"));
  ok(opScopes.contains("operator.write")
   &&!opScopes.contains("operator.admin")
   &&!opScopes.contains("operator.pairing"),
   "operator handoff bounded (no admin/pairing)");
  ok(!saved[0].contains(nodeToken)&&!saved[0].contains(operatorToken),
   "tokens stored hashed only");

  // bootstrap is single-use
  Phone again=new Phone(srv,seed);
  Map<String,Object> reuse=again.connect("node",new String[0],
   map("bootstrapToken",boot),boot);
  ok(!Boolean.TRUE.equals(reuse.get("ok")),"bootstrap token single-use");
  again.close();

  // node scope gate: chat.send refused for node role
  Map<String,Object> denied=phone.rpc("2","chat.send",
   Gateway.chatParams("agent:main:main","hi","i1"));
  ok(!Boolean.TRUE.equals(denied.get("ok")),"node cannot chat.send");
  Map<String,Object> health=phone.rpc("3","health",null);
  ok(Boolean.TRUE.equals(health.get("ok")),"node health ok");
  phone.close();Thread.sleep(150);

  // operator reconnect with device token -> chat round trip
  Phone op=new Phone(srv,seed);
  Map<String,Object> hello2=op.connect("operator",
   new String[]{"operator.read","operator.write"},
   map("deviceToken",operatorToken),operatorToken);
  ok(Boolean.TRUE.equals(hello2.get("ok")),
   "operator device-token reconnect ok");
  Map<String,Object> ack=op.rpc("2","chat.send",
   Gateway.chatParams("agent:main:main","hello watch","idem-1"));
  ok(Boolean.TRUE.equals(ack.get("ok")),"chat.send accepted");
  Map<String,Object> fin=op.waitChatFinal();
  String text=Gateway.extractText(Json.obj(fin.get("payload")));
  ok(text.equals("reply: hello watch"),"chat final event reply");
  Map<String,Object> dup=op.rpc("3","chat.send",
   Gateway.chatParams("agent:main:main","hello watch","idem-1"));
  ok(Json.str(Json.obj(dup.get("payload")).get("runId")).equals(
   Json.str(Json.obj(ack.get("payload")).get("runId"))),
   "idempotency key dedupes");
  Map<String,Object> hist=op.rpc("4","chat.history",
   map("sessionKey","agent:main:main"));
  ok(Boolean.TRUE.equals(hist.get("ok"))
   &&Json.stringify(hist.get("payload")).contains("hello watch"),
   "chat.history stored");
  Map<String,Object> nodes=op.rpc("5","node.list",null);
  ok(Boolean.TRUE.equals(nodes.get("ok"))
   &&Json.stringify(nodes.get("payload")).contains("camera.snap"),
   "node.list shows paired phone caps/commands");
  Map<String,Object> pairList=op.rpc("6","device.pair.list",null);
  ok(!Boolean.TRUE.equals(pairList.get("ok")),
   "bounded operator cannot list pairing (no operator.pairing)");
  Map<String,Object> unknown=op.rpc("7","config.set",map());
  ok(!Boolean.TRUE.equals(unknown.get("ok")),
   "unsupported method refused honestly");
  op.close();Thread.sleep(150);

  // shared token + on-watch approval path (new device)
  String shared=srv.ensureSharedToken("");
  byte[] seed2=new byte[32];for(int i=0;i<32;i++)seed2[i]=(byte)(i+99);
  Phone p2=new Phone(srv,seed2);
  Map<String,Object> pend=p2.connect("operator",
   new String[]{"operator.read","operator.write"},
   map("token",shared),shared);
  ok(!Boolean.TRUE.equals(pend.get("ok")),"shared token needs approval");
  Map<String,Object> err=Json.obj(pend.get("error"));
  ok("PAIRING_REQUIRED".equals(Json.str(err.get("code"))),
   "PAIRING_REQUIRED with wait_then_retry");
  String requestId=Json.str(Json.obj(err.get("details")).get("requestId"));
  ok(!requestId.isEmpty(),"pairing requestId issued");
  p2.close();Thread.sleep(150);
  ok(srv.pairingResolve(requestId,true),"watch approves pairing");
  Phone p3=new Phone(srv,seed2);
  Map<String,Object> hello3=p3.connect("operator",
   new String[]{"operator.read","operator.write"},
   map("token",shared),shared);
  ok(Boolean.TRUE.equals(hello3.get("ok")),"approved device connects");
  String tok3=Json.str(Json.obj(Json.obj(hello3.get("payload"))
   .get("auth")).get("deviceToken"));
  ok(!tok3.isEmpty(),"approved device gets deviceToken");
  p3.close();Thread.sleep(150);

  // bad signature refused
  Phone bad=new Phone(srv,seed2);
  Map<String,Object> badRes=bad.connect("operator",
   new String[]{"operator.read"},map("deviceToken",tok3),"wrong-token");
  ok(!Boolean.TRUE.equals(badRes.get("ok")),"bad signature refused");
  bad.close();

  // revoke kills device token
  String dev2=Gateway.deviceId(Gateway.publicKey(seed2));
  ok(srv.pairingRemove(dev2,"operator"),"pairing remove");
  Phone p4=new Phone(srv,seed2);
  Map<String,Object> revoked=p4.connect("operator",
   new String[]{"operator.read"},map("deviceToken",tok3),tok3);
  ok(!Boolean.TRUE.equals(revoked.get("ok")),"revoked token refused");
  p4.close();

  // no auth refused
  Phone anon=new Phone(srv,seed2);
  Map<String,Object> anonRes=anon.connect("operator",
   new String[]{"operator.read"},null,"");
  ok(!Boolean.TRUE.equals(anonRes.get("ok")),"anonymous refused");
  anon.close();

  // QR structure
  boolean[][] qr=Qr.encode(code);
  ok(qr.length>=29&&qr[0][0]&&qr[0][6]&&qr[6][0]&&!qr[1][1],
   "QR finder patterns");
  ok(qr.length%4==1,"QR size 4v+17");

  System.out.println("GwServerTest PASS "+n);
 }
}
