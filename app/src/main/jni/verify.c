#include <jni.h>
#include "monocypher-ed25519.h"

/* Firmware signing keys never enter this library. This interface checks
 * one signed 256-byte manifest against a separate release public key. */
JNIEXPORT jboolean JNICALL
Java_computer_jakub_hackmera_camera_PackageVerifier_nativeCheck(
    JNIEnv *env,jobject obj,jbyteArray public_key,jbyteArray header) {
    (void)obj;
    if(!public_key || !header || (*env)->GetArrayLength(env,public_key)!=32 ||
       (*env)->GetArrayLength(env,header)!=256) return JNI_FALSE;
    uint8_t pk[32],msg[256];
    (*env)->GetByteArrayRegion(env,public_key,0,32,(jbyte*)pk);
    if((*env)->ExceptionCheck(env)) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env,header,0,256,(jbyte*)msg);
    if((*env)->ExceptionCheck(env)) return JNI_FALSE;
    return crypto_ed25519_check(msg+192,pk,msg,192)==0?JNI_TRUE:JNI_FALSE;
}
