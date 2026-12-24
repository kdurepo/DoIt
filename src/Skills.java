package dev.doit.orbit;
import java.util.*;
// Skill-spec accumulation: structure of screens that actually succeeded
// on this device (tools used + component kinds), never shipped examples
// and never content or numbers. A spec is stored only through the
// validation gate (valid surface, no invented numbers); reuse is a
// structural hint to the model, and the user can wipe all specs in
// settings. The app never modifies its own code: specs are data, and
// anything beyond data (new tools, code) needs a new build + approval.
final class Skills{
 static final int MAX=64;
 // intent -> coarse pattern: content words, order-free. No domain table.
 static String pattern(String intent){
  TreeSet<String> words=new TreeSet<>();
  for(String w:intent.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
   if(w.length()>=2)words.add(w);
  return String.join(" ",words);
 }
 static double overlap(String a,String b){
  if(a.isEmpty()||b.isEmpty())return 0;
  Set<String> sa=new HashSet<>(Arrays.asList(a.split(" ")));
  Set<String> sb=new HashSet<>(Arrays.asList(b.split(" ")));
  int hit=0;for(String w:sa)if(sb.contains(w))hit++;
  return (double)hit/Math.max(sa.size(),sb.size());
 }
 // Stored form, one spec per line: pattern \t tools \t comps \t ok \t fail
 static ArrayList<String[]> parse(String stored){
  ArrayList<String[]> out=new ArrayList<>();
  if(stored==null)return out;
  for(String line:stored.split("\n")){
   String[] f=line.split("\t",-1);
   if(f.length==5)out.add(f);
  }
  return out;
 }
 static String serialise(ArrayList<String[]> specs){
  StringBuilder b=new StringBuilder();
  for(String[] f:specs)b.append(String.join("\t",f)).append('\n');
  return b.toString();
 }
 // Validation gate + accumulation. Returns the new stored form.
 static String record(String stored,String intent,String tools,String comps,boolean ok){
  String pat=pattern(intent);
  if(pat.isEmpty())return stored==null?"":stored;
  ArrayList<String[]> specs=parse(stored);
  for(String[] f:specs){
   if(f[0].equals(pat)){
    if(ok){f[1]=tools;f[2]=comps;f[3]=String.valueOf(Integer.parseInt(f[3])+1);}
    else f[4]=String.valueOf(Integer.parseInt(f[4])+1);
    return serialise(prune(specs));
   }
  }
  if(ok)specs.add(new String[]{pat,tools,comps,"1","0"});
  return serialise(prune(specs));
 }
 // Drop specs that keep failing; cap total size (oldest first out).
 static ArrayList<String[]> prune(ArrayList<String[]> specs){
  specs.removeIf(f->Integer.parseInt(f[4])>=3&&Integer.parseInt(f[3])==0);
  while(specs.size()>MAX)specs.remove(0);
  return specs;
 }
 // Best structural hint for this intent, or null. Structure only.
 static String hint(String stored,String intent){
  String pat=pattern(intent);String[] best=null;double score=0.34;
  for(String[] f:parse(stored)){
   double sc=overlap(pat,f[0]);
   if(sc>score&&Integer.parseInt(f[3])>0){score=sc;best=f;}
  }
  if(best==null)return null;
  return "prior-structure tools="+best[1]+" comps="+best[2];
 }
}
