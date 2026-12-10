#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace {
constexpr int margin=32;
template<typename Array, typename T> struct Elements;
template<> struct Elements<jfloatArray,jfloat> {
    JNIEnv* env; jfloatArray array; jfloat* ptr; jint mode;
    Elements(JNIEnv* e,jfloatArray a,jint m):env(e),array(a),ptr(e->GetFloatArrayElements(a,nullptr)),mode(m){}
    ~Elements(){ if(ptr) env->ReleaseFloatArrayElements(array,ptr,mode); }
};
template<> struct Elements<jintArray,jint> {
    JNIEnv* env; jintArray array; jint* ptr;
    Elements(JNIEnv* e,jintArray a):env(e),array(a),ptr(e->GetIntArrayElements(a,nullptr)){}
    ~Elements(){ if(ptr) env->ReleaseIntArrayElements(array,ptr,0); }
};
// Java Math.rint semantics without dependence on the device floating-point rounding mode.
inline int round_even(double x) {
    const int low=static_cast<int>(x);
    const double fraction=x-low;
    return low+(fraction>0.5 || (fraction==0.5 && (low&1)));
}
inline int pixel(float x) {
    return round_even(static_cast<double>(std::clamp(x,0.0f,1.0f))*255.0);
}
inline jint argb(int r,int g,int b) {
    return static_cast<jint>(0xff000000u | (static_cast<uint32_t>(r)<<16) |
                             (static_cast<uint32_t>(g)<<8) | static_cast<uint32_t>(b));
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_kitsunescan_restoration_NativeBlend_accumulateNative(JNIEnv* env,jobject,jfloatArray band,jfloatArray rgb,
    jfloatArray scores,jfloatArray weights,jint w,jint h,jint x,jint y,jint tile,jint halo,jboolean reducedScores) {
    Elements<jfloatArray,jfloat> B(env,band,0); if(!B.ptr) return JNI_FALSE;
    Elements<jfloatArray,jfloat> R(env,rgb,JNI_ABORT); if(!R.ptr) return JNI_FALSE;
    Elements<jfloatArray,jfloat> S(env,scores,JNI_ABORT); if(!S.ptr) return JNI_FALSE;
    Elements<jfloatArray,jfloat> W(env,weights,JNI_ABORT); if(!W.ptr) return JNI_FALSE;
    const int step=tile-2*halo, area=tile*tile;
    const int left=std::max(0,x-margin),right=std::min(w,x+step+margin);
    for(int gy=std::max(0,y-margin);gy<std::min(h,y+step+margin);++gy) {
        int by=gy-y+margin;
        int p=(gy-y+halo)*tile+left-x+halo;
        int b=(by*w+left)*5, wx=left-x+margin;
        for(int gx=left;gx<right;++gx,++p,b+=5,++wx) {
            const float weight=W.ptr[by]*W.ptr[wx];
            const float red=R.ptr[p],green=R.ptr[p+area],blue=R.ptr[p+2*area];
            const float score=reducedScores?S.ptr[p]:(S.ptr[p]+S.ptr[p+area]+S.ptr[p+2*area])/3.0f;
            if(!std::isfinite(red)||!std::isfinite(green)||!std::isfinite(blue)||!std::isfinite(score)) return JNI_FALSE;
            B.ptr[b]+=pixel(red)*weight;
            B.ptr[b+1]+=pixel(green)*weight;
            B.ptr[b+2]+=pixel(blue)*weight;
            B.ptr[b+3]+=std::clamp(score,0.0f,1.0f)*weight;
            B.ptr[b+4]+=weight;
        }
    }
    return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_kitsunescan_restoration_NativeBlend_finishNative(JNIEnv* env,jobject,jfloatArray band,jintArray pixels,
    jintArray mask,jint w,jint y,jint first,jint end) {
    Elements<jfloatArray,jfloat> B(env,band,JNI_ABORT); if(!B.ptr) return JNI_FALSE;
    Elements<jintArray,jint> P(env,pixels); if(!P.ptr) return JNI_FALSE;
    Elements<jintArray,jint> M(env,mask); if(!M.ptr) return JNI_FALSE;
    for(int gy=first;gy<end;++gy) for(int gx=0;gx<w;++gx) {
        const int b=((gy-y+margin)*w+gx)*5;
        const float weight=B.ptr[b+4];
        if(!(weight>0) || !std::isfinite(weight)) return JNI_FALSE;
        int colors[3];
        for(int c=0;c<3;++c) {
            float v=B.ptr[b+c]/weight;
            if(!std::isfinite(v)) return JNI_FALSE;
            colors[c]=round_even(std::clamp(v,0.0f,255.0f));
        }
        const float score=B.ptr[b+3]/weight;
        if(!std::isfinite(score)) return JNI_FALSE;
        const int s=pixel(score);
        P.ptr[gy*w+gx]=argb(colors[0],colors[1],colors[2]);
        M.ptr[gy*w+gx]=argb(s,s,s);
    }
    return JNI_TRUE;
}
