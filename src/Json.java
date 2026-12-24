package dev.doit.orbit;
import java.util.*;
// Minimal JSON parser/serializer for A2UI messages. Objects keep insertion
// order; numbers are Double; no external dependency on the watch.
final class Json{
 static final class P{
  final String s;int i;
  P(String s,int i){this.s=s;this.i=i;}
  void ws(){while(i<s.length()&&s.charAt(i)<=' ')i++;}
  Object value(){return value(0);}
  Object value(int depth){
   if(depth>64)throw new IllegalArgumentException("too deep");
   ws();if(i>=s.length())throw new IllegalArgumentException("eof");
   char c=s.charAt(i);
   if(c=='{'){
    i++;LinkedHashMap<String,Object> m=new LinkedHashMap<>();ws();
    if(i<s.length()&&s.charAt(i)=='}'){i++;return m;}
    while(true){
     ws();String k=string();ws();
     if(i>=s.length()||s.charAt(i)!=':')throw new IllegalArgumentException("colon");
     i++;m.put(k,value(depth+1));ws();
     if(i>=s.length())throw new IllegalArgumentException("eof obj");
     char d=s.charAt(i++);
     if(d=='}')return m;
     if(d!=',')throw new IllegalArgumentException("comma");
    }
   }
   if(c=='['){
    i++;ArrayList<Object> a=new ArrayList<>();ws();
    if(i<s.length()&&s.charAt(i)==']'){i++;return a;}
    while(true){
     a.add(value(depth+1));ws();
     if(i>=s.length())throw new IllegalArgumentException("eof arr");
     char d=s.charAt(i++);
     if(d==']')return a;
     if(d!=',')throw new IllegalArgumentException("comma");
    }
   }
   if(c=='"')return string();
   if(s.startsWith("true",i)){i+=4;return Boolean.TRUE;}
   if(s.startsWith("false",i)){i+=5;return Boolean.FALSE;}
   if(s.startsWith("null",i)){i+=4;return null;}
   int st=i;
   while(i<s.length()&&"-+0123456789.eE".indexOf(s.charAt(i))>=0)i++;
   if(st==i)throw new IllegalArgumentException("bad value at "+i);
   return Double.parseDouble(s.substring(st,i));
  }
  String string(){
   if(i>=s.length()||s.charAt(i)!='"')throw new IllegalArgumentException("string");
   i++;StringBuilder b=new StringBuilder();
   while(i<s.length()){
    char c=s.charAt(i++);
    if(c=='"')return b.toString();
    if(c=='\\'){
     if(i>=s.length())break;
     char e=s.charAt(i++);
     switch(e){
      case 'n':b.append('\n');break;
      case 't':b.append('\t');break;
      case 'r':b.append('\r');break;
      case 'b':b.append('\b');break;
      case 'f':b.append('\f');break;
      case 'u':
       if(i+4>s.length())throw new IllegalArgumentException("unicode");
       b.append((char)Integer.parseInt(s.substring(i,i+4),16));i+=4;break;
      default:b.append(e);
     }
    }else b.append(c);
   }
   throw new IllegalArgumentException("unterminated string");
  }
 }
 static Object parse(String s){
  P p=new P(s,0);Object v=p.value();p.ws();
  if(p.i<s.length())throw new IllegalArgumentException("trailing");
  return v;
 }
 // Best-effort close of a truncated JSON text (streaming partial output):
 // ends an open string, closes open brackets, and if the tail still does
 // not parse, drops the last comma-separated fragment and retries.
 static String repair(String s){
  String t=s;
  for(int attempt=0;attempt<24;attempt++){
   String closed=close(t);
   try{parse(closed);return closed;}
   catch(Exception e){
    int cut=Math.max(t.lastIndexOf(','),t.lastIndexOf(':'));
    if(cut<=0)return closed;
    t=t.substring(0,cut);
   }
  }
  return close(t);
 }
 static String close(String s){
  StringBuilder b=new StringBuilder(s);
  ArrayList<Character> stack=new ArrayList<>();
  boolean inStr=false,esc=false;
  for(int i=0;i<s.length();i++){
   char c=s.charAt(i);
   if(inStr){
    if(esc)esc=false;
    else if(c=='\\')esc=true;
    else if(c=='"')inStr=false;
   }else if(c=='"')inStr=true;
   else if(c=='{'||c=='[')stack.add(c);
   else if(c=='}'||c==']'){
    if(!stack.isEmpty())stack.remove(stack.size()-1);
   }
  }
  if(esc)b.append(' ');
  if(inStr)b.append('"');
  String t=b.toString().trim();
  while(t.endsWith(",")||t.endsWith(":"))t=t.substring(0,t.length()-1).trim();
  b=new StringBuilder(t);
  for(int i=stack.size()-1;i>=0;i--)b.append(stack.get(i)=='{'?'}':']');
  return b.toString();
 }
 @SuppressWarnings("unchecked")
 static Map<String,Object> obj(Object v){
  return v instanceof Map?(Map<String,Object>)v:null;
 }
 @SuppressWarnings("unchecked")
 static List<Object> arr(Object v){
  return v instanceof List?(List<Object>)v:null;
 }
 static String str(Object v){
  if(v==null)return null;
  if(v instanceof String)return (String)v;
  if(v instanceof Double){
   double d=(Double)v;
   if(d==Math.rint(d)&&Math.abs(d)<1e15)return String.valueOf((long)d);
   return String.valueOf(d);
  }
  if(v instanceof Boolean)return v.toString();
  return stringify(v);
 }
 static String stringify(Object v){
  StringBuilder b=new StringBuilder();write(v,b);return b.toString();
 }
 static void write(Object v,StringBuilder b){
  if(v==null)b.append("null");
  else if(v instanceof String){
   b.append('"');
   for(char c:((String)v).toCharArray()){
    if(c=='"'||c=='\\')b.append('\\').append(c);
    else if(c=='\n')b.append("\\n");
    else if(c=='\t')b.append("\\t");
    else if(c=='\r')b.append("\\r");
    else if(c<0x20)b.append(String.format("\\u%04x",(int)c));
    else b.append(c);
   }
   b.append('"');
  }else if(v instanceof Map){
   b.append('{');boolean first=true;
   for(Map.Entry<?,?> e:((Map<?,?>)v).entrySet()){
    if(!first)b.append(',');first=false;
    write(String.valueOf(e.getKey()),b);b.append(':');write(e.getValue(),b);
   }
   b.append('}');
  }else if(v instanceof List){
   b.append('[');boolean first=true;
   for(Object o:(List<?>)v){if(!first)b.append(',');first=false;write(o,b);}
   b.append(']');
  }else if(v instanceof Double){
   double d=(Double)v;
   if(d==Math.rint(d)&&Math.abs(d)<1e15)b.append((long)d);else b.append(d);
  }else b.append(v);
 }
 // JSON Pointer (RFC 6901) read; null when absent.
 static Object pointerGet(Object root,String path){
  if(path==null||path.isEmpty()||path.equals("/"))return root;
  Object cur=root;
  for(String raw:path.split("/")){
   if(raw.isEmpty())continue;
   String key=raw.replace("~1","/").replace("~0","~");
   if(cur instanceof Map)cur=((Map<?,?>)cur).get(key);
   else if(cur instanceof List){
    try{cur=((List<?>)cur).get(Integer.parseInt(key));}
    catch(Exception e){return null;}
   }else return null;
   if(cur==null)return null;
  }
  return cur;
 }
 // JSON Pointer write into a root object; null value deletes the key
 // (A2UI updateDataModel semantics).
 @SuppressWarnings("unchecked")
 static void pointerSet(Map<String,Object> root,String path,Object value){
  if(path==null||path.isEmpty()||path.equals("/")){
   root.clear();
   Map<String,Object> m=obj(value);
   if(m!=null)root.putAll(m);
   return;
  }
  String[] parts=path.split("/");
  Map<String,Object> cur=root;
  for(int i=1;i<parts.length-1;i++){
   String key=parts[i].replace("~1","/").replace("~0","~");
   Map<String,Object> next=obj(cur.get(key));
   if(next==null){next=new LinkedHashMap<>();cur.put(key,next);}
   cur=next;
  }
  String last=parts[parts.length-1].replace("~1","/").replace("~0","~");
  if(value==null)cur.remove(last);else cur.put(last,value);
 }
}
