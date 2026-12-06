#include <jni.h>

JNIEXPORT void JNICALL Java_com_winlator_XrActivity_init(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
}

JNIEXPORT void JNICALL Java_com_winlator_XrActivity_bindFramebuffer(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
}

JNIEXPORT jint JNICALL Java_com_winlator_XrActivity_getWidth(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    return 0;
}

JNIEXPORT jint JNICALL Java_com_winlator_XrActivity_getHeight(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    return 0;
}

JNIEXPORT jboolean JNICALL Java_com_winlator_XrActivity_beginFrame(JNIEnv *env, jobject obj, jboolean immersive, jboolean sbs) {
    (void)env;
    (void)obj;
    (void)immersive;
    (void)sbs;
    return JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_winlator_XrActivity_endFrame(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
}

JNIEXPORT jfloatArray JNICALL Java_com_winlator_XrActivity_getAxes(JNIEnv *env, jobject obj) {
    (void)obj;
    return (*env)->NewFloatArray(env, 0);
}

JNIEXPORT jbooleanArray JNICALL Java_com_winlator_XrActivity_getButtons(JNIEnv *env, jobject obj) {
    (void)obj;
    return (*env)->NewBooleanArray(env, 0);
}
