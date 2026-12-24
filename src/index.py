import gguf,json
g=gguf.GGUFReader('q.gguf')
with open('assets/weights.tsv','w') as f:
 for t in g.tensors:
  assert t.tensor_type.name in ('Q4_0','Q8_0','F32')
  print(t.name,t.data_offset,t.tensor_type.name,sep='\t',file=f)
d=json.load(open('tokenizer.json',encoding='utf8'))['model']
a=list(range(33,127))+list(range(161,173))+list(range(174,256))
b=a+[x for x in range(256) if x not in a]
m=dict(zip(map(chr,a+list(range(256,256+256-len(a)))),b))
with open('assets/bpe.bin','wb') as f:
 for i,(k,j) in enumerate(sorted(d['vocab'].items(),key=lambda x:x[1])):
  raw=bytes(m[c] for c in k)
  assert j==i and len(raw)<256
  f.write(bytes([len(raw)])+raw)
print(i)
