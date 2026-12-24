package dev.doit.orbit;
import java.util.*;
// SOS session logic (1.8.58): one numbered emergency session
// with measured-value packets, acknowledgement tracking,
// battery-aware retransmission tiers, movement-triggered
// updates and an explicit cancel packet. Pure logic, no
// Android, no fixed sentence: bodies are SatLink packets
// (measured values only, <=160 UTF-8 bytes) tagged with the
// session sequence so a receiver can ack exactly this SOS.
// Queued is still not delivered; an ack is counted only when
// one actually arrives (gateway emergency.ack or a mesh ack
// packet), never assumed from sending.
final class Sos{
 // Session packet: "SOS <epoch> ... #<seq>" within the cap.
 static String body(int seq,long epochSec,int batPct,boolean hasFix,
   double lat,double lng,double accM,int bpm){
  return SatLink.packet(epochSec,batPct,hasFix,lat,lng,accM,bpm,
   "#"+seq);
 }
 static String ackBody(int seq,String fromHead){
  return "ACK #"+seq+(fromHead==null||fromHead.isEmpty()
   ?"":" "+fromHead);
 }
 static String cancelBody(int seq,long epochSec){
  return "SOS-CANCEL "+epochSec+" #"+seq;
 }
 // Sequence of an ack/cancel body for our session, else -1.
 static int ackSeq(String body){
  return taggedSeq(body,"ACK #");
 }
 static int cancelSeq(String body){
  if(body==null||!body.startsWith("SOS-CANCEL "))return -1;
  int i=body.indexOf(" #");
  return i<0?-1:parseSeq(body.substring(i+2));
 }
 static int taggedSeq(String body,String prefix){
  if(body==null||!body.startsWith(prefix))return -1;
  return parseSeq(body.substring(prefix.length()));
 }
 static int parseSeq(String s){
  int n=0;boolean any=false;
  for(int i=0;i<s.length();i++){
   char c=s.charAt(i);
   if(c<'0'||c>'9')break;
   n=n*10+(c-'0');any=true;
   if(n>100000000)return -1;
  }
  return any?n:-1;
 }
 // Retransmission interval: fast while the SOS is fresh and
 // unacknowledged, slower as it ages, slowest once acked
 // (position updates only), stretched hard on low battery.
 static long intervalMs(long elapsedMs,int batPct,boolean acked){
  long base;
  if(acked)base=300000;
  else if(elapsedMs<300000)base=30000;
  else if(elapsedMs<1800000)base=60000;
  else base=180000;
  if(batPct>=0&&batPct<15)base*=3;
  else if(batPct>=0&&batPct<25)base*=2;
  return base;
 }
 static boolean due(long now,long startedAt,long lastSentAt,
   int batPct,boolean acked){
  if(startedAt<=0)return false;
  if(lastSentAt<=0)return true;
  return now-lastSentAt>=intervalMs(now-startedAt,batPct,acked);
 }
 static long nextInMs(long now,long startedAt,long lastSentAt,
   int batPct,boolean acked){
  if(startedAt<=0||lastSentAt<=0)return 0;
  long left=intervalMs(now-startedAt,batPct,acked)-(now-lastSentAt);
  return Math.max(0,left);
 }
 // Movement worth an immediate update: beyond GPS noise.
 static boolean moved(double lat1,double lng1,double lat2,double lng2,
   double accM){
  if(lat1==0&&lng1==0)return lat2!=0||lng2!=0;
  double d=haversineM(lat1,lng1,lat2,lng2);
  return d>Math.max(100,3*Math.max(0,accM));
 }
 static double haversineM(double lat1,double lng1,
   double lat2,double lng2){
  double r=6371000,p1=Math.toRadians(lat1),p2=Math.toRadians(lat2);
  double dp=Math.toRadians(lat2-lat1),dl=Math.toRadians(lng2-lng1);
  double a=Math.sin(dp/2)*Math.sin(dp/2)
   +Math.cos(p1)*Math.cos(p2)*Math.sin(dl/2)*Math.sin(dl/2);
  return 2*r*Math.asin(Math.min(1,Math.sqrt(a)));
 }
 // One state line for the model / emergency face: numbers and
 // symbols only, ack count is received acks, never sends.
 static String report(int seq,long startedAt,long lastSentAt,
   int ackCount,int sends,long now,int batPct){
  if(seq<=0||startedAt<=0)return "sos=off";
  return "sos=#"+seq+" sends="+sends+" ack="+ackCount
   +" next~"+(nextInMs(now,startedAt,lastSentAt,batPct,
     ackCount>0)/1000)+"s";
 }
}
