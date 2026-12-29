#include <jni.h>
#include <android/log.h>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace node { int Start(int argc, char** argv); }

extern "C" JNIEXPORT jint JNICALL
Java_com_fongmi_node_NodeRuntime_start(JNIEnv* env, jclass, jobjectArray arguments,
                                       jstring modules_path) {
    const char* modules = env->GetStringUTFChars(modules_path, nullptr);
    setenv("NODE_PATH", modules, 1);
    env->ReleaseStringUTFChars(modules_path, modules);

    const jsize count = env->GetArrayLength(arguments);
    std::vector<std::string> values;
    values.reserve(count);
    for (jsize i = 0; i < count; ++i) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(arguments, i));
        const char* chars = env->GetStringUTFChars(value, nullptr);
        values.emplace_back(chars);
        env->ReleaseStringUTFChars(value, chars);
        env->DeleteLocalRef(value);
    }
    std::vector<char*> argv;
    argv.reserve(values.size());
    for (auto& value : values) argv.push_back(value.data());
    __android_log_print(ANDROID_LOG_INFO, "PickTV-Node", "Starting embedded Node.js");
    return node::Start(static_cast<int>(argv.size()), argv.data());
}
