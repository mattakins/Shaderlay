#include <jni.h>

#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>

#include <cstdint>
#include <new>

#include "vulkan_renderer.h"

namespace {

constexpr char kLogTag[] = "VulkanJNI";

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)

Shaderlay::VulkanRenderer* FromHandle(jlong handle) {
    return reinterpret_cast<Shaderlay::VulkanRenderer*>(static_cast<std::intptr_t>(handle));
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_shaderlay_app_renderer_VulkanNative_isSupported(JNIEnv*, jobject) {
    return Shaderlay::VulkanRenderer::IsSupported() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_shaderlay_app_renderer_VulkanNative_createRenderer(
    JNIEnv* environment,
    jobject,
    jobject assetManagerObject,
    jobject surfaceObject
) {
    AAssetManager* assetManager = AAssetManager_fromJava(environment, assetManagerObject);
    ANativeWindow* window = ANativeWindow_fromSurface(environment, surfaceObject);
    if (assetManager == nullptr || window == nullptr) {
        LOGE("Could not obtain Android assets or native window");
        if (window != nullptr) {
            ANativeWindow_release(window);
        }
        return 0;
    }

    auto* renderer = new (std::nothrow) Shaderlay::VulkanRenderer();
    if (renderer == nullptr) {
        ANativeWindow_release(window);
        return 0;
    }

    // VulkanRenderer takes ownership of the ANativeWindow reference.
    if (!renderer->Initialize(assetManager, window)) {
        delete renderer;
        return 0;
    }

    return static_cast<jlong>(reinterpret_cast<std::intptr_t>(renderer));
}

JNIEXPORT jboolean JNICALL
Java_com_shaderlay_app_renderer_VulkanNative_drawFrame(
    JNIEnv*,
    jobject,
    jlong handle,
    jint effect,
    jfloat opacity,
    jfloat timeSeconds
) {
    Shaderlay::VulkanRenderer* renderer = FromHandle(handle);
    if (renderer == nullptr) {
        return JNI_FALSE;
    }
    return renderer->DrawFrame(effect, opacity, timeSeconds) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_shaderlay_app_renderer_VulkanNative_resize(JNIEnv*, jobject, jlong handle) {
    Shaderlay::VulkanRenderer* renderer = FromHandle(handle);
    if (renderer == nullptr) {
        return JNI_FALSE;
    }
    return renderer->RecreateSwapchain() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_shaderlay_app_renderer_VulkanNative_destroyRenderer(
    JNIEnv*,
    jobject,
    jlong handle
) {
    delete FromHandle(handle);
}

} // extern "C"
