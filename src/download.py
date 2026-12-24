import requests,concurrent.futures as c,hashlib
def f(item):
 p,url=item
 r=requests.get("https://huggingface.co/Qwen/"+url,stream=True,timeout=150);print(r.status_code,p,flush=True);r.raise_for_status()
 with open(p,'wb') as g:
  for b in r.iter_content(1048576):g.write(b)
 print(p,hashlib.sha256(open(p,'rb').read()).hexdigest(),flush=True)
list(c.ThreadPoolExecutor().map(f,[('q.gguf','Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_0.gguf'),('assets/LICENSE.txt','Qwen2.5-0.5B-Instruct/resolve/main/LICENSE'),('tokenizer.json','Qwen2.5-0.5B-Instruct/resolve/main/tokenizer.json')]))
