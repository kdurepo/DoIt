package dev.doit.orbit;
import java.util.*;
// 1.8.50: Chirp equivalence (Donguk scripts) + offline Rag.
public class Final1850Test{
 static int pass=0,fail=0;
 static void ck(String n,boolean b){if(b)pass++;else{fail++;System.out.println("FAIL "+n);}}
 public static void main(String[] a){
  Random r=new Random(42);
  // CSS encode/decode: byte = symbol, N=256 (Donguk script)
  {boolean ok=true;
   for(int m=0;m<256;m++)if(Chirp.decode(Chirp.encode(m))!=m)ok=false;
   ck("css all 256",ok);}
  // Carrier shift equivalence: decode(carrier-1(carrier(a))) same
  {boolean ok=true;
   for(int m=0;m<256;m++)
    if(Chirp.decode(Chirp.carrier(Chirp.carrier(Chirp.encode(m),1),-1))!=m)ok=false;
   ck("carrier equiv",ok);}
  // OFDM grid 6x48 equivalence
  {boolean ok=true;
   for(int m=0;m<256;m++)if(Chirp.gridDecode(Chirp.encode(m))!=m)ok=false;
   ck("ofdm grid equiv",ok);}
  // Noisy -10dB mostly correct (script: 99.98%)
  {int ok=0,K=500;double var=Math.pow(10,1.0)/2;
   for(int t=0;t<K;t++){int m=r.nextInt(256);
    double[][] y=Chirp.encode(m);
    for(int n=0;n<256;n++){y[n][0]+=r.nextGaussian()*Math.sqrt(var);
     y[n][1]+=r.nextGaussian()*Math.sqrt(var);}
    if(Chirp.decode(y)==m)ok++;}
   ck("ser -10dB "+ok+"/"+K,ok>K*0.95);}
  // Repetition math matches script table
  ck("rep .1x16",Math.abs(Chirp.repProb(.1,16)-0.8147)<0.001);
  ck("rep .01x64",Math.abs(Chirp.repProb(.01,64)-0.4744)<0.001);
  ck("repsNeeded",Chirp.repsNeeded(.1,.99,1000)==44);
  ck("use all bytes",Chirp.use(new byte[]{0,1,(byte)255})==3);
  ck("report iq honest",Chirp.report(new byte[0]).contains("iq=none"));
  // Rag BM25
  List<String[]> docs=Arrays.asList(
   new String[]{"a","water purification boiling filter"},
   new String[]{"b","battery charging solar panel"},
   new String[]{"c","water storage tank rain"});
  List<Integer> hits=Rag.rank("water filter",docs,3);
  ck("rag top",!hits.isEmpty()&&hits.get(0)==0);
  ck("rag empty corpus",Rag.rank("x",new ArrayList<>(),3).isEmpty());
  ck("rag no match",Rag.rank("zzzqqq",docs,3).isEmpty());
  List<String[]> ko=Arrays.asList(
   new String[]{"메모1","응급처치 지혈 방법"},
   new String[]{"메모2","배터리 충전 방법"});
  ck("rag korean",Rag.rank("지혈",ko,3).get(0)==0);
  System.out.println("Final1850Test pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
