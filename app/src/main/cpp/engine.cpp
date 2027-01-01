#include <jni.h>
#include <string>

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineVersion(JNIEnv* env, jobject thiz) {
    std::string s = "Engine chal gaya";
    return env->NewStringUTF(s.c_str());
}
