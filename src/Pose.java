package dev.doit.orbit;
import static java.lang.Math.*;
// Virtual sensor: wrist pose from rotation vector + accelerometer
// gravity fusion. Outlier frames rejected, smoothing adapts to motion,
// gravity re-anchors the up component when the wrist is still.
// confidence 0..1 says how much to trust the estimate.
public final class Pose{
 final float[] R=new float[9];
 double axisX,axisY,axisZ,fx,fy,up,side,front,acc2,confidence;
 long t,at; boolean locked,init;
 double px,py,pz; boolean hasPrev;
 void reset(boolean left){axisX=left?-1:1;axisY=axisZ=0;fx=0;fy=1;
  locked=init=false;t=at=0;acc2=0;confidence=0;hasPrev=false;}
 void down(){axisX=-R[6];axisY=-R[7];axisZ=-R[8];}
 double row(int n){return R[n]*axisX+R[n+1]*axisY+R[n+2]*axisZ;}
 boolean forward(){
  double x=row(0),y=row(3),len=hypot(x,y);
  if(len<.75)return false;
  fx=x/len;fy=y/len;locked=true;init=false;return true;
 }
 void update(long ns){
  double x=row(0),y=row(3),z=row(6);
  if(hasPrev&&init){
   double jump=sqrt(pow(x-px,2)+pow(y-py,2)+pow(z-pz,2));
   if(jump>.45){confidence=max(0,confidence-.2);return;} // outlier frame
  }
  px=x;py=y;pz=z;hasPrev=true;
  double dt=max(0L,ns-t)/1e9;t=ns;
  // fast when moving, steady when still
  double speed=init?sqrt(pow(x-front,2)+pow(z-up,2)):1;
  double tau=speed>.25?.045:.14;
  double k=init?1-exp(-dt/tau):1;init=true;
  double h=locked?fx*x+fy*y:hypot(x,y),s=locked?fy*x-fx*y:0;
  up+=k*(z-up);front+=k*(h-front);side+=k*(s-side);
  confidence=min(1,confidence+.08);
 }
 // Accelerometer gravity anchor: when |a| is near g and linear motion
 // is small, the measured up direction corrects drift in `up`.
 void gravity(double ax,double ay,double az){
  double m=sqrt(ax*ax+ay*ay+az*az);
  if(m<8.8||m>10.8||acc2>.6)return;
  // device-frame gravity -> calibrated forearm axis projection
  // accelerometer reads -gravity; world-up in device frame is a/|a|.
  // Forearm axis world-up component = dot(axis, a/|a|).
  double upMeas=(ax*axisX+ay*axisY+az*axisZ)/m;
  up+=.03*(max(-1,min(1,upMeas))-up);
 }
 float accel(long ns,double x,double y,double z){
  double k=at==0?1:1-exp(-max(0L,ns-at)/240000000.);at=ns;
  acc2+=k*(x*x+y*y+z*z-acc2);
  return acc2<.0144?0:(float)sqrt(acc2);
 }
 double elevation(){return atan2(up,hypot(side,front));}
 double heading(){return atan2(-side,front);}
}
