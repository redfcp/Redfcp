#include <jni.h>
#include <unistd.h>
#include <cstring>
#include <string>
#include <vector>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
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
static Session* ga = nullptr;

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

static void closeSession(Session*& s) {
    if (!s) return;
    if (s->sws) sws_freeContext(s->sws);
    if (s->dec) avcodec_free_context(&s->dec);
    if (s->fmt) avformat_close_input(&s->fmt);
    if (s->avio) {
        av_freep(&s->avio->buffer);
        avio_context_free(&s->avio);
    }
    if (s->fd >= 0) close(s->fd);
    delete s;
    s = nullptr;
}

static Session* openSession(int fd, AVMediaType type, std::string& info) {
    Session* s = new Session();
    s->fd = fd;
    lseek(fd, 0, SEEK_SET);
    uint8_t* buffer = (uint8_t*)av_malloc(32768);
    s->avio = avio_alloc_context(buffer, 32768, 0,
        (void*)(intptr_t)fd, readPacket, nullptr, seekPacket);
    s->fmt = avformat_alloc_context();
    s->fmt->pb = s->avio;
    s->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (avformat_open_input(&s->fmt, nullptr, nullptr, nullptr) < 0) {
        info = "File nahi khuli";
        closeSession(s);
        return nullptr;
    }
    if (avformat_find_stream_info(s->fmt, nullptr) < 0) {
        info = "Stream nahi mila";
        closeSession(s);
        return nullptr;
    }
    for (unsigned i = 0; i < s->fmt->nb_streams; i++) {
        if (s->fmt->streams[i]->codecpar->codec_type == type) {
            s->stream = (int)i;
            break;
        }
    }
    if (s->stream < 0) {
        info = "Stream nahi";
        closeSession(s);
        return nullptr;
    }
    AVCodecParameters* par = s->fmt->streams[s->stream]->codecpar;
    const AVCodec* codec = avcodec_find_decoder(par->codec_id);
    if (!codec) {
        info = "Codec nahi mila";
        closeSession(s);
        return nullptr;
    }
    s->dec = avcodec_alloc_context3(codec);
    avcodec_parameters_to_context(s->dec, par);
    s->dec->thread_count = 4;
    if (avcodec_open2(s->dec, codec, nullptr) < 0) {
        info = "Decoder nahi khula";
        closeSession(s);
        return nullptr;
    }
    info = codec->name;
    return s;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF("Engine 2.1");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineOpen(JNIEnv* env, jobject, jint fd) {
    closeSession(g);
    std::string info;
    g = openSession(fd, AVMEDIA_TYPE_VIDEO, info);
    if (!g) return env->NewStringUTF(info.c_str());
    g->outW = 960;
    g->outH = (960 * g->dec->height / g->dec->width) & ~1;
    if (g->outH < 2) g->outH = 2;
    info += " " + std::to_string(g->dec->width) + "x" +
        std::to_string(g->dec->height);
    return env->NewStringUTF(info.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_redfcp_MainActivity_engineAudioOpen(JNIEnv* env, jobject, jint fd) {
    closeSession(ga);
    std::string info;
    ga = openSession(fd, AVMEDIA_TYPE_AUDIO, info);
    if (!ga) return env->NewStringUTF(info.c_str());
    info += " " + std::to_string(ga->dec->sample_rate) + "Hz";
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

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_redfcp_MainActivity_engineAudioChunk(JNIEnv* env, jobject,
        jdouble seconds, jdouble duration) {
    int wantSamples = (int)(duration * 48000);
    std::vector<int16_t> out(wantSamples * 2, 0);
    if (!ga || !ga->dec) {
        jshortArray r = env->NewShortArray((jsize)out.size());
        env->SetShortArrayRegion(r, 0, (jsize)out.size(), out.data());
        return r;
    }
    AVStream* st = ga->fmt->streams[ga->stream];
    int64_t target = (int64_t)(seconds / av_q2d(st->time_base));
    av_seek_frame(ga->fmt, ga->stream, target, AVSEEK_FLAG_BACKWARD);
    avcodec_flush_buffers(ga->dec);

    SwrContext* swr = nullptr;
    AVChannelLayout outLayout = AV_CHANNEL_LAYOUT_STEREO;
    swr_alloc_set_opts2(&swr, &outLayout, AV_SAMPLE_FMT_S16, 48000,
        &ga->dec->ch_layout, ga->dec->sample_fmt, ga->dec->sample_rate,
        0, nullptr);
    swr_init(swr);

    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();
    int filled = 0;
    bool started = false;
    while (filled < wantSamples && av_read_frame(ga->fmt, pkt) >= 0) {
        if (pkt->stream_index != ga->stream) {
            av_packet_unref(pkt);
            continue;
        }
        if (avcodec_send_packet(ga->dec, pkt) == 0) {
            while (avcodec_receive_frame(ga->dec, frame) == 0) {
                double frameSec = frame->best_effort_timestamp * av_q2d(st->time_base);
                double frameDur = (double)frame->nb_samples / ga->dec->sample_rate;
                if (!started && frameSec + frameDur <= seconds) continue;
                int skip = 0;
                if (!started) {
                    skip = (int)((seconds - frameSec) * 48000);
                    if (skip < 0) skip = 0;
                    started = true;
                }
                int maxOut = swr_get_out_samples(swr, frame->nb_samples);
                std::vector<int16_t> buf(maxOut * 2);
                uint8_t* dstPtr = (uint8_t*)buf.data();
                int got = swr_convert(swr, &dstPtr, maxOut,
                    (const uint8_t**)frame->data, frame->nb_samples);
                for (int i = skip; i < got && filled < wantSamples; i++) {
                    out[filled * 2] = buf[i * 2];
                    out[filled * 2 + 1] = buf[i * 2 + 1];
                    filled++;
                }
                if (filled >= wantSamples) break;
            }
        }
        av_packet_unref(pkt);
    }
    av_packet_free(&pkt);
    av_frame_free(&frame);
    swr_free(&swr);
    jshortArray r = env->NewShortArray((jsize)out.size());
    env->SetShortArrayRegion(r, 0, (jsize)out.size(), out.data());
    return r;
}
