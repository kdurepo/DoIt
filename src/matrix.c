typedef float F4 __attribute__((vector_size(16)));
typedef void* (*Get)(void*,void*);
__attribute__((visibility("default"))) void Java_dev_doit_orbit_Q_matrix(void*** env,void*cls,void*buf,int offset,void*src,void*dst,int rows,int dim,int step){
 Get get=(Get)((*env)[230]);
 unsigned char *w=(unsigned char*)get(env,buf)+offset;
 float *x=get(env,src), *y=get(env,dst);
 for(int r=0;r<rows;r++){
  F4 sum={0};
  for(int i=0;i<dim;i+=32,w+=step){
   unsigned a=w[0]|w[1]<<8,e=a>>10&31,m=a&1023;
   union{unsigned u;float f;} v;
   v.u=((a&32768)<<16)|((e+112)<<23)|(m<<13);
   float d=e?v.f:(a>>15?-1:1)*(float)m*0x1p-24f;
   F4 t={0};
   if(step==18){
    _Pragma("unroll") for(int j=0;j<16;j++)t[j%4]+=x[i+j]*((w[2+j]&15)-8)+x[i+j+16]*((w[2+j]>>4)-8);
   }else{
    _Pragma("unroll") for(int j=0;j<32;j++)t[j%4]+=x[i+j]*(signed char)w[2+j];
   }
   sum+=t*d;
  }
  y[r]=sum[0]+sum[1]+sum[2]+sum[3];
 }
}

