package dev.doit.orbit;
import java.util.*;
// Offline retrieval (Kiwix/Survival-RAG pattern, generic): BM25 over
// documents the wearer actually saved on this watch. No shipped
// knowledge base, no domain words: empty corpus -> no results, stated
// as such. Works in black mode with zero network.
final class Rag{
 static List<String> toks(String s){
  List<String> out=new ArrayList<>();
  if(s==null)return out;
  for(String w:s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
   if(w.length()>=2)out.add(w);
  // Korean has no spaces inside compounds: add char bigrams too.
  String flat=s.replaceAll("\\s+","");
  for(int i=0;i+1<flat.length();i++){
   String bg=flat.substring(i,i+2);
   if(bg.matches("[\\p{L}\\p{N}]{2}"))out.add(bg);
  }
  return out;
 }
 // docs: [name, text]. Returns indices best-first, score>0 only.
 static List<Integer> rank(String query,List<String[]> docs,int top){
  List<Integer> out=new ArrayList<>();
  if(docs.isEmpty())return out;
  List<String> q=toks(query);if(q.isEmpty())return out;
  int n=docs.size();double avg=0;
  List<List<String>> dt=new ArrayList<>();
  Map<String,Integer> df=new HashMap<>();
  for(String[] d:docs){
   List<String> t=toks(d[0]+" "+d[1]);dt.add(t);avg+=t.size();
   for(String w:new HashSet<>(t))df.merge(w,1,Integer::sum);
  }
  avg=Math.max(1,avg/n);
  double[] score=new double[n];
  for(String w:new HashSet<>(q)){
   int dfi=df.getOrDefault(w,0);if(dfi==0)continue;
   double idf=Math.log(1+(n-dfi+0.5)/(dfi+0.5));
   for(int i=0;i<n;i++){
    int tf=0;for(String t:dt.get(i))if(t.equals(w))tf++;
    if(tf==0)continue;
    double dl=dt.get(i).size();
    score[i]+=idf*tf*2.2/(tf+1.2*(0.25+0.75*dl/avg));
   }
  }
  Integer[] idx=new Integer[n];
  for(int i=0;i<n;i++)idx[i]=i;
  Arrays.sort(idx,(a,b)->Double.compare(score[b],score[a]));
  for(int i:idx){if(score[i]>0&&out.size()<top)out.add(i);}
  return out;
 }
}
