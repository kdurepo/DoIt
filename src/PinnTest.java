package dev.doit.orbit;
import java.util.*;
public class PinnTest{
 static int pass=0;
 static void ck(boolean c,String n){if(!c)throw new AssertionError(n);pass++;}
 public static void main(String[] a){
  Twin t=new Twin();Pinn p=new Pinn();
  // No measured source: not trained, no field claimed.
  t.solve(Double.NaN,0,true);
  ck(!p.train(t,Double.NaN,0,true,10)&&!p.trained,"unmeasured-no-train");
  ck(p.report().contains("no field claimed"),"unmeasured-report");
  // Train on wrist motion + bpm sources.
  t.solve(3.0,72,true);
  long t0=System.nanoTime();
  ck(p.train(t,3.0,72,true,600),"train");
  long ms=(System.nanoTime()-t0)/1000000;
  System.out.println("train300ms="+ms+" "+p.report());
  ck(p.dataRmse<0.2,"data-fit "+p.dataRmse);
  ck(p.pdeRms<0.65*p.pdeRms0,"pde-residual-down "+p.pdeRms0+"->"+p.pdeRms);
  // Physics shape: phi peaks near a source, decays to boundary,
  // theta (Pennes) positive inside, ~0 on boundary.
  double wrist=p.eval(-29,94,0)[0],ankle=p.eval(-11,8,0)[0];
  ck(wrist>ankle,"phi-decay wrist="+wrist+" ankle="+ankle);
  double[] heart=p.eval(-2,124,2);
  ck(heart[1]>0,"theta-heart-positive "+heart[1]);
  double[] bnd=p.eval(35,85,0);
  ck(Math.abs(bnd[0])<0.35&&Math.abs(bnd[1])<0.35,"bc-small "+bnd[0]+","+bnd[1]);
  // Held-out agreement with Twin KH field at interior points:
  // correlation of normalised fields (different scales, same shape).
  Random r=new Random(7);int n=60;double[] xs=new double[n],ys=new double[n];
  for(int i=0;i<n;i++){
   double x=(r.nextDouble()*2-1)*25,y=20+r.nextDouble()*140,z=(r.nextDouble()*2-1)*15;
   xs[i]=p.eval(x,y,z)[0];ys[i]=t.fieldAt(x,y,z);
  }
  double mx=0,my=0;for(int i=0;i<n;i++){mx+=xs[i];my+=ys[i];}mx/=n;my/=n;
  double sxy=0,sx=0,sy=0;
  for(int i=0;i<n;i++){sxy+=(xs[i]-mx)*(ys[i]-my);sx+=Math.pow(xs[i]-mx,2);sy+=Math.pow(ys[i]-my,2);}
  double corr=sxy/Math.sqrt(sx*sy);
  System.out.println("heldoutKHcorr="+corr);
  ck(corr>0.5,"heldout-kh-corr "+corr);
  // Warm-start incremental update is cheap and stays finite.
  t.solve(4.0,80,true);t0=System.nanoTime();
  ck(p.stale(4.0,80,true),"stale-on-change");
  p.train(t,4.0,80,true,40);
  long ms2=(System.nanoTime()-t0)/1000000;
  System.out.println("warm40ms="+ms2+" "+p.report());
  ck(Double.isFinite(p.dataRmse)&&Double.isFinite(p.pdeRms),"warm-finite");
  ck(!p.stale(4.2,80,true),"not-stale-small");
  // Determinism: same seed, same result.
  Pinn p2=new Pinn();Twin t2=new Twin();t2.solve(3.0,72,true);
  p2.train(t2,3.0,72,true,50);
  Pinn p3=new Pinn();p3.train(t2,3.0,72,true,50);
  ck(Math.abs(p2.dataRmse-p3.dataRmse)<1e-12,"deterministic");
  ck(p.report().contains("not measured organ"),"honest-label");
  System.out.println("PinnTest "+pass+" PASS");
 }
}
