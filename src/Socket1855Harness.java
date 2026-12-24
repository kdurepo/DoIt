package dev.doit.orbit;
import java.util.*;
// Test harness: live GwServer on an ephemeral port for
// socket1855.py (real TCP from a Python client; Java client
// sockets are blocked by this VM's egress policy).
public class Socket1855Harness{
 public static void main(String[] args)throws Exception{
  final String[] saved={""};
  GwServer srv=new GwServer(new GwServer.Store(){
   public String load(){return saved[0];}
   public void save(String j){saved[0]=j;}},
   new GwServer.Agent(){
    public String chat(String k,String m)throws Exception{
     throw new Exception("boom-1855");}
    public void abort(String k){}},
   null);
  if(!srv.start(0)){System.out.println("FAIL start");return;}
  String code=srv.newSetupCode(Arrays.asList(
   "ws://192.168.0.20:18789/","ws://10.0.0.5:18789/",
   "ws://172.16.0.9:18789/"));
  System.out.println("CODE "+code);
  System.out.println("READY "+srv.server.getLocalPort());
  System.out.flush();
  Thread.sleep(120000);
 }
}
