/*
 * Native display path for the YmirOS Thor app.
 *
 * QEMU publishes both AuroraOS screens into a shared file on every VBlank.
 * This library maps that file and copies RGBA8888 rows into the Android
 * Surface of each Thor screen. All calls run on the Android main thread.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define FB_MAGIC       0x42464d59u
#define FB_VERSION     1u
#define FB_HEADER_SIZE 64
#define TOP_W 400
#define TOP_H 240
#define BOT_W 320
#define BOT_H 240

typedef struct {
    int fd;
    uint8_t *map;
    size_t size;
    ANativeWindow *window;
    int which;
    uint32_t last_seq;
    uint64_t posted;
} YmirScreen;

static YmirScreen *screen_from_handle(jlong handle) {
    return (YmirScreen *)(intptr_t)handle;
}

static int header_ok(const YmirScreen *s) {
    const uint32_t *h = (const uint32_t *)s->map;
    return h[0] == FB_MAGIC && h[1] == FB_VERSION &&
           h[2] == TOP_W && h[3] == TOP_H &&
           h[4] == BOT_W && h[5] == BOT_H;
}

static uint32_t load_seq(const YmirScreen *s) {
    const uint32_t *h = (const uint32_t *)s->map;
    return __atomic_load_n(&h[6], __ATOMIC_ACQUIRE);
}

JNIEXPORT jlong JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeCreate(JNIEnv *env, jclass cls,
                                                 jstring path, jint which) {
    (void)cls;
    if (which != 0 && which != 1) {
        return 0;
    }
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (p == NULL) {
        return 0;
    }
    int fd = open(p, O_RDONLY);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (fd < 0) {
        return 0;
    }
    size_t need = FB_HEADER_SIZE + (size_t)TOP_W * TOP_H * 4
                                 + (size_t)BOT_W * BOT_H * 4;
    struct stat st;
    if (fstat(fd, &st) != 0 || (size_t)st.st_size < need) {
        close(fd);
        return 0;
    }
    void *map = mmap(NULL, need, PROT_READ, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) {
        close(fd);
        return 0;
    }
    YmirScreen *s = calloc(1, sizeof(*s));
    if (s == NULL) {
        munmap(map, need);
        close(fd);
        return 0;
    }
    s->fd = fd;
    s->map = map;
    s->size = need;
    s->which = which;
    s->window = NULL;
    s->last_seq = 0;
    return (jlong)(intptr_t)s;
}

JNIEXPORT void JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeAttach(JNIEnv *env, jclass cls,
                                                 jlong handle, jobject surface) {
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL || surface == NULL) {
        return;
    }
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (window == NULL) {
        return;
    }
    int w = s->which == 0 ? TOP_W : BOT_W;
    int h = s->which == 0 ? TOP_H : BOT_H;
    ANativeWindow_setBuffersGeometry(window, w, h, WINDOW_FORMAT_RGBA_8888);
    if (s->window != NULL) {
        ANativeWindow_release(s->window);
    }
    s->window = window;
    s->last_seq = 0;
}

JNIEXPORT void JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeDetach(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL || s->window == NULL) {
        return;
    }
    ANativeWindow_release(s->window);
    s->window = NULL;
    s->last_seq = 0;
}

JNIEXPORT jboolean JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeDraw(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL || !header_ok(s)) {
        return JNI_FALSE;
    }
    uint32_t seq = load_seq(s);
    if (seq == 0) {
        return JNI_FALSE;
    }
    ANativeWindow *window = s->window;
    if (window == NULL) {
        return JNI_TRUE;
    }
    if (seq == s->last_seq) {
        return JNI_TRUE;
    }
    int w = s->which == 0 ? TOP_W : BOT_W;
    int h = s->which == 0 ? TOP_H : BOT_H;
    size_t offset = FB_HEADER_SIZE
                    + (s->which == 0 ? 0 : (size_t)TOP_W * TOP_H * 4);
    const uint8_t *src = s->map + offset;
    if (ANativeWindow_setBuffersGeometry(window, w, h, WINDOW_FORMAT_RGBA_8888) != 0) {
        return JNI_TRUE;
    }
    ANativeWindow_Buffer buffer;
    if (ANativeWindow_lock(window, &buffer, NULL) != 0) {
        return JNI_TRUE;
    }
    int copy_w = buffer.width < w ? buffer.width : w;
    int copy_h = buffer.height < h ? buffer.height : h;
    size_t row_bytes = (size_t)copy_w * 4;
    for (int attempt = 0; attempt < 2; attempt++) {
        uint8_t *dst = (uint8_t *)buffer.bits;
        for (int y = 0; y < copy_h; y++) {
            memcpy(dst + (size_t)y * buffer.stride * 4,
                   src + (size_t)y * (size_t)w * 4, row_bytes);
        }
        uint32_t after = load_seq(s);
        if (after == seq) {
            break;
        }
        seq = after;
    }
    ANativeWindow_unlockAndPost(window);
    s->last_seq = seq;
    s->posted++;
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeSeq(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL || s->map == NULL || !header_ok(s)) {
        return 0;
    }
    return (jlong)load_seq(s);
}

JNIEXPORT jlong JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativePosted(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL) {
        return 0;
    }
    return (jlong)s->posted;
}

JNIEXPORT void JNICALL
Java_org_ymiros_thor_ScreenRenderer_nativeRelease(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    YmirScreen *s = screen_from_handle(handle);
    if (s == NULL) {
        return;
    }
    if (s->window != NULL) {
        ANativeWindow_release(s->window);
    }
    if (s->map != NULL) {
        munmap(s->map, s->size);
    }
    if (s->fd >= 0) {
        close(s->fd);
    }
    free(s);
}
