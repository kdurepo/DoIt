import requests,concurrent.futures as cf,zipfile
def get(z):
 k,u=z
 r=requests.get(u,timeout=55)
 print(k,r.status_code,len(r.content),flush=True)
 if r.ok:
  open(k+'.zip','wb').write(r.content)
  with zipfile.ZipFile(k+'.zip') as f:f.extractall(k)
list(cf.ThreadPoolExecutor().map(get,{'ko':'https://alphacephei.com/vosk/models/vosk-model-small-ko-0.22.zip','vosk':'https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar'}.items()))
