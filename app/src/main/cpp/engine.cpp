#include <jni.h>
#include <string>
#include <cstdio>
#include <unistd.h>
#include <cstdlib>
#include <cstdint>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>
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

struct Source {
    AVFormatContext* fmt = nullptr;
    AVIOContext* io = nullptr;
    AVCodecContext* dec = nullptr;
    int vi = -1;
    int fd = -1;
};

static bool openSource(int fd, Source& s) {
    s.fd = fd;
    s.fmt = avformat_alloc_context();
    uint8_t* buffer = (uint8_t*)av_malloc(65536);
    s.io = avio_alloc_context(buffer, 65536, 0, (void*)(intptr_t)fd, readCb, nullptr, seekCb);
    s.fmt->pb = s.io;
    if (avformat_open_input(&s.fmt, nullptr, nullptr, nullptr) < 0) return false;
    avformat_find_stream_info(s.fmt, nullptr);
    s.vi = av_find_best_stream(s.fmt, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    if (s.vi < 0) return false;
    AVStream* st = s.fmt->streams[s.vi];
    const AVCodec* codec = avcodec_find_decoder(st->codecpar->codec_id);
    if (!codec) return false;
    s.dec = avcodec_alloc_context3(codec);
    avcodec_parameters_to_context(s.dec, st->codecpar);
    s.dec->thread_count = 4;
    if (avcodec_open2(s.dec, codec, nullptr) < 0) return false;
    return true;
}

static void closeSource(Source& s) {
    if (s.dec) avcodec_free_context(&s.dec);
    if (s.fmt) avformat_close_input(&s.fmt);
    if (s.io) avio_context_free(&s.io);
    if (s.fd >= 0) close(s.fd);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineProbe(JNIEnv* env, jobject thiz, jint fd) {
    Source s;
    char out[256];
    if (!openSource(fd, s)) {
        snprintf(out, sizeof(out), "Engine: file nahi khuli");
        closeSource(s);
        return env->NewStringUTF(out);
    }
    int ai = av_find_best_stream(s.fmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    const char* aname = "no audio";
    if (ai >= 0) aname = avcodec_get_name(s.fmt->streams[ai]->codecpar->codec_id);
    AVStream* st = s.fmt->streams[s.vi];
    double fps = av_q2d(st->avg_frame_rate);
    double dur = s.fmt->duration > 0 ? s.fmt->duration / (double)AV_TIME_BASE : 0;
    snprintf(out, sizeof(out), "Engine: %s %dx%d %.3ffps %.1fs %s",
        avcodec_get_name(st->codecpar->codec_id),
        st->codecpar->width, st->codecpar->height, fps, dur, aname);
    closeSource(s);
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_redfcp_MainActivity_engineFrame(JNIEnv* env, jobject thiz, jint fd, jdouble seconds) {
    Source s;
    if (!openSource(fd, s)) {
        closeSource(s);
        return nullptr;
    }
    AVStream* st = s.fmt->streams[s.vi];
    int64_t target = (int64_t)(seconds / av_q2d(st->time_base));
    av_seek_frame(s.fmt, s.vi, target, AVSEEK_FLAG_BACKWARD);
    avcodec_flush_buffers(s.dec);

    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();
    AVFrame* chosen = nullptr;
    bool done = false;
    while (!done && av_read_frame(s.fmt, pkt) >= 0) {
        if (pkt->stream_index == s.vi) {
            if (avcodec_send_packet(s.dec, pkt) >= 0) {
                while (avcodec_receive_frame(s.dec, frame) >= 0) {
                    int64_t pts = frame->best_effort_timestamp;
                    if (chosen) av_frame_free(&chosen);
                    chosen = av_frame_clone(frame);
                    if (pts >= target) { done = true; break; }
                }
            }
        }
        av_packet_unref(pkt);
    }
    av_packet_free(&pkt);
    av_frame_free(&frame);
    if (!chosen) {
        closeSource(s);
        return nullptr;
    }
    int w = chosen->width;
    int h = chosen->height;
    uint8_t* rgba = (uint8_t*)malloc(w * h * 4);
    uint8_t* dstData[4] = { rgba, nullptr, nullptr, nullptr };
    int dstLines[4] = { w * 4, 0, 0, 0 };
    SwsContext* sws = sws_getContext(w, h, (AVPixelFormat)chosen->format,
        w, h, AV_PIX_FMT_RGBA, SWS_BILINEAR, nullptr, nullptr, nullptr);
    sws_scale(sws, chosen->data, chosen->linesize, 0, h, dstData, dstLines);
    sws_freeContext(sws);
    av_frame_free(&chosen);
    closeSource(s);

    jintArray result = env->NewIntArray(2 + w * h);
    jint* out = env->GetIntArrayElements(result, nullptr);
    out[0] = w;
    out[1] = h;
    for (int i = 0; i < w * h; i++) {
        uint8_t r = rgba[i * 4];
        uint8_t g = rgba[i * 4 + 1];
        uint8_t b = rgba[i * 4 + 2];
        out[2 + i] = (jint)(0xFF000000 | (r << 16) | (g << 8) | b);
    }
    env->ReleaseIntArrayElements(result, out, 0);
    free(rgba);
    return result;
}
