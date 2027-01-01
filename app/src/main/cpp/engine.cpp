#include <jni.h>
#include <unistd.h>
#include <cstring>
#include <string>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
#include <libavutil/imgutils.h>
}

struct Session {
    int fd = -1;
    AVFormatContext* fmt = nullptr;
    AVCodecContext* dec = nullptr;
    AVIOContext* avio = nullptr;
    SwsContext* sws = nullptr;
    int stream = -1;
    int outW = 0;
    int outH = 0;
};

static Session* g = nullptr;

static int readPacket(void* opaque, uint8_t* buf, int size) {
    int fd = (int)(intptr_t)opaque;
    ssize_t n = read(fd, buf, size);
    if (n == 0) return AVERROR_EOF;
    if (n < 0) return AVERROR(errno);
    return (int)n;
}

static int64_t seekPacket(void* opaque, int64_t offset, int whence) {
    int fd = (int)(intptr_t)opaque;
    if (whence == AVSEEK_SIZE) {
        off_t cur = lseek(fd, 0, SEEK_CUR);
        off_t end = lseek(fd, 0, SEEK_END);
        lseek(fd, cur, SEEK_SET);
        return end;
    }
    return lseek(fd, offset, whence);
}

static void closeSession() {
    if (!g) return;
    if (g->sws) sws_freeContext(g->sws);
    if (g->dec) avcodec_free_context(&g->dec);
    if (g->fmt) avformat_close_input(&g->fmt);
    if (g->avio) {
        av_freep(&g->avio->buffer);
        avio_context_free(&g->avio);
    }
    if (g->fd >= 0) close(g->fd);
    delete g;
    g = nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF("Engine 2.0");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineOpen(JNIEnv* env, jobject, jint fd) {
    closeSession();
    g = new Session();
    g->fd = fd;
    lseek(fd, 0, SEEK_SET);

    uint8_t* buffer = (uint8_t*)av_malloc(32768);
    g->avio = avio_alloc_context(buffer, 32768, 0,
        (void*)(intptr_t)fd, readPacket, nullptr, seekPacket);
    g->fmt = avformat_alloc_context();
    g->fmt->pb = g->avio;
    g->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;

    if (avformat_open_input(&g->fmt, nullptr, nullptr, nullptr) < 0) {
        closeSession();
        return env->NewStringUTF("File nahi khuli");
    }
    if (avformat_find_stream_info(g->fmt, nullptr) < 0) {
        closeSession();
        return env->NewStringUTF("Stream nahi mila");
    }
    for (unsigned i = 0; i < g->fmt->nb_streams; i++) {
        if (g->fmt->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) {
            g->stream = (int)i;
            break;
        }
    }
    if (g->stream < 0) {
        closeSession();
        return env->NewStringUTF("Video stream nahi");
    }
    AVCodecParameters* par = g->fmt->streams[g->stream]->codecpar;
    const AVCodec* codec = avcodec_find_decoder(par->codec_id);
    if (!codec) {
        closeSession();
        return env->NewStringUTF("Codec nahi mila");
    }
    g->dec = avcodec_alloc_context3(codec);
    avcodec_parameters_to_context(g->dec, par);
    g->dec->thread_count = 4;
    if (avcodec_open2(g->dec, codec, nullptr) < 0) {
        closeSession();
        return env->NewStringUTF("Decoder nahi khula");
    }
    g->outW = 960;
    g->outH = (960 * g->dec->height / g->dec->width) & ~1;
    if (g->outH < 2) g->outH = 2;

    std::string info = std::string(codec->name) + " " +
        std::to_string(g->dec->width) + "x" + std::to_string(g->dec->height);
    return env->NewStringUTF(info.c_str());
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_redfcp_MainActivity_engineFrame(JNIEnv* env, jobject, jdouble seconds) {
    if (!g || !g->dec) return nullptr;
    AVStream* st = g->fmt->streams[g->stream];
    int64_t target = (int64_t)(seconds / av_q2d(st->time_base));

    av_seek_frame(g->fmt, g->stream, target, AVSEEK_FLAG_BACKWARD);
    avcodec_flush_buffers(g->dec);

    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();
    AVFrame* chosen = nullptr;

    while (av_read_frame(g->fmt, pkt) >= 0) {
        if (pkt->stream_index != g->stream) {
            av_packet_unref(pkt);
            continue;
        }
        if (avcodec_send_packet(g->dec, pkt) == 0) {
            while (avcodec_receive_frame(g->dec, frame) == 0) {
                int64_t pts = frame->best_effort_timestamp;
                int64_t halfFrame = (int64_t)(0.5 / 24.0 / av_q2d(st->time_base));
                if (pts >= target - halfFrame) {
                    chosen = av_frame_clone(frame);
                    break;
                }
            }
        }
        av_packet_unref(pkt);
        if (chosen) break;
    }
    av_packet_free(&pkt);
    av_frame_free(&frame);
    if (!chosen) return nullptr;

    if (!g->sws) {
        g->sws = sws_getContext(chosen->width, chosen->height,
            (AVPixelFormat)chosen->format, g->outW, g->outH,
            AV_PIX_FMT_RGBA, SWS_BILINEAR, nullptr, nullptr, nullptr);
    }
    uint8_t* dst[4] = {nullptr};
    int dstStride[4] = {0};
    av_image_alloc(dst, dstStride, g->outW, g->outH, AV_PIX_FMT_RGBA, 1);
    sws_scale(g->sws, chosen->data, chosen->linesize, 0,
        chosen->height, dst, dstStride);
    av_frame_free(&chosen);

    int total = 2 + g->outW * g->outH;
    jintArray result = env->NewIntArray(total);
    jint* out = env->GetIntArrayElements(result, nullptr);
    out[0] = g->outW;
    out[1] = g->outH;
    for (int y = 0; y < g->outH; y++) {
        uint8_t* row = dst[0] + y * dstStride[0];
        for (int x = 0; x < g->outW; x++) {
            uint8_t r = row[x * 4];
            uint8_t gg = row[x * 4 + 1];
            uint8_t b = row[x * 4 + 2];
            out[2 + y * g->outW + x] =
                (jint)(0xFF000000u | (r << 16) | (gg << 8) | b);
        }
    }
    env->ReleaseIntArrayElements(result, out, 0);
    av_freep(&dst[0]);
    return result;
}
