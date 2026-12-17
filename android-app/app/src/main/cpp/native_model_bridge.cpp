#include <jni.h>

#include <algorithm>
#include <cctype>
#include <filesystem>
#include <string>

namespace {
std::string toUtf8(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::string lower(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(),
        [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return value;
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mould3r_android_NativeModelBridge_inspectLocalFile(
    JNIEnv* env, jobject /* thiz */, jstring pathValue) {
    const std::string path = toUtf8(env, pathValue);
    if (path.empty()) {
        return env->NewStringUTF("No local file path was supplied.");
    }

    try {
        const std::filesystem::path filePath(path);
        if (!std::filesystem::exists(filePath) ||
            !std::filesystem::is_regular_file(filePath)) {
            return env->NewStringUTF("The copied model file is not available.");
        }

        const std::string extension = lower(filePath.extension().string());
        if (extension != ".step" && extension != ".stp" &&
            extension != ".stl" && extension != ".obj") {
            return env->NewStringUTF("Unsupported model extension.");
        }

        const auto bytes = std::filesystem::file_size(filePath);
        const std::string message =
            "Native ARM64 bridge reached file · " + std::to_string(bytes) +
            " bytes. OCCT geometry importer is not linked yet.";
        return env->NewStringUTF(message.c_str());
    } catch (const std::exception& error) {
        const std::string message = std::string("Native file check failed: ") + error.what();
        return env->NewStringUTF(message.c_str());
    }
}
