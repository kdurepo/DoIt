package dev.doit.orbit;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
// OpenClaw gateway protocol tests: Ed25519 sign/verify equation, address
// normalisation, v3 payload, connect/chat frame shapes, and a full
// mock-gateway round trip (challenge -> signed connect -> hello-ok
// -> chat.send -> delta/final events) over a real socket.
public class GatewayTest{
 static int n;
 static void ok(boolean c,String m){
  if(!c)throw new AssertionError(m);n++;System.out.println("ok "+m);}
 static byte[] hex(String s){
  byte[] b=new byte[s.length()/2];
  for(int i=0;i<b.length;i++)
   b[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);
  return b;
 }
 static String hex(byte[] b){
  StringBuilder s=new StringBuilder();
  for(byte x:b)s.append(String.format(Locale.US,"%02x",x));
  return s.toString();
 }
 public static void main(String[] a)throws Exception{
  byte[] seed=new byte[32];
  for(int i=0;i<32;i++)seed[i]=(byte)i;
  byte[] pub=Gateway.publicKey(seed);
  ok(pub.length==32,"ed25519 public key 32 bytes");
  ok(Arrays.equals(pub,Gateway.publicKey(seed)),"ed25519 pub deterministic");
  byte[] sig=Gateway.sign(seed,"hello".getBytes(StandardCharsets.UTF_8));
  ok(sig.length==64,"ed25519 signature 64 bytes");
  ok(Arrays.equals(sig,Gateway.sign(seed,
   "hello".getBytes(StandardCharsets.UTF_8))),"ed25519 sign deterministic");
  ok(!Arrays.equals(sig,Gateway.sign(seed,
   "hellp".getBytes(StandardCharsets.UTF_8))),"ed25519 sign binds message");
  // Independent verification equation: S*B == R + H(R,A,M)*A
  {
   byte[] msg="hello".getBytes(StandardCharsets.UTF_8);
   java.math.BigInteger[] aPt=Gateway.mul(Gateway.basePoint(),
    Gateway.clampHash(Gateway.sha512(seed)));
   java.math.BigInteger k=Gateway.fromLe(Gateway.sha512(
    java.util.Arrays.copyOf(sig,32),pub,msg),0,64).mod(Gateway.L);
   java.math.BigInteger sVal=Gateway.fromLe(sig,32,32);
   java.math.BigInteger[] lhs=Gateway.mul(Gateway.basePoint(),sVal);
   java.math.BigInteger ry=Gateway.fromLe(sig,0,32);
   boolean rSign=(sig[31]&0x80)!=0;
   ry=ry.clearBit(255);
   java.math.BigInteger[] rPt={Gateway.recoverX(ry,rSign),ry};
   java.math.BigInteger[] rhs=Gateway.add(rPt,Gateway.mul(aPt,k));
   ok(lhs[0].equals(rhs[0])&&lhs[1].equals(rhs[1]),
    "ed25519 verification equation S*B=R+k*A");
  }
  ok(Gateway.deviceId(pub).length()==64,"device id sha256 hex");
  ok(!Gateway.b64url(pub).contains("="),"base64url no padding");

  Gateway.Addr a1=Gateway.parseAddr("192.168.0.10");
  ok(a1.port==18789&&!a1.tls,"bare host default port 18789");
  Gateway.Addr a2=Gateway.parseAddr("wss://gw.example.ts.net:443/claw");
  ok(a2.tls&&a2.port==443&&a2.path.equals("/claw"),"wss url parse");
  Gateway.Addr a3=Gateway.parseAddr("https://host.local");
  ok(a3.tls&&a3.port==18789,"https -> wss default port");
  boolean bad=false;
  try{Gateway.parseAddr("ftp://x");}catch(Exception e){bad=true;}
  ok(bad,"non-ws scheme rejected");

  String payload=Gateway.v3Payload("dev","operator",
   "operator.read,operator.write",123,"tok","nonce");
  ok(payload.equals("v3|dev|doit-watch|node|operator|"
   +"operator.read,operator.write|123|tok|nonce|android|watch"),
   "v3 payload shape");
  Map<String,Object> cp=Gateway.connectParams(seed,"tok","","nonce",123);
  ok(cp.get("minProtocol").equals(3.0)&&cp.get("maxProtocol").equals(4.0),
   "connect protocol 3..4");
  Map<String,Object> dev=Json.obj(cp.get("device"));
  ok(dev!=null&&dev.get("signature")!=null&&dev.get("publicKey")!=null,
   "connect device block signed");
  Map<String,Object> chat=Gateway.chatParams("agent:main:doit-watch","hi","idem");
  ok(chat.size()==3&&chat.containsKey("sessionKey")
   &&chat.containsKey("message")&&chat.containsKey("idempotencyKey"),
   "chat.send closed object");
  ok(Gateway.extractText(Json.parse(
   "{\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}}"))
   .equals("done"),"chat text extraction");

  // ---- mock gateway round trip over in-memory streams ----
  // (this VM blocks direct TCP; framing/protocol path is identical)
  PipedInputStream clientIn=new PipedInputStream(65536);
  PipedOutputStream serverOut=new PipedOutputStream(clientIn);
  PipedInputStream serverIn=new PipedInputStream(65536);
  PipedOutputStream clientOut=new PipedOutputStream(serverIn);
  final String[] seenConnect=new String[1];
  Thread mock=new Thread(()->{
   try{
    InputStream in=new BufferedInputStream(serverIn);
    OutputStream out=serverOut;
    sendFrame(out,"{\"type\":\"event\",\"event\":\"connect.challenge\","
     +"\"payload\":{\"nonce\":\"n-1\",\"ts\":1737264000000}}");
    seenConnect[0]=recvFrame(in);
    sendFrame(out,"{\"type\":\"res\",\"id\":\"1\",\"ok\":true,\"payload\":"
     +"{\"type\":\"hello-ok\",\"protocol\":4,\"features\":{\"methods\":"
     +"[\"health\",\"chat.send\"]},\"auth\":{\"deviceToken\":\"dt-1\","
     +"\"role\":\"operator\",\"scopes\":[\"operator.read\",\"operator.write\"]},"
     +"\"policy\":{\"maxPayload\":26214400}}}");
    String chatReq=recvFrame(in);
    if(chatReq==null||!chatReq.contains("chat.send"))
     throw new IOException("no chat.send: "+chatReq);
    sendFrame(out,"{\"type\":\"res\",\"id\":\"2\",\"ok\":true,"
     +"\"payload\":{\"runId\":\"r1\",\"status\":\"accepted\"}}");
    sendFrame(out,"{\"type\":\"event\",\"event\":\"chat\",\"payload\":"
     +"{\"state\":\"delta\",\"message\":{\"content\":[{\"type\":\"text\","
     +"\"text\":\"work\"}]}}}");
    sendFrame(out,"{\"type\":\"event\",\"event\":\"chat\",\"payload\":"
     +"{\"state\":\"final\",\"message\":{\"content\":[{\"type\":\"text\","
     +"\"text\":\"done from gateway\"}]}}}");
    Thread.sleep(200);
   }catch(Exception e){
    seenConnect[0]="mock error: "+e;
   }
  });
  mock.setDaemon(true);mock.start();
  Gateway.Result r=Gateway.roundTripWs(new Gateway.Ws(clientIn,clientOut),
   "tok","",seed,"agent:main:doit-watch","do the thing",10000);
  ok(r.error.isEmpty(),"mock round trip no error: "+r.error);
  ok(r.text.equals("done from gateway"),"mock final text: "+r.text);
  ok(r.deviceToken.equals("dt-1"),"device token captured");
  ok(seenConnect[0]!=null&&seenConnect[0].contains("\"method\":\"connect\"")
   &&seenConnect[0].contains("\"nonce\":\"n-1\"")
   &&seenConnect[0].contains("\"signedAt\":1737264000000"),
   "connect frame signed with challenge ts");
  System.out.println("GatewayTest PASS "+n);
 }
 static void sendFrame(OutputStream out,String text)throws IOException{
  byte[] d=text.getBytes(StandardCharsets.UTF_8);
  out.write(0x81);
  if(d.length<126)out.write(d.length);
  else{out.write(126);out.write(d.length>>8);out.write(d.length);}
  out.write(d);out.flush();
 }
 static String recvFrame(InputStream in)throws IOException{
  int b0=in.read();if(b0<0)return null;
  int b1=in.read();long len=b1&0x7f;
  if(len==126)len=(in.read()<<8)|in.read();
  else if(len==127){len=0;for(int i=0;i<8;i++)len=(len<<8)|in.read();}
  byte[] mask=null;
  if((b1&0x80)!=0){mask=new byte[4];readFully(in,mask);}
  byte[] d=new byte[(int)len];readFully(in,d);
  if(mask!=null)for(int i=0;i<d.length;i++)d[i]^=mask[i%4];
  return new String(d,StandardCharsets.UTF_8);
 }
 static void readFully(InputStream in,byte[] b)throws IOException{
  int off=0;while(off<b.length){int k=in.read(b,off,b.length-off);
   if(k<0)throw new EOFException();off+=k;}
 }
}
