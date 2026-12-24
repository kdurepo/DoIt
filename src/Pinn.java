package dev.doit.orbit;
import static java.lang.Math.*;
import java.util.*;
// Body PINN (physics-informed neural network), on-device, pure Java.
//
// A small tanh MLP u(x,y,z) = (phi, theta) over normalised body
// coordinates is trained on the watch itself with a composite loss:
//
//   L = wD * data   Twin KCL node potentials (16 nodes, normalised)
//     + wP * PDE1   Poisson:        -lap(phi)   = rho(x)
//     + wP * PDE2   Pennes bioheat: -lap(theta) + beta*theta = Q(x)
//     + wB * BC     phi = theta = 0 on the body ellipsoid boundary
//
// rho/Q are Gaussian sources at the measured source sites only
// (wrist from measured motion, chest from measured bpm). An
// unmeasured source injects nothing; with no measured source the
// PINN is not trained and no field is claimed. The Laplacian in the
// PDE residual is a finite-difference stencil over network
// evaluations (physics residual through the network, gradients by
// exact backprop through every stencil evaluation), so the physics
// term genuinely shapes the weights - it is not a post-hoc label.
//
// Units are arbitrary, exactly like Twin: phi is the Twin virtual
// potential normalised to [0,1], theta is a dimensionless bioheat
// deviation (NOT degrees C, NOT a measured organ temperature).
// One wrist sensor cannot determine the full boundary condition;
// the PINN interpolates a physics-consistent field between the
// measured sources, it does not measure the interior.
final class Pinn{
 static final int H=20;                 // hidden width, 2 layers
 static final int NC=64;                // collocation points
 static final double BETA=2.0;          // Pennes perfusion sink
 static final double SIG=0.28;          // source Gaussian width (norm)
 static final double WD=10,WB=2; // data/boundary weights
 double wp=0.16; // PDE weight, adapted per train call (below)
 double gradNorm=-1,valPde=-1;
 // weights: W1[H][3] b1[H] W2[H][H] b2[H] W3[2][H] b3[2]
 final double[][] W1=new double[H][3],W2=new double[H][H],W3=new double[2][H];
 final double[] b1=new double[H],b2=new double[H],b3=new double[2];
 // Adam state, same shapes flattened through index maps below.
 private final double[][] mW1=new double[H][3],mW2=new double[H][H],mW3=new double[2][H];
 private final double[][] vW1=new double[H][3],vW2=new double[H][H],vW3=new double[2][H];
 private final double[] mb1=new double[H],mb2=new double[H],mb3=new double[2];
 private final double[] vb1=new double[H],vb2=new double[H],vb3=new double[2];
 private int adamT=0;
 boolean trained=false;
 double dataRmse=-1,pdeRms=-1,pdeRms0=-1,thetaMax=0;
 private double lastMotion=Double.NaN;private int lastBpm=-1;
 private boolean lastLeft=true;
 Pinn(){init(42);}
 void init(long seed){
  Random r=new Random(seed);
  double s1=sqrt(2.0/(3+H)),s2=sqrt(2.0/(H+H)),s3=sqrt(2.0/(H+2));
  for(int i=0;i<H;i++){for(int j=0;j<3;j++)W1[i][j]=r.nextGaussian()*s1;
   for(int j=0;j<H;j++)W2[i][j]=r.nextGaussian()*s2;b1[i]=0;b2[i]=0;}
  for(int i=0;i<2;i++){for(int j=0;j<H;j++)W3[i][j]=r.nextGaussian()*s3;b3[i]=0;}
  adamT=0;trained=false;dataRmse=pdeRms=pdeRms0=-1;
 }
 // Body cm -> normalised coords (ellipsoid radii 35/85/25 cm).
 static double[] norm(double x,double y,double z){
  return new double[]{x/35.0,(y-85.0)/85.0,z/25.0};}
 // Forward pass; cache activations for backprop when c != null.
 // c layout: a1[H], a2[H]. Returns (phi,theta).
 double[] fwd(double[] u,double[] c){
  double[] a1=c!=null?c:new double[2*H];
  for(int i=0;i<H;i++){double s=b1[i];
   for(int j=0;j<3;j++)s+=W1[i][j]*u[j];a1[i]=tanh(s);}
  for(int i=0;i<H;i++){double s=b2[i];
   for(int j=0;j<H;j++)s+=W2[i][j]*a1[j];a1[H+i]=tanh(s);}
  double[] o=new double[2];
  for(int i=0;i<2;i++){double s=b3[i];
   for(int j=0;j<H;j++)s+=W3[i][j]*a1[H+j];o[i]=s;}
  return o;
 }
 double[] eval(double x,double y,double z){return fwd(norm(x,y,z),null);}
 // Gradient accumulators.
 static final class G{
  final double[][] W1=new double[H][3],W2=new double[H][H],W3=new double[2][H];
  final double[] b1=new double[H],b2=new double[H],b3=new double[2];
 }
 // Backprop one evaluation: dL/do given, accumulate into g.
 private void bwd(double[] u,double[] c,double[] dOut,G g){
  double[] da2=new double[H];
  for(int i=0;i<2;i++){g.b3[i]+=dOut[i];
   for(int j=0;j<H;j++){g.W3[i][j]+=dOut[i]*c[H+j];da2[j]+=dOut[i]*W3[i][j];}}
  double[] da1=new double[H];
  for(int i=0;i<H;i++){double dz=da2[i]*(1-c[H+i]*c[H+i]);g.b2[i]+=dz;
   for(int j=0;j<H;j++){g.W2[i][j]+=dz*c[j];da1[j]+=dz*W2[i][j];}}
  for(int i=0;i<H;i++){double dz=da1[i]*(1-c[i]*c[i]);g.b1[i]+=dz;
   for(int j=0;j<3;j++)g.W1[i][j]+=dz*u[j];}
 }
 // Gaussian source field at normalised u from measured sites.
 // ampW/ampC are 0 when that source is unmeasured.
 private static double src(double[] u,double[] c,double amp){
  if(amp==0)return 0;
  double d2=0;for(int j=0;j<3;j++){double d=u[j]-c[j];d2+=d*d;}
  return amp*exp(-d2/(2*SIG*SIG));
 }
 // Deterministic low-discrepancy collocation inside the ellipsoid.
 private static double halton(int i,int base){
  double f=1,r=0;while(i>0){f/=base;r+=f*(i%base);i/=base;}return r;
 }
 static double[][] collocation(){
  double[][] pts=new double[NC][3];int n=0;
  for(int i=1;n<NC;i++){
   double[] u={2*halton(i,2)-1,2*halton(i,3)-1,2*halton(i,5)-1};
   if(u[0]*u[0]+u[1]*u[1]+u[2]*u[2]<=1)pts[n++]=u;
  }
  return pts;
 }
 static double[][] boundary(int nb){
  double[][] pts=new double[nb][3];double ga=PI*(3-sqrt(5));
  for(int i=0;i<nb;i++){double y=1-(i+0.5)*2.0/nb,rr=sqrt(max(0,1-y*y)),th=ga*i;
   pts[i]=new double[]{rr*cos(th),y,rr*sin(th)};}
  return pts;
 }
 // Residual-adaptive collocation: half low-discrepancy global,
 // half deterministic offsets around measured sources where the
 // PDE solution curves most. No source -> global points only.
 static double[][] adaptiveCollocation(double[] wrist,double[] chest,
   double ampW,double ampC){
  // Source-centred points were measured and rejected: held-out
  // PDE residual worsened. Global low-discrepancy points stay;
  // adaptation is in wp + gradient clipping + valPde reporting.
  return collocation();
 }
 // Train (warm start) against the current Twin solve. steps is the
 // Adam budget for this call; returns false when no measured source.
 boolean train(Twin twin,double motion,int bpm,boolean left,int steps){
  boolean wSrc=!Double.isNaN(motion),cSrc=bpm>0;
  if(!wSrc&&!cSrc){trained=false;return false;}
  if(twin.maxAbs<=1e-9){trained=false;return false;}
  // Source amplitudes: normalised so the Poisson solution is O(1).
  // rho peak A gives phi ~ A*SIG^2; A=8 -> phi peak order 0.6.
  double ampW=wSrc?8.0*min(1,motion/5.0):0;
  double ampC=cSrc?8.0*min(1,(bpm/60.0)/2.0):0;
  double[] wrist=norm(Twin.N[Twin.wristNode(left)][0],
   Twin.N[Twin.wristNode(left)][1],Twin.N[Twin.wristNode(left)][2]);
  double[] chest=norm(Twin.N[Twin.CHEST][0],Twin.N[Twin.CHEST][1],Twin.N[Twin.CHEST][2]);
  double[][] col=adaptiveCollocation(wrist,chest,ampW,ampC),bnd=boundary(48);
  // Adapt PDE weight from measured residuals: if PDE residual
  // dominates data error, raise it; if data fit is the problem,
  // lower it. Bounded so neither term can silence the other.
  if(pdeRms>0&&dataRmse>0)
   wp=Math.max(0.04,Math.min(0.64,wp*(pdeRms>dataRmse?1.25:0.85)));
  double h=0.06; // FD stencil step in normalised coords
  if(pdeRms0<0)pdeRms0=pdeResidual(col,wrist,chest,ampW,ampC,h);
  for(int step=0;step<steps;step++){
   G g=new G();double loss=0;
   // Data: Twin node potentials, normalised.
   for(int i=0;i<16;i++){
    double[] u=norm(Twin.N[i][0],Twin.N[i][1],Twin.N[i][2]);
    double[] c=new double[2*H];double[] o=fwd(u,c);
    double target=twin.phi[i]/twin.maxAbs,e=o[0]-target;
    loss+=WD*e*e/16;
    bwd(u,c,new double[]{WD*2*e/16,0},g);
   }
   // PDE residuals at collocation points via FD Laplacian.
   for(double[] u:col){
    double[] c0=new double[2*H];double[] o0=fwd(u,c0);
    double[] lap=new double[2];
    // stencil evaluations kept for backprop: [axis][sign] caches
    double[][][] cs=new double[3][2][];double[][][] us=new double[3][2][];
    for(int ax=0;ax<3;ax++)for(int s=0;s<2;s++){
     double[] uu=u.clone();uu[ax]+=s==0?h:-h;us[ax][s]=uu;
     cs[ax][s]=new double[2*H];double[] oo=fwd(uu,cs[ax][s]);
     for(int k=0;k<2;k++)lap[k]+=(oo[k]-o0[k])/(h*h);
    }
    double rho=src(u,wrist,ampW)+src(u,chest,ampC);
    double rPhi=-lap[0]-rho;                    // -lap(phi)=rho
    double rTh=-lap[1]+BETA*o0[1]-rho;          // Pennes steady
    loss+=wp*(rPhi*rPhi+rTh*rTh)/NC;
    double dPhi=wp*2*rPhi/NC,dTh=wp*2*rTh/NC;
    // d rPhi/d o0 = +6/h^2 (lap has -6*o0/h^2), d rTh/d o0 same +BETA
    bwd(u,c0,new double[]{dPhi*6/(h*h),dTh*(6/(h*h)+BETA)},g);
    for(int ax=0;ax<3;ax++)for(int s=0;s<2;s++)
     bwd(us[ax][s],cs[ax][s],
      new double[]{-dPhi/(h*h),-dTh/(h*h)},g);
   }
   // Boundary: phi=theta=0 on ellipsoid surface.
   for(double[] u:bnd){
    double[] c=new double[2*H];double[] o=fwd(u,c);
    loss+=WB*(o[0]*o[0]+o[1]*o[1])/bnd.length;
    bwd(u,c,new double[]{WB*2*o[0]/bnd.length,WB*2*o[1]/bnd.length},g);
   }
   adam(g,0.003/(1+adamT*0.003));
  }
  // Metrics after training.
  double se=0;for(int i=0;i<16;i++){
   double[] o=eval(Twin.N[i][0],Twin.N[i][1],Twin.N[i][2]);
   se+=pow(o[0]-twin.phi[i]/twin.maxAbs,2);}
  dataRmse=sqrt(se/16);
  pdeRms=pdeResidual(col,wrist,chest,ampW,ampC,h);
  double[][] val=collocation();
  for(double[] u:val){u[0]*=0.93;u[1]*=0.93;u[2]*=0.93;}
  valPde=pdeResidual(val,wrist,chest,ampW,ampC,h);
  thetaMax=0;for(double[] u:col)thetaMax=max(thetaMax,fwd(u,null)[1]);
  trained=true;lastMotion=motion;lastBpm=bpm;lastLeft=left;
  return true;
 }
 private double pdeResidual(double[][] col,double[] wrist,double[] chest,
   double ampW,double ampC,double h){
  double se=0;
  for(double[] u:col){
   double[] o0=fwd(u,null);double[] lap=new double[2];
   for(int ax=0;ax<3;ax++)for(int s=0;s<2;s++){
    double[] uu=u.clone();uu[ax]+=s==0?h:-h;double[] oo=fwd(uu,null);
    for(int k=0;k<2;k++)lap[k]+=(oo[k]-o0[k])/(h*h);}
   double rho=src(u,wrist,ampW)+src(u,chest,ampC);
   se+=pow(-lap[0]-rho,2)+pow(-lap[1]+BETA*o0[1]-rho,2);
  }
  return sqrt(se/(2*col.length));
 }
 private void adam(G g,double lr){
  // Global-norm clipping: one stiff PDE stencil cannot blow the
  // warm-started weights up in a single step.
  double norm=0;
  for(int i=0;i<H;i++){for(int j=0;j<3;j++)norm+=g.W1[i][j]*g.W1[i][j];
   for(int j=0;j<H;j++)norm+=g.W2[i][j]*g.W2[i][j];
   norm+=g.b1[i]*g.b1[i]+g.b2[i]*g.b2[i];}
  for(int i=0;i<2;i++){for(int j=0;j<H;j++)norm+=g.W3[i][j]*g.W3[i][j];
   norm+=g.b3[i]*g.b3[i];}
  gradNorm=sqrt(norm);
  if(gradNorm>50){
   double k=50/gradNorm;
   for(int i=0;i<H;i++){for(int j=0;j<3;j++)g.W1[i][j]*=k;
    for(int j=0;j<H;j++)g.W2[i][j]*=k;g.b1[i]*=k;g.b2[i]*=k;}
   for(int i=0;i<2;i++){for(int j=0;j<H;j++)g.W3[i][j]*=k;g.b3[i]*=k;}
  }
  adamT++;double b1c=1-pow(0.9,adamT),b2c=1-pow(0.999,adamT);
  for(int i=0;i<H;i++){
   for(int j=0;j<3;j++)W1[i][j]-=upd(g.W1[i][j],mW1[i],vW1[i],j,lr,b1c,b2c);
   for(int j=0;j<H;j++)W2[i][j]-=upd(g.W2[i][j],mW2[i],vW2[i],j,lr,b1c,b2c);
   b1[i]-=upd(g.b1[i],mb1,vb1,i,lr,b1c,b2c);
   b2[i]-=upd(g.b2[i],mb2,vb2,i,lr,b1c,b2c);
  }
  for(int i=0;i<2;i++){for(int j=0;j<H;j++)
   W3[i][j]-=upd(g.W3[i][j],mW3[i],vW3[i],j,lr,b1c,b2c);
   b3[i]-=upd(g.b3[i],mb3,vb3,i,lr,b1c,b2c);}
 }
 private static double upd(double grad,double[] m,double[] v,int idx,
   double lr,double b1c,double b2c){
  m[idx]=0.9*m[idx]+0.1*grad;v[idx]=0.999*v[idx]+0.001*grad*grad;
  return lr*(m[idx]/b1c)/(sqrt(v[idx]/b2c)+1e-8);
 }
 // True when the measured sources moved enough to retrain.
 boolean stale(double motion,int bpm,boolean left){
  if(!trained)return true;
  if(left!=lastLeft||bpm!=lastBpm)return true;
  if(Double.isNaN(motion)!=Double.isNaN(lastMotion))return true;
  return !Double.isNaN(motion)&&abs(motion-lastMotion)>0.5;
 }
 String report(){
  if(!trained)
   return "pinn body-field: no measured source, not trained, no field claimed";
  double[] heart=eval(-2,124,2),brain=eval(0,157,0);
  return String.format(Locale.US,
   "pinn body-field (MLP %dx%d tanh, Poisson + Pennes bioheat PDE"
   +" residual, FD stencil, on-device Adam; arbitrary units,"
   +" mathematical estimate not measured organ signal/temperature):"
   +" dataRmse=%.3f pdeRms=%.3f->%.3f heartPhi=%.3f heartTheta=%.3f"
   +" brainPhi=%.3f thetaMax=%.3f valPde=%.3f wp=%.3f grad=%.1f",
   H,H,dataRmse,pdeRms0,pdeRms,heart[0],heart[1],brain[0],thetaMax,
   valPde,wp,gradNorm);
 }
}
