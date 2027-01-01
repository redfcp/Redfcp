#include <jni.h>
#include <string>
#include <cstdio>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineVersion(JNIEnv* env, jobject thiz) {
    char buf[128];
    unsigned v = avcodec_version();
    snprintf(buf, sizeof(buf), "FFmpeg %d.%d.%d", v >> 16, (v >> 8) & 0xff, v & 0xff);
    return env->NewStringUTF(buf);
}
