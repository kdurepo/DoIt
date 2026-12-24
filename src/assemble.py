import zipfile,shutil
for x in ['Mini','Full']:
 p=x+'-raw.apk'
 shutil.copyfile('base.apk',p)
 with zipfile.ZipFile(p,'a') as z:
  z.write('dex/classes.dex','classes.dex',compress_type=8)
  z.write('ko.zip','assets/ko.zip',compress_type=0)
  for arch in ['arm64-v8a','armeabi-v7a']:
   z.write('lib/'+arch+'/liborbit.so',compress_type=8)
   z.write('lib/'+arch+'/libvoice.so',compress_type=8)
   z.write('vosk/jni/'+arch+'/libvosk.so','lib/'+arch+'/libvosk.so',compress_type=8)
  if x=='Full':z.write('q.gguf','assets/q.gguf',compress_type=0)
