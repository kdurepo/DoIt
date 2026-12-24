package dev.doit.orbit;
import java.util.*;
public class TwinTest{
 static int pass=0;
 static void ck(boolean c,String n){if(!c)throw new AssertionError(n);pass++;}
 public static void main(String[] a)throws Exception{
  Twin t=new Twin();
  // No measured source: no field claimed.
  t.solve(Double.NaN,0,true);
  ck(t.maxAbs==0&&t.report(true).contains("not computed"),"unmeasured-no-field");
  // Wrist motion source: KCL potentials decay away from wrist, pelvis grounded.
  t.solve(3.0,0,true);
  ck(t.phi[3]==0,"pelvis-grounded");
  ck(t.phi[8]>t.phi[6]&&t.phi[6]>t.phi[4],"decay-from-wrist");
  ck(t.phi[8]==t.maxAbs,"wrist-max");
  // KCL conservation: sum of edge currents out of wrist node = injection.
  double out=0;
  for(int[] e:Twin.E){
   double g=Twin.conductance(Twin.dist(Twin.N[e[0]],Twin.N[e[1]]));
   if(e[0]==8)out+=g*(t.phi[8]-t.phi[e[1]]);
   if(e[1]==8)out+=g*(t.phi[8]-t.phi[e[0]]);
  }
  ck(Math.abs(out-3.0)<1e-6,"kcl-conservation "+out);
  // KH integral re-evaluates the field: finite, same sign at wrist,
  // residual reported (boundary extension is approximate, honest).
  ck(Double.isFinite(t.kh[8])&&t.kh[8]>0,"kh-wrist-positive "+t.kh[8]);
  ck(t.residual>=0&&t.residual<1.5,"kh-residual "+t.residual);
  ck(Double.isFinite(t.fieldAt(-2,124,2)),"kh-heart-finite");
  // bpm source raises chest potential.
  Twin t2=new Twin();t2.solve(Double.NaN,72,true);
  ck(t2.phi[2]>0&&t2.report(true).contains("bpm"),"bpm-source");
  ck(t2.report(true).contains("not measured organ"),"honest-label");
  // Web parsers (live endpoints verified separately; Java in this
  // VM cannot tunnel the egress proxy, the watch has no proxy).
  ck(Dyn.webBingParse("<item><title>T1</title><link>x</link><description>D1</description></item>"
    +"<item><title>T2</title><link>y</link><description>D2</description></item>").size()==2,"bing-parse");
  ck(Dyn.webWikiParse("{\"query\":{\"search\":[{\"title\":\"A\",\"snippet\":\"s1\"},{\"title\":\"B\",\"snippet\":\"s2\"}]}}").size()==2,"wiki-parse");
  ck(Dyn.webDdgParse("<a class=\"result__snippet\" href=\"#\">hello</a>").size()==1,"ddg-parse");
  ck(Dyn.webBingParse("<html>captcha</html>").isEmpty(),"bing-empty-falls-through");
  System.out.println("TwinTest "+pass+" PASS residual="+t.residual);
 }
}
