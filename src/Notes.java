package dev.doit.orbit;
import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
final class Notes{
 final SharedPreferences p;
 final String alias="doit.local.notes.v2";
 Notes(SharedPreferences store){p=store;}
 String norm(String k){return k.toLowerCase(Locale.ROOT).replaceAll("[\\s.?!,]+","");}
 String digest(String s)throws Exception{return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8")),Base64.NO_WRAP);}
 SecretKey key()throws Exception{
  KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
  if(ks.containsAlias(alias))return (SecretKey)ks.getKey(alias,null);
  KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
  gen.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
  return gen.generateKey();
 }
 // All saved [name,value] pairs, decrypted in memory only.
 java.util.List<String[]> corpus(){
  java.util.List<String[]> out=new java.util.ArrayList<>();
  for(java.util.Map.Entry<String,?> e:p.getAll().entrySet()){
   if(!e.getKey().startsWith("rag.")||!(e.getValue() instanceof String))continue;
   try{
    String[] a=((String)e.getValue()).split(":");
    Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(a[0],2)));
    c.updateAAD(e.getKey().getBytes("UTF-8"));
    String plain=new String(c.doFinal(Base64.decode(a[1],2)),StandardCharsets.UTF_8);
    int nl=plain.indexOf('\n');
    if(nl>0)out.add(new String[]{plain.substring(0,nl),plain.substring(nl+1)});
   }catch(Exception ignored){}
  }
  return out;
 }
 String apply(String op,String k,String v)throws Exception{
  String name=norm(k);if(name.isEmpty()||name.length()>64)return "E_NAME";
  String h=digest(name),id="n2."+h,old="vhrx."+digest(k.trim()),prev="vhrx."+h;
  if(op.equals("delete")){
   p.edit().remove("rag."+h).apply();
   return p.edit().remove(id).remove(old).remove(prev).commit()?"deleted":"E_DELETE";
  }
  if(op.equals("find")){
   String text=p.getString(id,null);
   if(text==null){
    String raw=p.getString(old,p.getString(prev,null));
    if(raw==null)return "not-found";
    apply("save",k,raw);return raw;
   }
   String[] a=text.split(":");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
   c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(a[0],2)));c.updateAAD(id.getBytes("UTF-8"));
   return new String(c.doFinal(Base64.decode(a[1],2)),StandardCharsets.UTF_8);
  }
  if(v.length()>512||v.isEmpty())return "E_LENGTH";
  Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());c.updateAAD(id.getBytes("UTF-8"));
  String text=Base64.encodeToString(c.getIV(),2)+":"+Base64.encodeToString(c.doFinal(v.getBytes("UTF-8")),2);
  // Encrypted retrieval index (name+value, same key) for offline BM25.
  Cipher c2=Cipher.getInstance("AES/GCM/NoPadding");c2.init(Cipher.ENCRYPT_MODE,key());
  String rid="rag."+h;c2.updateAAD(rid.getBytes("UTF-8"));
  String rtext=Base64.encodeToString(c2.getIV(),2)+":"+Base64.encodeToString(
   c2.doFinal((k.trim()+"\n"+v).getBytes("UTF-8")),2);
  if(!p.edit().putString(id,text).putString(rid,rtext).remove(old).remove(prev).commit())return "E_SAVE";
  return "saved:"+k;
 }
}
