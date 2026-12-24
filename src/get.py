import requests,concurrent.futures as cf,zipfile,os
def down(kv):
 k,u=kv
 try:
  r=requests.get(u,timeout=90,stream=True)
  print(k,r.status_code,flush=True);r.raise_for_status()
  with open(k+'.zip','wb') as f:
   for b in r.iter_content(1024*1024):f.write(b)
  z=zipfile.ZipFile(k+'.zip')
  print(k,z.namelist()[0],flush=True)
  z.extractall(k)
 except Exception as e:print(k,e,flush=True)
urls={'build':'https://dl.google.com/android/repository/build-tools_r35_windows.zip','platform':'https://dl.google.com/android/repository/platform-35_r02.zip','jdk':'https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip'}
if __name__=='__main__':list(cf.ThreadPoolExecutor().map(down,urls.items()))
