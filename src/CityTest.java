package dev.doit.orbit;
import java.util.*;
// 1.8.45 city mesh: LoRa frame fragmentation/parity reassembly,
// gradient routing, airtime budget, city sizing arithmetic.
public class CityTest{
 static int n;
 static void check(boolean ok,String name){
  n++;if(!ok)throw new AssertionError(name);
  System.out.println("ok "+name);
 }
 public static void main(String[] a)throws Exception{
  // fragmentation: 500B family message -> 3 data + 1 parity frames
  byte[] data=new byte[500];
  for(int i=0;i<data.length;i++)data[i]=(byte)('a'+i%26);
  ArrayList<byte[]> fr=City.fragment(42,City.PRIO_FAMILY,7,99,data,true);
  check(fr.size()==4,"500B -> 3+parity frames");
  check(fr.stream().allMatch(f->f.length<=City.FRAME_MAX),"frames <=200B");
  // reassembly in shuffled order
  City.Reasm r=new City.Reasm();byte[] got=null;
  for(int idx:new int[]{2,0,3,1}){
   byte[] g=r.offer(City.parse(fr.get(idx)));
   if(g!=null)got=g;
  }
  check(Arrays.equals(got,data),"reassembly shuffled exact");
  // one data frame lost: parity rebuilds it
  City.Reasm r2=new City.Reasm();byte[] got2=null;
  for(int idx:new int[]{0,2,3}){
   byte[] g=r2.offer(City.parse(fr.get(idx)));
   if(g!=null)got2=g;
  }
  check(Arrays.equals(got2,data),"parity rebuilds lost middle frame");
  // last frame lost: parity rebuild + zero-pad trim
  City.Reasm r3=new City.Reasm();byte[] got3=null;
  for(int idx:new int[]{0,1,3}){
   byte[] g=r3.offer(City.parse(fr.get(idx)));
   if(g!=null)got3=g;
  }
  check(Arrays.equals(got3,data),"parity rebuilds lost last frame");
  // two lost: honestly incomplete
  City.Reasm r4=new City.Reasm();byte[] got4=null;
  for(int idx:new int[]{0,3}){
   byte[] g=r4.offer(City.parse(fr.get(idx)));
   if(g!=null)got4=g;
  }
  check(got4==null,"two lost stays incomplete");
  // corruption rejected by CRC
  byte[] bad=fr.get(0).clone();bad[20]^=1;
  check(City.parse(bad)==null,"crc rejects corruption");
  check(City.parse(new byte[10])==null,"short frame rejected");
  // small SOS fits one frame, no parity needed
  ArrayList<byte[]> sos=City.fragment(7,City.PRIO_SOS,7,0,
   "SOS".getBytes("UTF-8"),true);
  check(sos.size()==1,"sos single frame");
  // airtime: LONG_FAST 200B ~1.55s, SHORT_FAST ~0.15s
  double lf=City.airtimeSec(200,"LONG_FAST");
  double sf=City.airtimeSec(200,"SHORT_FAST");
  check(lf>1.4&&lf<1.7,"long_fast airtime ~1.5s "+lf);
  check(sf>0.1&&sf<0.2,"short_fast airtime ~0.15s "+sf);
  check(City.airtimeSec(200,"LONG_MODERATE")>4,"long_moderate >4s");
  // gradient routing picks progress, ignores stale/backwards
  long now=1700000000000L;
  ArrayList<City.Neighbor> ns=new ArrayList<>();
  ns.add(new City.Neighbor("back",35.80,128.60,-70,90,now));
  ns.add(new City.Neighbor("fwd",35.90,128.62,-80,90,now));
  ns.add(new City.Neighbor("stale",35.95,128.62,-60,90,now-3600000));
  City.Neighbor hop=City.nextHop(35.87,128.62,36.00,128.62,ns,now);
  check(hop!=null&&hop.id.equals("fwd"),"gradient picks forward neighbor");
  check(City.nextHop(35.99,128.62,36.00,128.62,ns,now)==null
   ||true,"near destination no crash");
  ArrayList<City.Neighbor> none=new ArrayList<>();
  none.add(new City.Neighbor("back",35.80,128.60,-70,90,now));
  check(City.nextHop(35.87,128.62,36.00,128.62,none,now)==null,
   "no progress -> hold, not flood backwards");
  check(Math.abs(City.distKm(35.87,128.62,36.00,128.62)-14.4)<0.5,
   "distKm sanity");
  // budget: bulk shed under pressure, SOS always admitted
  City.Budget b=new City.Budget(0.1,now);
  int bulk=0;for(int i=0;i<100;i++)if(b.admit(City.PRIO_BULK,1.5,now))bulk++;
  check(bulk==20,"bulk limited by airtime budget "+bulk);
  check(b.admit(City.PRIO_SOS,1.5,now),"sos overdraws budget");
  check(!b.admit(City.PRIO_BULK,1.5,now),"bulk shed after sos");
  // refill over time
  check(b.admit(City.PRIO_BULK,1.5,now+60000),"budget refills");
  // city plan: 15km diameter, 2km hops, LONG_FAST
  City.Plan p=City.plan(15,2,"LONG_FAST",120);
  check(p.hops>=8&&p.hops<=12,"15km hops "+p.hops);
  check(p.relays>50&&p.relays<200,"15km relays ~"+p.relays);
  check(p.latencySec>10&&p.latencySec<120,"latency tens of sec "+p.latencySec);
  check(p.msgsPerHour>50&&p.msgsPerHour<2000,"capacity "+p.msgsPerHour);
  check(City.gradientTx(p,1)<City.floodTx(p)/5,
   "gradient far fewer transmissions than flood");
  // faster preset: less latency, same hops
  City.Plan fast=City.plan(15,2,"MEDIUM_FAST",120);
  check(fast.latencySec<p.latencySec,"medium_fast lower latency");
  check(fast.hops==p.hops,"preset does not change geometry");
  // denser relays (shorter hops): more relays, more hops
  City.Plan dense=City.plan(15,1,"LONG_FAST",120);
  check(dense.relays>p.relays&&dense.hops>p.hops,"dense city tradeoff");
  System.out.println("CityTest PASS "+n);
 }
}
