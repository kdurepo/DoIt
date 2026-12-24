from sklearn.feature_extraction.text import CountVectorizer
from sklearn.metrics.pairwise import cosine_similarity
import json
groups=['전신 몸 보여줘|바디 메인 화면|홈으로|메인으로|신체 보기|인체 모델|아바타','움직임 분석|센서 상태|그래프 보여줘|내 동작|활동 그래프|가속도 확인','시스템 상태|저장 공간|토큰 보기|메모리 확인|기록 확인|브이에이치알엑스','자세 초기화|기준 자세|보정해|영점 조절|정면으로|자세 리셋','왼손 착용|왼쪽 손목|왼팔 선택','오른손 착용|오른쪽 손목|오른팔 선택','타이머 시작|집중 시작|분 타이머|초 타이머|분 재줘|초 재줘','타이머 중지|타이머 취소|시간 멈춰|타이머 정지','도움말|명령어 보기|뭐 할수있어|사용법']
v=CountVectorizer(analyzer='char',ngram_range=(1,2),binary=True)
a=[[s.replace(' ','') for s in g.split('|')] for g in groups]
v.fit(sum(a,[]))
with open('assets/intent.tsv','w',encoding='utf8') as f:
 for i,group in enumerate(a):
  x=v.transform(group).toarray()
  for j,k in enumerate(v.get_feature_names_out()):
   if x[:,j].sum():print(i,k,round(x[:,j].mean()*(2 if len(k)==2 else 1),5),sep='\\t'.replace('\\t',chr(9)),file=f)

