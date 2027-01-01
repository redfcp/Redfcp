#include <jni.h>
#include <string>
#include <cstdio>
#include <unistd.h>
#include <cstdlib>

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

static int readCb(void* opaque, uint8_t* buf, int size) {
    int fd = (int)(intptr_t)opaque;
    int r = read(fd, buf, size);
    if (r == 0) return AVERROR_EOF;
    return r;
}

static int64_t seekCb(void* opaque, int64_t offset, int whence) {
    int fd = (int)(intptr_t)opaque;
    if (whence == AVSEEK_SIZE) {
        off_t cur = lseek(fd, 0, SEEK_CUR);
        off_t end = lseek(fd, 0, SEEK_END);
        lseek(fd, cur, SEEK_SET);
        return end;
    }
    return lseek(fd, offset, whence & ~AVSEEK_FORCE);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineProbe(JNIEnv* env, jobject thiz, jint fd) {
    AVFormatContext* fmt = avformat_alloc_context();
    uint8_t* buffer = (uint8_t*)av_malloc(65536);
    AVIOContext* io = avio_alloc_context(buffer, 65536, 0, (void*)(intptr_t)fd, readCb, nullptr, seekCb);
    fmt->pb = io;
    char out[256];
    if (avformat_open_input(&fmt, nullptr, nullptr, nullptr) < 0) {
        snprintf(out, sizeof(out), "Engine: file nahi khuli");
        close(fd);
        return env->NewStringUTF(out);
    }
    avformat_find_stream_info(fmt, nullptr);
    int vi = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    int ai = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    const char* vname = "?";
    const char* aname = "no audio";
    int w = 0, h = 0;
    double fps = 0;
    if (vi >= 0) {
        AVStream* st = fmt->streams[vi];
        vname = avcodec_get_name(st->codecpar->codec_id);
        w = st->codecpar->width;
        h = st->codecpar->height;
        fps = av_q2d(st->avg_frame_rate);
    }
    if (ai >= 0) {
        aname = avcodec_get_name(fmt->streams[ai]->codecpar->codec_id);
    }
    double dur = fmt->duration > 0 ? fmt->duration / (double)AV_TIME_BASE : 0;
    snprintf(out, sizeof(out), "Engine: %s %dx%d %.3ffps %.1fs %s", vname, w, h, fps, dur, aname);
    avformat_close_input(&fmt);
    avio_context_free(&io);
    close(fd);
    return env->NewStringUTF(out);
}
