#include <jni.h>
#include <android/bitmap.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include "imaging/film.h"

int hm_legacy(u8*,int,int,const Look*);
static pthread_mutex_t work = PTHREAD_MUTEX_INITIALIZER;
_Static_assert(sizeof(Look)==16,"compatibility header");

static int check(JNIEnv *env,jobject bitmap,int w) {
    AndroidBitmapInfo info;
    return AndroidBitmap_getInfo(env,bitmap,&info)==ANDROID_BITMAP_RESULT_SUCCESS
        && (int)info.width==w && (int)info.height==w*3/4 && info.format==ANDROID_BITMAP_FORMAT_RGBA_8888
        && (int)info.stride==4*w;
}

JNIEXPORT jboolean JNICALL
Java_computer_jakub_hackmera_film_Engine_render(JNIEnv *env,jobject self,
        jbyteArray raw,jobject target,jint w,jbyteArray values,jboolean legacy) {
    (void) self;
    if((w!=960 && w!=800) || !check(env,target,w) || (*env)->GetArrayLength(env,values)!=56) return JNI_FALSE;
    if(!raw || (*env)->GetArrayLength(env,raw)!=1152000) return JNI_FALSE;
    Look l;
    Extra e;
    (*env)->GetByteArrayRegion(env,values,0,16,(jbyte*)&l);
    (*env)->GetByteArrayRegion(env,values,16,40,(jbyte*)&e);
    if(l.size<1 || l.size>4 || e.shadow_hue<0 || e.shadow_hue>23 || e.light_hue<0 || e.light_hue>23) return JNI_FALSE;
    const int h=w*3/4;
    int ok=0;
    u8 *frame=malloc(w*h*3/2);
    void *rgba=NULL;
    if(!frame) return JNI_FALSE;
    Scratch s;
    jbyte *input=(*env)->GetByteArrayElements(env,raw,NULL);
    if(!input) goto done;
    int valid=hm_raw((u8*)input,frame,w,&s);
    (*env)->ReleaseByteArrayElements(env,raw,input,JNI_ABORT);
    if(!valid) goto done;
    // Camera code shares static line buffers. Multiple Android previews can be in flight.
    pthread_mutex_lock(&work);
    valid=legacy?hm_legacy(frame,w,h,&l):hm_grade(frame,w,h,&l,&e);
    pthread_mutex_unlock(&work);
    if(!valid || AndroidBitmap_lockPixels(env,target,&rgba)!=0) goto done;
    hm_to_rgba(frame,rgba,w,h);
    AndroidBitmap_unlockPixels(env,target);
    ok=1;
done:
    free(frame);
    return ok?JNI_TRUE:JNI_FALSE;
}
