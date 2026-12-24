package dev.doit.orbit;
public class SatLinkTest{
 static int n;static void ok(boolean c,String m){n++;if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  ok(SatLink.pick(new boolean[]{true,false,false,false,false}).equals("net"),"net first");
  ok(SatLink.pick(new boolean[]{false,true,false,false,false}).equals("gateway"),"gateway");
  ok(SatLink.pick(new boolean[]{false,false,true,false,false}).equals("ble"),"ble");
  ok(SatLink.pick(new boolean[]{false,false,false,true,false}).equals("lora"),"lora");
  ok(SatLink.pick(new boolean[]{false,false,false,false,true}).equals("phone-sat"),"phone-sat");
  ok(SatLink.pick(new boolean[5]).equals("store"),"store fallback");
  ok(SatLink.pick(null).equals("store"),"null safe");
  String p=SatLink.packet(1798020000L,62,true,35.87168,128.62477,8,72,"help");
  ok(p.length()<=160,"packet short "+p);
  ok(p.contains("35.87168,128.62477"),"coords in packet");
  String q=SatLink.packet(1798020000L,-1,false,0,0,0,0,"");
  ok(!q.contains("0.00000"),"no invented coords");
  ok(!q.contains(" b"),"no invented battery");
  StringBuilder big=new StringBuilder();for(int i=0;i<400;i++)big.append('x');
  ok(SatLink.packet(1,50,true,1,2,3,60,big.toString()).length()==160,"cap 160");
  ok(SatLink.fixQuality(-1,5)==0,"no fix");
  ok(SatLink.fixQuality(60000,10)==3,"fresh");
  ok(SatLink.fixQuality(600000,50)==2,"usable");
  ok(SatLink.fixQuality(3600000,500)==1,"stale");
  ok(SatLink.report(new boolean[5],-1,0).contains("satTx=none"),"honest satTx");
  System.out.println("SatLinkTest "+n+" PASS");
 }
}
