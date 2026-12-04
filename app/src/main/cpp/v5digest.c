// SDK digest 桥：Java 侧传入已加载 so 的基址，这里按 AArch64 约定调用内部入口。
//
// 桌面端用 unicorn 模拟同一颗镜像，调用约定是：
//   X0 = {vtable, capacity, length, data} 的指针
//   X1 = selector, X2 = seconds
//   X8 = 24 字节返回结构体的隐藏指针（C 里声明成返回结构体即可，编译器自动处理）
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    uint64_t first;      // 返回时是 flags/未知字段
    uint32_t capacity;
    uint32_t length;
    void *data;
} slice_t;

typedef slice_t (*digest_fn)(const slice_t *argument, uint64_t selector, uint64_t seconds);

JNIEXPORT jbyteArray JNICALL
Java_cn_hongguo_phone_ui_V5DigestSpike_nativeDigest(JNIEnv *env, jclass type,
                                                    jlong base, jbyteArray payload,
                                                    jint selector, jint seconds) {
    (void) type;
    if (base == 0 || payload == NULL) return NULL;
    jsize size = (*env)->GetArrayLength(env, payload);
    if (size != 52) return NULL;

    uint8_t *buffer = (uint8_t *) malloc((size_t) size + 1);
    slice_t *argument = (slice_t *) malloc(sizeof(slice_t));
    if (buffer == NULL || argument == NULL) {
        free(buffer);
        free(argument);
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, payload, 0, size, (jbyte *) buffer);
    buffer[size] = 0;

    argument->first = (uint64_t) base + 0x3c8288ULL;   // 镜像内的 vtable
    argument->capacity = (uint32_t) size + 1;
    argument->length = (uint32_t) size;
    argument->data = buffer;

    digest_fn function = (digest_fn) (uintptr_t) ((uint64_t) base + 0x2aac34ULL);
    slice_t result = function(argument, (uint64_t) selector, (uint64_t) seconds);

    jbyteArray output = NULL;
    if (result.length == 20 && result.data != NULL) {
        output = (*env)->NewByteArray(env, 20);
        if (output != NULL) {
            (*env)->SetByteArrayRegion(env, output, 0, 20, (const jbyte *) result.data);
        }
    }
    free(argument);
    free(buffer);
    return output;
}
