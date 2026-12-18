#include <jni.h>

#include <algorithm>
#include <cctype>
#include <filesystem>
#include <memory>
#include <mutex>
#include <limits>
#include <vector>
#include <string>

#ifdef MOULD3R_WITH_OCCT
#include "geometry/FileImporter.h"
#include <opencascade/Standard_Failure.hxx>
#endif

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

#ifdef MOULD3R_WITH_OCCT
std::mutex g_modelMutex;
std::unique_ptr<FileImporter::ImportResult> g_lastImportedModel;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mould3r_android_NativeModelBridge_inspectLocalFile(
    JNIEnv* env, jobject /* thiz */, jstring pathValue) {
    const std::string path = toUtf8(env, pathValue);
    if (path.empty()) return env->NewStringUTF("No local file path was supplied.");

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

#ifdef MOULD3R_WITH_OCCT
        FileImporter importer;
        auto imported = importer.ImportAuto(path, 0.1, 0.5, true);
        if (!imported.ok() || imported.meshes.empty()) {
            const std::string message = imported.error.empty()
                ? "Importer returned no mesh data." : imported.error;
            return env->NewStringUTF(message.c_str());
        }

        size_t vertexCount = 0;
        size_t triangleCount = 0;
        for (const auto& mesh : imported.meshes) {
            vertexCount += mesh.vertices.size() / 3;
            triangleCount += mesh.indices.size() / 3;
        }
        const std::string message =
            "Import successful · meshes=" + std::to_string(imported.meshes.size()) +
            " · vertices=" + std::to_string(vertexCount) +
            " · triangles=" + std::to_string(triangleCount) +
            " · BREP=" + (imported.hasShape ? std::string("retained") : std::string("not available"));

        {
            std::lock_guard<std::mutex> lock(g_modelMutex);
            g_lastImportedModel = std::make_unique<FileImporter::ImportResult>(std::move(imported));
        }
        return env->NewStringUTF(message.c_str());
#else
        const auto bytes = std::filesystem::file_size(filePath);
        const std::string message =
            "Native file handoff OK · " + std::to_string(bytes) +
            " bytes. Build with OCCT_ROOT to enable geometry import.";
        return env->NewStringUTF(message.c_str());
#endif
    }
#ifdef MOULD3R_WITH_OCCT
    catch (const Standard_Failure& error) {
        const char* detail = error.GetMessageString();
        const std::string message = std::string("OpenCascade import failed: ") +
            (detail ? detail : "unknown OCCT error");
        return env->NewStringUTF(message.c_str());
    }
#endif
    catch (const std::exception& error) {
        const std::string message = std::string("Native import failed: ") + error.what();
        return env->NewStringUTF(message.c_str());
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getLastMeshVertices(
    JNIEnv* env, jobject /* thiz */) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (!g_lastImportedModel || g_lastImportedModel->meshes.empty()) return env->NewFloatArray(0);
    size_t total = 0;
    for (const auto& mesh : g_lastImportedModel->meshes) total += mesh.vertices.size();
    if (total > static_cast<size_t>(std::numeric_limits<jsize>::max())) return env->NewFloatArray(0);
    std::vector<jfloat> values;
    values.reserve(total);
    for (const auto& mesh : g_lastImportedModel->meshes) {
        values.insert(values.end(), mesh.vertices.begin(), mesh.vertices.end());
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(values.size()));
    if (result && !values.empty()) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
#else
    return env->NewFloatArray(0);
#endif
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getLastMeshIndices(
    JNIEnv* env, jobject /* thiz */) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (!g_lastImportedModel || g_lastImportedModel->meshes.empty()) return env->NewIntArray(0);
    size_t total = 0;
    for (const auto& mesh : g_lastImportedModel->meshes) total += mesh.indices.size();
    if (total > static_cast<size_t>(std::numeric_limits<jsize>::max())) return env->NewIntArray(0);
    std::vector<jint> values;
    values.reserve(total);
    size_t vertexOffset = 0;
    for (const auto& mesh : g_lastImportedModel->meshes) {
        for (const auto index : mesh.indices) {
            const size_t combinedIndex = vertexOffset + static_cast<size_t>(index);
            if (combinedIndex > static_cast<size_t>(std::numeric_limits<jint>::max())) return env->NewIntArray(0);
            values.push_back(static_cast<jint>(combinedIndex));
        }
        vertexOffset += mesh.vertices.size() / 3;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result && !values.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
#else
    return env->NewIntArray(0);
#endif
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getLastMeshFaceIds(
    JNIEnv* env, jobject /* thiz */) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (!g_lastImportedModel || g_lastImportedModel->meshes.empty()) return env->NewIntArray(0);
    size_t total = 0;
    for (const auto& mesh : g_lastImportedModel->meshes) total += mesh.indices.size() / 3;
    if (total > static_cast<size_t>(std::numeric_limits<jsize>::max())) return env->NewIntArray(0);
    std::vector<jint> values;
    values.reserve(total);
    uint32_t faceOffset = 0;
    for (const auto& mesh : g_lastImportedModel->meshes) {
        const size_t triangleCount = mesh.indices.size() / 3;
        if (mesh.triangleFaceIds.size() == triangleCount) {
            uint32_t maxFaceId = 0;
            for (const auto id : mesh.triangleFaceIds) {
                const uint64_t mapped = static_cast<uint64_t>(faceOffset) + id;
                if (mapped > static_cast<uint64_t>(std::numeric_limits<jint>::max())) return env->NewIntArray(0);
                values.push_back(static_cast<jint>(mapped));
                maxFaceId = std::max(maxFaceId, id);
            }
            faceOffset += maxFaceId;
        } else {
            for (size_t i = 0; i < triangleCount; ++i) values.push_back(static_cast<jint>(faceOffset + i + 1));
            faceOffset += static_cast<uint32_t>(triangleCount);
        }
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result && !values.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
#else
    return env->NewIntArray(0);
#endif
}
