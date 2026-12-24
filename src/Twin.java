package dev.doit.orbit;
import static java.lang.Math.*;
import java.util.*;
// Digital-twin virtual sensor field, as in the DoIt design document:
// a 16-node joint network solved by Kirchhoff's current law (KCL,
// graph Laplacian L*phi = i, pelvis grounded) plus a spherical
// Kirchhoff-Helmholtz boundary integral over 192 boundary points
// that re-evaluates the same field at interior points. Sources are
// measured watch values only (wrist linear-acceleration magnitude,
// measured bpm); an unmeasured source injects nothing. This is a
// mathematical virtual field in arbitrary units, NOT a measured
// internal-organ signal: one wrist sensor cannot determine the full
// boundary condition, and the report says so to the model.
final class Twin{
 // Node positions in Body model space (cm, y up, origin at feet).
 // 0 head 1 neck 2 chest 3 pelvis 4/5 shoulder L/R 6/7 elbow L/R
 // 8/9 wrist L/R 10/11 hip L/R 12/13 knee L/R 14/15 ankle L/R
 static final double[][] N={
  {0,162,0},{0,150,0},{0,132,0},{0,94,0},
  {-20,147,0},{20,147,0},{-27,120,0},{27,120,0},
  {-29,94,0},{29,94,0},{-10,93,0},{10,93,0},
  {-11,50,0},{11,50,0},{-11,8,0},{11,8,0}};
 static final int[][] E={{0,1},{1,2},{2,3},{1,4},{1,5},{4,6},{5,7},
  {6,8},{7,9},{3,10},{3,11},{10,12},{11,13},{12,14},{13,15},{2,4},{2,5}};
 static final int GROUND=3,CHEST=2;
 final double[] phi=new double[16];       // KCL node potentials
 final double[] kh=new double[16];        // KH re-evaluation at nodes
 double residual=-1,maxAbs=0;boolean wristSrc,heartSrc;
 static int wristNode(boolean left){return left?8:9;}
 static double conductance(double len){return 100.0/max(1,len);}
 // motion: measured linear-accel magnitude (m/s^2), NaN if unmeasured.
 // bpm: measured heart rate, 0 if unmeasured.
 void solve(double motion,int bpm,boolean left){
  double[] inj=new double[16];
  wristSrc=!Double.isNaN(motion);heartSrc=bpm>0;
  if(wristSrc)inj[wristNode(left)]=motion;
  if(heartSrc)inj[CHEST]=bpm/60.0; // beats/s, measured rate as source
  // KCL: sum over edges g*(phi_i-phi_j) = inj_i, g = 1/length.
  int n=15;double[][] A=new double[n][n];double[] b=new double[n];
  int[] idx=new int[16];Arrays.fill(idx,-1);
  for(int i=0,k=0;i<16;i++)if(i!=GROUND)idx[i]=k++;
  for(int[] e:E){
   double len=dist(N[e[0]],N[e[1]]),g=conductance(len);
   int a=idx[e[0]],c=idx[e[1]];
   if(a>=0)A[a][a]+=g;if(c>=0)A[c][c]+=g;
   if(a>=0&&c>=0){A[a][c]-=g;A[c][a]-=g;}
  }
  for(int i=0;i<16;i++)if(idx[i]>=0)b[idx[i]]=inj[i];
  double[] x=gauss(A,b);
  Arrays.fill(phi,0);maxAbs=0;
  for(int i=0;i<16;i++){if(idx[i]>=0)phi[i]=x[idx[i]];
   maxAbs=max(maxAbs,abs(phi[i]));}
  khEval();
 }
 static double dist(double[] a,double[] b){
  return sqrt(pow(a[0]-b[0],2)+pow(a[1]-b[1],2)+pow(a[2]-b[2],2));}
 static double[] gauss(double[][] A,double[] b){
  int n=b.length;
  for(int c=0;c<n;c++){
   int piv=c;for(int r=c+1;r<n;r++)if(abs(A[r][c])>abs(A[piv][c]))piv=r;
   double[] tr=A[c];A[c]=A[piv];A[piv]=tr;
   double tb=b[c];b[c]=b[piv];b[piv]=tb;
   if(abs(A[c][c])<1e-12)continue;
   for(int r=c+1;r<n;r++){
    double f=A[r][c]/A[c][c];if(f==0)continue;
    for(int k=c;k<n;k++)A[r][k]-=f*A[c][k];b[r]-=f*b[c];
   }
  }
  double[] x=new double[n];
  for(int r=n-1;r>=0;r--){
   double s=b[r];for(int k=r+1;k<n;k++)s-=A[r][k]*x[k];
   x[r]=abs(A[r][r])<1e-12?0:s/A[r][r];
  }
  return x;
 }
 // Kirchhoff-Helmholtz: phi(x) = integral over sphere S of
 // [G dphi/dn - phi dG/dn] dS, G = 1/(4*pi*|x-y|), outward normal.
 // Boundary phi is the KCL field extended by inverse-distance
 // weighting from the 16 nodes; dphi/dn by radial difference.
 // 192 Fibonacci-sphere boundary points around the body centre.
 static final int BP=192;static final double R=95;
 static final double[] C={0,85,0};
 double boundaryPhi(double[] y){
  double sw=0,sv=0;
  for(int i=0;i<16;i++){double d=dist(y,N[i])+4;double w=1/(d*d);
   sw+=w;sv+=w*phi[i];}
  return sv/sw;
 }
 double khAt(double[] x){
  double sum=0,dS=4*PI*R*R/BP,ga=PI*(3-sqrt(5));
  for(int i=0;i<BP;i++){
   double yy=1-(i+0.5)*2.0/BP,rr=sqrt(max(0,1-yy*yy)),th=ga*i;
   double[] nrm={rr*cos(th),yy,rr*sin(th)};
   double[] y={C[0]+R*nrm[0],C[1]+R*nrm[1],C[2]+R*nrm[2]};
   double[] yin={C[0]+(R-6)*nrm[0],C[1]+(R-6)*nrm[1],C[2]+(R-6)*nrm[2]};
   double ph=boundaryPhi(y),dph=(ph-boundaryPhi(yin))/6.0;
   double[] d={x[0]-y[0],x[1]-y[1],x[2]-y[2]};
   double r=sqrt(d[0]*d[0]+d[1]*d[1]+d[2]*d[2]);if(r<1e-6)continue;
   double G=1/(4*PI*r);
   // dG/dn = -(1/(4*pi*r^3)) * (y-x).n
   double dG=-( (y[0]-x[0])*nrm[0]+(y[1]-x[1])*nrm[1]+(y[2]-x[2])*nrm[2])
    /(4*PI*r*r*r);
   sum+=(G*dph-ph*dG)*dS;
  }
  return sum;
 }
 void khEval(){
  double se=0;int cnt=0;
  for(int i=0;i<16;i++){kh[i]=khAt(N[i]);
   if(i!=GROUND){se+=pow(kh[i]-phi[i],2);cnt++;}}
  residual=maxAbs>1e-9?sqrt(se/cnt)/maxAbs:-1;
 }
 // Field at an interior point (organ focus etc.) via KH integral.
 double fieldAt(double x,double y,double z){return khAt(new double[]{x,y,z});}
 String report(boolean left){
  if(!wristSrc&&!heartSrc)
   return "twin virtual-field: no measured source (motion/bpm unmeasured), field not computed";
  StringBuilder s=new StringBuilder("twin virtual-field (KCL 16-node + KH 192-boundary, arbitrary units, mathematical estimate not measured organ signal):");
  s.append(" sources=").append(wristSrc?"wrist-motion":"-")
   .append(heartSrc?"+bpm":"");
  s.append(String.format(Locale.US," wrist=%.3f chest=%.3f head=%.3f ankle=%.3f max=%.3f",
   phi[wristNode(left)],phi[CHEST],phi[0],max(abs(phi[14]),abs(phi[15])),maxAbs));
  s.append(String.format(Locale.US," heartKH=%.3f brainKH=%.3f",
   fieldAt(-2,124,2),fieldAt(0,157,0)));
  if(residual>=0)s.append(String.format(Locale.US," khResidual=%.3f",residual));
  return s.toString();
 }
}
