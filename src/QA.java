package dev.doit.orbit;
import java.io.*;
// Desktop smoke: pose fusion + real body mesh draw over 360 yaw.
// Run from work/: java dev.doit.orbit.QA
class QA{
 public static void main(String[] args)throws Exception{
  Pose p=new Pose();p.reset(true);p.R[0]=p.R[4]=p.R[8]=1;p.down();p.update(1);
  if(p.forward()||Math.abs(p.elevation()+Math.PI/2)>0.001)throw new AssertionError();
  p.R[4]=p.R[8]=0;p.R[5]=-1;p.R[7]=1;
  if(!p.forward())throw new AssertionError();p.update(2);
  if(Math.abs(p.elevation())>.001||p.accel(1,0,0,0)!=0)throw new AssertionError();
  final int[] polys={0};
  Body b=new Body((xy,n,c)->{
   for(int i=0;i<n*2;i++)if(!Float.isFinite(xy[i]))throw new AssertionError();
   polys[0]++;
  });
  b.load(new FileInputStream("assets/body.bin"));
  if(!b.loaded()||b.tris()<20000)throw new AssertionError("body mesh "+b.tris());
  for(int i=0;i<360;i++){b.seat=i%2;b.draw(Math.toRadians(i),.1,Math.sin(i),Math.cos(i),Math.sin(i),i%2==0);}
  if(polys[0]==0)throw new AssertionError("no polys drawn");
  System.out.println("PASS pose, rest, 360 frames tris="+b.tris()+" polys="+polys[0]);
 }
}
