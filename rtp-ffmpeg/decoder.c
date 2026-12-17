#include <jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>
#ifdef __ANDROID__
#include <android/native_window_jni.h>
#endif

// 每个 Java 解码器独占一份上下文。调用方保证单线程访问，避免 release 与接收帧并发。
typedef struct {
    AVCodecContext *ctx;
    AVFrame *frame;
    struct SwsContext *scale;
    enum AVPixelFormat format;
#ifdef __ANDROID__
    ANativeWindow *window;
#endif
} Decoder;

static void fail(JNIEnv *env, const char *message) {
    if (!(*env)->ExceptionCheck(env))
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), message);
}

#define JNI(name) Java_rtp_FfmpegDecoder_##name

JNIEXPORT void JNICALL JNI(release)(JNIEnv *env, jclass cls, jlong handle) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    if (!d) return;
#ifdef __ANDROID__
    if (d->window) ANativeWindow_release(d->window);
#endif
    sws_freeContext(d->scale);
    av_frame_free(&d->frame);
    avcodec_free_context(&d->ctx);
    av_free(d);
}

JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jclass cls, jint codec, jint fmt, jobject surface) {
    // 下标与 Java 枚举 ordinal 一致，调整枚举顺序时必须同步更新两侧。
    enum AVCodecID ids[] = {AV_CODEC_ID_H264, AV_CODEC_ID_HEVC, AV_CODEC_ID_MJPEG};
    enum AVPixelFormat formats[] = {AV_PIX_FMT_YUV420P, AV_PIX_FMT_NV12, AV_PIX_FMT_RGBA};
    Decoder *d = av_mallocz(sizeof(*d));
    if (!d || codec < 0 || codec > 2 || fmt < 0 || fmt > 2) goto error;
    const AVCodec *c = avcodec_find_decoder(ids[codec]);
    if (!c || !(d->ctx = avcodec_alloc_context3(c)) || !(d->frame = av_frame_alloc())) goto error;
    d->ctx->max_pixels = 4096 * 2304;
    d->ctx->pkt_timebase = (AVRational){1, 1000000};
    d->ctx->thread_count = 1;
    d->format = formats[fmt];
    if (avcodec_open2(d->ctx, c, NULL) < 0) goto error;
#ifdef __ANDROID__
    if (surface && !(d->window = ANativeWindow_fromSurface(env, surface))) goto error;
#endif
    return (jlong)(intptr_t)d;
error:
    JNI(release)(env, cls, (jlong)(intptr_t)d);
    fail(env, "Failed to initialize FFmpeg");
    return 0;
}

JNIEXPORT void JNICALL JNI(send)(JNIEnv *env, jclass cls, jlong handle, jbyteArray bytes, jlong pts) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    // 空包通知解码器刷新有延迟的帧。av_new_packet 负责为压缩数据预留尾部填充。
    AVPacket *p = NULL;
    if (bytes) {
        int n = (*env)->GetArrayLength(env, bytes);
        p = av_packet_alloc();
        if (!p || n == 0 || av_new_packet(p, n) < 0) {
            av_packet_free(&p);
            fail(env, "Invalid access unit or out of memory");
            return;
        }
        (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)p->data);
        p->pts = pts;
    }
    int result = avcodec_send_packet(d->ctx, p);
    av_packet_free(&p);
    if (result < 0) fail(env, "FFmpeg rejected access unit");
}

// null means no output, empty array means rendered directly to the Surface.
JNIEXPORT jbyteArray JNICALL JNI(receive)(JNIEnv *env, jclass cls, jlong handle, jlongArray info) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    AVFrame *f = d->frame;
    int result = avcodec_receive_frame(d->ctx, f);
    if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) return NULL;
    if (result < 0) goto error;
    int w = f->width, h = f->height;
    d->scale = sws_getCachedContext(d->scale, w, h, f->format, w, h, d->format,
                                     SWS_BILINEAR, NULL, NULL, NULL);
    if (!d->scale) goto error;
    uint8_t *dst[4] = {0};
    int stride[4] = {0};
#ifdef __ANDROID__
    if (d->window) {
        ANativeWindow_Buffer b;
        if (ANativeWindow_setBuffersGeometry(d->window, w, h, WINDOW_FORMAT_RGBA_8888) ||
            ANativeWindow_lock(d->window, &b, NULL)) goto error;
        dst[0] = b.bits;
        // ANativeWindow stride 按像素计，sws_scale 的行跨度按字节计。
        stride[0] = b.stride * 4;
        int rows = b.width == w && b.height == h && b.format == WINDOW_FORMAT_RGBA_8888 ?
            sws_scale(d->scale, (const uint8_t *const *)f->data, f->linesize, 0, h, dst, stride) : 0;
        if (ANativeWindow_unlockAndPost(d->window) || rows != h) goto error;
        return (*env)->NewByteArray(env, 0);
    }
#endif
    // 缩放缓冲按 32 字节对齐，交给 Java 前按实际图像宽度去掉各平面的行填充。
    int size = av_image_get_buffer_size(d->format, w, h, 1);
    if (size <= 0 || av_image_alloc(dst, stride, w, h, d->format, 32) < 0) goto error;
    int rows = sws_scale(d->scale, (const uint8_t *const *)f->data, f->linesize, 0, h, dst, stride);
    jbyteArray output = (*env)->NewByteArray(env, size);
    jbyte *data = output ? (*env)->GetByteArrayElements(env, output, NULL) : NULL;
    int written = data ? av_image_copy_to_buffer((uint8_t *)data, size,
        (const uint8_t *const *)dst, stride, d->format, w, h, 1) : -1;
    if (data) (*env)->ReleaseByteArrayElements(env, output, data, 0);
    av_freep(&dst[0]);
    if (rows != h || written != size) goto error;
    jlong values[] = {w, h, f->pts};
    (*env)->SetLongArrayRegion(env, info, 0, 3, values);
    return output;
error:
    fail(env, "FFmpeg decoding, conversion or rendering failed");
    return NULL;
}
