// Draws the Windows picture on the phone and connects display.c to Java (class Display).
#include "display.h"

#include <android/log.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define LOG(...) __android_log_print(ANDROID_LOG_WARN, "AndroViewer", __VA_ARGS__)

static JavaVM *vm;
static jclass display_class;
static jmethodID event_method;

enum { ALL = -1 };
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t released = PTHREAD_COND_INITIALIZER;
static struct {
    ANativeWindow *window;      // where to draw, or NULL
    int serial;                 // goes up when the window changes
    int width, height;
    float x, y, scale;          // view = offset + desktop * scale
    float pointer_x, pointer_y, pointer_scale;
    int pointer;                // another computer is on show, with its pointer
    float piece[8][7];          // or only pieces of the desktop: left, top, width, height there, then x, y and scale in the view
    int pieces;                 // how many, or ALL for the whole desktop
} view = { .scale = 1, .pieces = ALL };
static int drawing;             // the drawing thread runs
static int drawn_serial;        // the window it has caught up with

static void on_event(const struct av_msg *msg, const void *data, int size) {
    JNIEnv *env;
    jintArray v;
    jbyteArray bytes = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK && (*vm)->AttachCurrentThreadAsDaemon(vm, &env, NULL) != JNI_OK) return;
    if (!(v = (*env)->NewIntArray(env, 8))) return;
    (*env)->SetIntArrayRegion(env, v, 0, 8, (const jint *)msg->v);
    if (size > 0 && msg->type != AV_CURSOR && (bytes = (*env)->NewByteArray(env, size))) (*env)->SetByteArrayRegion(env, bytes, 0, size, data);
    (*env)->CallStaticVoidMethod(env, display_class, event_method, (jint)msg->type, (jint)msg->window, v, bytes);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
    (*env)->DeleteLocalRef(env, v);
    if (bytes) (*env)->DeleteLocalRef(env, bytes);
}

static GLuint shader(GLenum type, const char *source) {
    GLuint s = glCreateShader(type);
    GLint ok;
    glShaderSource(s, 1, &source, NULL);
    glCompileShader(s);
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) { char text[512]; glGetShaderInfoLog(s, sizeof(text), NULL, text); LOG("shader: %s", text); }
    return s;
}

static GLuint texture(int width, int height) {
    GLuint t;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, width, height);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return t;
}

// Our own arrow, sharp at any size. It stands in for the plain Windows one, and is there when a program hides the pointer.
// Its measures are those of a Windows pointer, 32 units a side.
enum { ARROW = 32, FINE = 4, ARROW_HOT = 2 };
static float limit(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
static GLuint arrow(void) {
    static const float corner[][2] = { {0, 0}, {0, 17}, {4, 13.2f}, {6.7f, 19.4f}, {9.4f, 18.2f}, {6.8f, 12.2f}, {12.2f, 12.2f} };
    const int corners = sizeof(corner) / sizeof(corner[0]), side = ARROW * FINE;
    uint32_t *px = malloc(side * side * 4);
    GLuint t = texture(side, side);
    for (int i = 0; i < side * side; i++) {
        float x = (i % side + 0.5f) / FINE - ARROW_HOT, y = (i / side + 0.5f) / FINE - ARROW_HOT, near = 1e9f, sign = 1;
        for (int a = 0, b = corners - 1; a < corners; b = a++) {        // distance to the outline, negative inside
            float ex = corner[b][0] - corner[a][0], ey = corner[b][1] - corner[a][1], wx = x - corner[a][0], wy = y - corner[a][1];
            float k = limit((wx * ex + wy * ey) / (ex * ex + ey * ey)), dx = wx - ex * k, dy = wy - ey * k;
            int over = y >= corner[a][1], under = y < corner[b][1], left = ex * wy > ey * wx;
            if (dx * dx + dy * dy < near) near = dx * dx + dy * dy;
            if (over == under && under == left) sign = -sign;
        }
        near = sqrtf(near) * sign;
        float body = limit(0.5f - near * FINE), shape = limit(0.5f - (near - 1.2f) * FINE);     // white, with a dark edge around it
        px[i] = (uint32_t)(shape * 255) << 24 | (uint32_t)(body * 255) * 0x10101;
    }
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, side, side, GL_RGBA, GL_UNSIGNED_BYTE, px);
    free(px);
    return t;
}

static void *draw(void *arg) {
    (void)arg;
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context;
    EGLConfig config;
    EGLint n;
    const EGLint config_attributes[] = { EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                                         EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE };
    const EGLint context_attributes[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    GLuint program = 0, desk_texture = 0, pointer_texture = 0, arrow_texture = 0;
    GLint u_place = 0, u_blend = 0, u_night = 0, u_grain = 0;
    int width = 0, height = 0, pointer_width = 0, pointer_height = 0, hot_x = 0, hot_y = 0, pointer_shown = 0;
    uint32_t *desk = NULL, pointer[96 * 96];

    pthread_mutex_lock(&lock);
    drawing = 1;
    pthread_mutex_unlock(&lock);
    eglInitialize(display, NULL, NULL);
    eglChooseConfig(display, config_attributes, &config, 1, &n);
    context = eglCreateContext(display, config, EGL_NO_CONTEXT, context_attributes);

    for (;;) {
        struct rect dirty;
        ANativeWindow *window;
        int filled = display_wait(&dirty, -1), serial, now_width, now_height;
        float place[4], x, y, scale;

        pthread_mutex_lock(&lock);
        window = view.window;
        serial = view.serial;
        if (serial != drawn_serial) {
            if (surface != EGL_NO_SURFACE) {
                eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
                eglDestroySurface(display, surface);
                surface = EGL_NO_SURFACE;
            }
            if (window) {
                surface = eglCreateWindowSurface(display, config, window, NULL);
                if (surface == EGL_NO_SURFACE || !eglMakeCurrent(display, surface, surface, context)) LOG("no drawing surface: %x", eglGetError());
            }
            drawn_serial = serial;
            pthread_cond_broadcast(&released);
        }
        pthread_mutex_unlock(&lock);
        display_size(&now_width, &now_height);

        if (now_width != width || now_height != height || !desk) {
            free(desk);
            width = now_width;
            height = now_height;
            desk = calloc(width * height, 4);
            if (desk_texture && surface != EGL_NO_SURFACE) glDeleteTextures(1, &desk_texture);
            desk_texture = 0;
            dirty = (struct rect){ 0, 0, width, height };
            filled = 1;
        }
        if (dirty.right > width) dirty.right = width;
        if (dirty.bottom > height) dirty.bottom = height;
        if (surface == EGL_NO_SURFACE) continue;     // display_touch_all is called when a surface comes back

        if (!program) {
            program = glCreateProgram();
            glAttachShader(program, shader(GL_VERTEX_SHADER,
                "#version 300 es\nuniform vec4 place; out vec2 at;\n"
                "void main() { vec2 p = vec2(gl_VertexID & 1, gl_VertexID >> 1); at = p; gl_Position = vec4(place.xy + p * place.zw, 0.0, 1.0); }"));
            // UltraViewer's own windows are shown as on a dark terminal: paper turns black, ink and blue turn white, other colours stay.
            // They are enlarged a lot, so the way from one of their pixels to the next is made shorter (grain), or text would look washed out.
            glAttachShader(program, shader(GL_FRAGMENT_SHADER,
                "#version 300 es\nprecision highp float; uniform sampler2D picture; uniform float opaque, night; uniform vec3 grain; in vec2 at; out vec4 color;\n"
                "void main() {\n"
                "    if (night < 0.5) { vec4 t = texture(picture, at); color = vec4(t.bgr, max(t.a, opaque)); return; }\n"
                "    vec2 p = at * grain.xy, b = floor(p - 0.5) + 0.5;\n"
                "    vec3 c = texture(picture, (b + clamp((p - b - 0.5) * grain.z + 0.5, 0.0, 1.0)) / grain.xy).bgr;\n"
                "    float high = max(c.r, max(c.g, c.b)), tint = high - min(c.r, min(c.g, c.b)), ink = max(0.0, 1.0 - dot(c, vec3(0.299, 0.587, 0.114)) / 0.93);\n"
                "    vec3 hue = c.b >= c.r && c.b >= c.g * 0.95 ? vec3(0.93, 0.94, 0.95) * high : c;\n"
                "    color = vec4(mix(vec3(0.85, 0.86, 0.88) * pow(ink, 0.8), hue, smoothstep(0.18, 0.42, tint)), 1.0);\n"
                "}"));
            glLinkProgram(program);
            u_place = glGetUniformLocation(program, "place");
            u_blend = glGetUniformLocation(program, "opaque");
            u_night = glGetUniformLocation(program, "night");
            u_grain = glGetUniformLocation(program, "grain");
            glUseProgram(program);
            eglSwapInterval(display, 1);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
            arrow_texture = arrow();
        }
        if (!desk_texture) {
            desk_texture = texture(width, height);
            dirty = (struct rect){ 0, 0, width, height };
            filled = 1;
        }
        if (filled && dirty.left < dirty.right && dirty.top < dirty.bottom) {
            display_compose(desk, width, dirty);
            glBindTexture(GL_TEXTURE_2D, desk_texture);
            glPixelStorei(GL_UNPACK_ROW_LENGTH, width);
            glTexSubImage2D(GL_TEXTURE_2D, 0, dirty.left, dirty.top, dirty.right - dirty.left, dirty.bottom - dirty.top,
                            GL_RGBA, GL_UNSIGNED_BYTE, desk + dirty.top * width + dirty.left);
            glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        }
        {
            static uint32_t fresh[96 * 96];
            int w, h;
            pointer_shown = display_pointer(fresh, 96 * 96, &w, &h, &hot_x, &hot_y);
            if (pointer_shown && (w != pointer_width || h != pointer_height || memcmp(fresh, pointer, w * h * 4))) {
                if (pointer_texture) glDeleteTextures(1, &pointer_texture);
                pointer_texture = texture(w, h);
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, fresh);
                memcpy(pointer, fresh, w * h * 4);
                pointer_width = w;
                pointer_height = h;
            }
        }

        pthread_mutex_lock(&lock);
        x = view.x; y = view.y; scale = view.scale;
        glViewport(0, 0, view.width, view.height);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glDisable(GL_BLEND);
        glBindTexture(GL_TEXTURE_2D, desk_texture);
        glUniform1f(u_blend, 1);
        glUniform1f(u_night, !view.pointer);
        if (view.pieces != ALL) glEnable(GL_SCISSOR_TEST);
        for (int i = 0; i < (view.pieces == ALL ? 1 : view.pieces); i++) {
            if (view.pieces != ALL) {
                const float *p = view.piece[i];
                scale = p[6]; x = p[4] - p[0] * scale; y = p[5] - p[1] * scale;
                glScissor((int)p[4], (int)(view.height - p[5] - p[3] * scale), (int)(p[2] * scale), (int)(p[3] * scale));
            }
            place[0] = x / view.width * 2 - 1;
            place[1] = 1 - y / view.height * 2;
            place[2] = width * scale / view.width * 2;
            place[3] = -height * scale / view.height * 2;
            glUniform4fv(u_place, 1, place);
            glUniform3f(u_grain, width, height, scale > 1 ? 1 + (scale - 1) * 0.5f : 1);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        glDisable(GL_SCISSOR_TEST);
        if (view.pointer) {
            int plain = !pointer_shown || !pointer_texture || (!hot_x && !hot_y);
            float s = view.pointer_scale > scale ? view.pointer_scale : scale;
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glBindTexture(GL_TEXTURE_2D, plain ? arrow_texture : pointer_texture);
            place[0] = (x + view.pointer_x * scale - (plain ? ARROW_HOT : hot_x) * s) / view.width * 2 - 1;
            place[1] = 1 - (y + view.pointer_y * scale - (plain ? ARROW_HOT : hot_y) * s) / view.height * 2;
            place[2] = (plain ? ARROW : pointer_width) * s / view.width * 2;
            place[3] = -(plain ? ARROW : pointer_height) * s / view.height * 2;
            glUniform4fv(u_place, 1, place);
            glUniform1f(u_blend, 0);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        pthread_mutex_unlock(&lock);
        eglSwapBuffers(display, surface);
    }
    return NULL;
}

JNIEXPORT jint JNICALL Java_org_androviewer_app_Display_start(JNIEnv *env, jclass c, jstring path, jint width, jint height) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    pthread_t thread;
    int ret;
    display_class = (*env)->NewGlobalRef(env, c);
    event_method = (*env)->GetStaticMethodID(env, c, "event", "(II[I[B)V");
    display_sound = sound_play;
    ret = display_start(p, width, height, on_event);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return ret ? ret : pthread_create(&thread, NULL, draw, NULL);
}

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_surface(JNIEnv *env, jclass c, jobject surface, jint width, jint height) {
    ANativeWindow *old, *now = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    int serial;
    pthread_mutex_lock(&lock);
    old = view.window;
    view.window = now;
    view.width = width > 0 ? width : 1;
    view.height = height > 0 ? height : 1;
    serial = ++view.serial;
    pthread_mutex_unlock(&lock);
    display_wake();
    if (now) display_touch_all();
    pthread_mutex_lock(&lock);            // Android wants the old surface free when this returns
    while (drawing && drawn_serial - serial < 0) pthread_cond_wait(&released, &lock);
    pthread_mutex_unlock(&lock);
    if (old) ANativeWindow_release(old);
}

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_view(JNIEnv *env, jclass c, jfloat x, jfloat y, jfloat scale, jfloat px, jfloat py, jfloat ps) {
    pthread_mutex_lock(&lock);
    view.x = x; view.y = y; view.scale = scale;
    view.pointer_x = px; view.pointer_y = py; view.pointer_scale = ps; view.pointer = 1;
    view.pieces = ALL;
    pthread_mutex_unlock(&lock);
    display_wake();
}

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_pieces(JNIEnv *env, jclass c, jfloatArray list) {
    int n = (*env)->GetArrayLength(env, list) / 7;
    if (n > 8) n = 8;
    pthread_mutex_lock(&lock);
    (*env)->GetFloatArrayRegion(env, list, 0, n * 7, view.piece[0]);
    view.pieces = n;
    view.pointer = 0;
    pthread_mutex_unlock(&lock);
    display_wake();
}

JNIEXPORT jboolean JNICALL Java_org_androviewer_app_Display_online(JNIEnv *env, jclass c, jint window) { return display_online(window) != 0; }

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_send(JNIEnv *env, jclass c, jint type, jint window, jint v0, jint v1, jint v2, jint v3, jint v4) {
    const int32_t v[] = { v0, v1, v2, v3, v4 };
    display_send(type, window, v, 5);
}

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_size(JNIEnv *env, jclass c, jint width, jint height) { display_resize(width, height); }

JNIEXPORT void JNICALL Java_org_androviewer_app_Display_picture(JNIEnv *env, jclass c, jobject source, jint width, jint height, jint stride, jint around) {
    const uint8_t *from = (*env)->GetDirectBufferAddress(env, source);
    if (display_screen() && from && (*env)->GetDirectBufferCapacity(env, source) >= (jlong)stride * (height - 1) + width * 4) display_picture(from, width, height, stride, around);
}

jint unpack_archive(JNIEnv *env, jclass c, jint fd, jlong offset, jlong length, jstring folder);
jint unpack_percent(void);
JNIEXPORT jint JNICALL Java_org_androviewer_app_Display_unpack(JNIEnv *env, jclass c, jint fd, jlong offset, jlong length, jstring folder) {
    return unpack_archive(env, c, fd, offset, length, folder);
}

JNIEXPORT jint JNICALL Java_org_androviewer_app_Display_unpacked(JNIEnv *env, jclass c) { return unpack_percent(); }

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *java, void *reserved) { vm = java; return JNI_VERSION_1_6; }
