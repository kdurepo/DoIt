typedef void* P;
typedef void*** E;
typedef long long J;
extern P vosk_model_new(const char*);
extern void vosk_model_free(P);
extern P vosk_recognizer_new(P,float);
extern void vosk_recognizer_free(P);
extern int vosk_recognizer_accept_waveform(P,const char*,int);
extern const char* vosk_recognizer_final_result(P);
extern const char* vosk_recognizer_result(P);
#define API __attribute__((visibility("default")))
#define PTR(x) ((P)(unsigned long)(x))
#define CALL(i,T) ((T)(*e)[i])
API J Java_dev_doit_orbit_Voice_open(E e,P cls,P name){
 const char*path=CALL(169,const char*(*)(E,P,P))(e,name,0);
 if(!path)return 0;
 P m=vosk_model_new(path);
 CALL(170,void(*)(E,P,const char*))(e,name,path);
 return (J)(unsigned long)m;
}
API void Java_dev_doit_orbit_Voice_close(E e,P cls,J h){vosk_model_free(PTR(h));}
API J Java_dev_doit_orbit_Voice_start(E e,P cls,J h){return (J)(unsigned long)vosk_recognizer_new(PTR(h),16000.f);}
API int Java_dev_doit_orbit_Voice_accept(E e,P cls,J h,P data,int n){
 P a=CALL(230,P(*)(E,P))(e,data);
 return vosk_recognizer_accept_waveform(PTR(h),a,n);
}
API P Java_dev_doit_orbit_Voice_finish(E e,P cls,J h){
 const char*r=vosk_recognizer_final_result(PTR(h));
 P s=r?CALL(167,P(*)(E,const char*))(e,r):0;
 vosk_recognizer_free(PTR(h));return s;
}

API P Java_dev_doit_orbit_Voice_segment(E e,P cls,J h){
 const char*r=vosk_recognizer_result(PTR(h));
 return r?CALL(167,P(*)(E,const char*))(e,r):0;
}
