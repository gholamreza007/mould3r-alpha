#include <jni.h>

#include <algorithm>
#include <cmath>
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
#include <opencascade/BRepAdaptor_Curve.hxx>
#include <opencascade/TopoDS.hxx>
#include <opencascade/TopoDS_Face.hxx>
#include <opencascade/TopoDS_Edge.hxx>
#include <opencascade/TopExp_Explorer.hxx>
#include <opencascade/TopExp.hxx>
#include <opencascade/TopTools_IndexedDataMapOfShapeListOfShape.hxx>
#include <opencascade/TopTools_ListIteratorOfListOfShape.hxx>
#include <opencascade/TopTools_IndexedMapOfShape.hxx>
#include <opencascade/BRepAlgoAPI_Splitter.hxx>
#include <opencascade/BRepBndLib.hxx>
#include <opencascade/Bnd_Box.hxx>
#include <opencascade/BRepBuilderAPI_MakeFace.hxx>
#include <opencascade/BRepGProp.hxx>
#include <opencascade/GProp_GProps.hxx>
#include <opencascade/TopTools_ListOfShape.hxx>
#include <opencascade/TopAbs_ShapeEnum.hxx>
#include <opencascade/gp_Pln.hxx>
#include <opencascade/gp_Dir.hxx>
#include <opencascade/gp_Pnt.hxx>
#include <opencascade/BRepMesh_IncrementalMesh.hxx>
#include <opencascade/BRep_Tool.hxx>
#include <opencascade/Poly_Triangulation.hxx>
#include <opencascade/TopLoc_Location.hxx>
#include <opencascade/BRepAdaptor_Surface.hxx>
#include <opencascade/BRepLProp_SLProps.hxx>
#include <opencascade/Precision.hxx>
#include <opencascade/TopAbs_Orientation.hxx>
#include <opencascade/BRepClass_FaceClassifier.hxx>
#include <opencascade/gp_Pnt2d.hxx>
#include <opencascade/gp_Lin.hxx>
#include <opencascade/gp_Vec.hxx>
#include <opencascade/IntCurvesFace_ShapeIntersector.hxx>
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
std::vector<TopoDS_Shape> g_splitSolids;
std::vector<float> g_undercutCandidatePoints;
std::vector<jint> g_undercutCandidateFaceIds;
std::vector<jint> g_undercutCandidateRegionIds;

bool triangulateShape(const TopoDS_Shape& shape, std::vector<float>& vertices, std::vector<uint32_t>& indices) {
    BRepMesh_IncrementalMesh mesher(shape, 0.1, Standard_False, 0.5, Standard_True);
    mesher.Perform();
    if (!mesher.IsDone()) return false;
    for (TopExp_Explorer faceIt(shape, TopAbs_FACE); faceIt.More(); faceIt.Next()) {
        const TopoDS_Face face = TopoDS::Face(faceIt.Current());
        TopLoc_Location location;
        Handle(Poly_Triangulation) triangulation = BRep_Tool::Triangulation(face, location);
        if (triangulation.IsNull()) continue;
        const uint32_t base = static_cast<uint32_t>(vertices.size() / 3);
        const gp_Trsf transform = location.Transformation();
        for (Standard_Integer node = 1; node <= triangulation->NbNodes(); ++node) {
            gp_Pnt point = triangulation->Node(node).Transformed(transform);
            vertices.push_back(static_cast<float>(point.X()));
            vertices.push_back(static_cast<float>(point.Y()));
            vertices.push_back(static_cast<float>(point.Z()));
        }
        for (Standard_Integer tri = 1; tri <= triangulation->NbTriangles(); ++tri) {
            Standard_Integer a, b, d;
            triangulation->Triangle(tri).Get(a, b, d);
            if (face.Orientation() == TopAbs_REVERSED) std::swap(b, d);
            indices.push_back(base + static_cast<uint32_t>(a - 1));
            indices.push_back(base + static_cast<uint32_t>(b - 1));
            indices.push_back(base + static_cast<uint32_t>(d - 1));
        }
    }
    return !vertices.empty() && !indices.empty();
}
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
            g_splitSolids.clear();
            g_undercutCandidatePoints.clear();
            g_undercutCandidateFaceIds.clear();
            g_undercutCandidateRegionIds.clear();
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



extern "C" JNIEXPORT jstring JNICALL
Java_com_mould3r_android_NativeModelBridge_splitModelByPlane(
    JNIEnv* env, jobject /* thiz */, jint axisValue, jfloat offsetValue) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (!g_lastImportedModel || !g_lastImportedModel->hasShape ||
        g_lastImportedModel->shape.IsNull()) {
        return env->NewStringUTF("No native BREP model is loaded.");
    }
    if (axisValue < 0 || axisValue > 2 || !std::isfinite(offsetValue)) {
        return env->NewStringUTF("Invalid parting plane parameters.");
    }
    try {
        Bnd_Box bounds;
        BRepBndLib::Add(g_lastImportedModel->shape, bounds);
        if (bounds.IsVoid()) return env->NewStringUTF("Model bounds are empty.");
        Standard_Real xmin, ymin, zmin, xmax, ymax, zmax;
        bounds.Get(xmin, ymin, zmin, xmax, ymax, zmax);
        const double cx = (xmin + xmax) * 0.5;
        const double cy = (ymin + ymax) * 0.5;
        const double cz = (zmin + zmax) * 0.5;
        const double spanX = xmax - xmin;
        const double spanY = ymax - ymin;
        const double spanZ = zmax - zmin;
        const double scale = std::max({spanX, spanY, spanZ, 1.0e-6});
        const double offset = std::clamp(static_cast<double>(offsetValue), -0.9, 0.9);
        gp_Pnt origin(cx, cy, cz);
        gp_Dir normal(0.0, 0.0, 1.0);
        if (axisValue == 0) {
            origin.SetX(cx + offset * scale * 0.5);
            normal = gp_Dir(1.0, 0.0, 0.0);
        } else if (axisValue == 1) {
            origin.SetY(cy + offset * scale * 0.5);
            normal = gp_Dir(0.0, 1.0, 0.0);
        } else {
            origin.SetZ(cz + offset * scale * 0.5);
        }
        const double halfSpan = std::sqrt(spanX * spanX + spanY * spanY + spanZ * spanZ) * 2.0 + 1.0;
        const gp_Pln plane(origin, normal);
        BRepBuilderAPI_MakeFace faceMaker(plane, -halfSpan, halfSpan, -halfSpan, halfSpan);
        if (!faceMaker.IsDone()) return env->NewStringUTF("Could not construct the cutting plane.");
        TopTools_ListOfShape arguments;
        TopTools_ListOfShape tools;
        arguments.Append(g_lastImportedModel->shape);
        tools.Append(faceMaker.Face());
        BRepAlgoAPI_Splitter splitter;
        splitter.SetArguments(arguments);
        splitter.SetTools(tools);
        splitter.SetNonDestructive(true);
        splitter.Build();
        if (!splitter.IsDone()) return env->NewStringUTF("OpenCascade could not complete the BREP split.");
        const TopoDS_Shape result = splitter.Shape();
        std::vector<TopoDS_Shape> solids;
        std::vector<double> volumes;
        for (TopExp_Explorer it(result, TopAbs_SOLID); it.More(); it.Next()) {
            GProp_GProps properties;
            BRepGProp::VolumeProperties(it.Current(), properties);
            const double volume = std::abs(properties.Mass());
            if (std::isfinite(volume) && volume > 1.0e-9) {
                solids.push_back(it.Current());
                volumes.push_back(volume);
            }
        }
        if (solids.size() < 2) {
            g_splitSolids.clear();
            return env->NewStringUTF("Plane did not divide the model into two solids. Move the plane or choose another axis.");
        }
        g_splitSolids = std::move(solids);
        double totalVolume = 0.0;
        for (double volume : volumes) totalVolume += volume;
        std::string message = "BREP split successful · solids=" + std::to_string(volumes.size()) +
            " · total volume=" + std::to_string(totalVolume);
        for (size_t i = 0; i < volumes.size(); ++i) {
            message += " · part " + std::to_string(i + 1) + "=" + std::to_string(volumes[i]);
        }
        return env->NewStringUTF(message.c_str());
    } catch (const Standard_Failure& error) {
        const char* detail = error.GetMessageString();
        const std::string message = std::string("OpenCascade split failed: ") +
            (detail ? detail : "unknown OCCT error");
        return env->NewStringUTF(message.c_str());
    } catch (const std::exception& error) {
        const std::string message = std::string("BREP split failed: ") + error.what();
        return env->NewStringUTF(message.c_str());
    }
#else
    return env->NewStringUTF("This APK was built without OpenCascade BREP support.");
#endif
}


extern "C" JNIEXPORT jstring JNICALL
Java_com_mould3r_android_NativeModelBridge_analyzeUndercuts(
    JNIEnv* env, jobject /* thiz */, jint pullAxis) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    g_undercutCandidatePoints.clear();
    g_undercutCandidateFaceIds.clear();
    g_undercutCandidateRegionIds.clear();
    if (!g_lastImportedModel || !g_lastImportedModel->hasShape ||
        g_lastImportedModel->shape.IsNull()) {
        return env->NewStringUTF("Load a STEP model before analysing undercuts.");
    }
    if (pullAxis < 0 || pullAxis > 2) {
        return env->NewStringUTF("Invalid pull direction.");
    }
    try {
        const TopoDS_Shape& shape = g_lastImportedModel->shape;
        gp_Dir pull(0.0, 0.0, 1.0);
        if (pullAxis == 0) pull = gp_Dir(1.0, 0.0, 0.0);
        else if (pullAxis == 1) pull = gp_Dir(0.0, 1.0, 0.0);

        Bnd_Box bounds;
        BRepBndLib::Add(shape, bounds);
        if (bounds.IsVoid()) return env->NewStringUTF("Model bounds are empty.");
        Standard_Real xmin, ymin, zmin, xmax, ymax, zmax;
        bounds.Get(xmin, ymin, zmin, xmax, ymax, zmax);
        const double diagonal = std::sqrt(
            (xmax - xmin) * (xmax - xmin) +
            (ymax - ymin) * (ymax - ymin) +
            (zmax - zmin) * (zmax - zmin));
        const double epsilon = std::max(Precision::Confusion() * 20.0, diagonal * 1.0e-7);
        const double rayLength = std::max(diagonal * 2.5, epsilon * 100.0);

        IntCurvesFace_ShapeIntersector rayTester;
        rayTester.Load(shape, Precision::Confusion());

        int analysedFaces = 0;
        int sampledPoints = 0;
        int reverseFacingPoints = 0;
        int sideFacingPoints = 0;
        int pullFacingPoints = 0;
        int lowDraftPoints = 0;
        int nearZeroDraftPoints = 0;
        int visiblePlusPoints = 0;
        int visibleMinusPoints = 0;
        int blockedBothPoints = 0;
        int faceWithBlockedBoth = 0;
        std::vector<float> candidatePoints;
        std::vector<jint> candidateFaceIds;
        int currentFaceId = 0;
        double minimumDraft = 90.0;
        double maximumDraft = 0.0;
        double totalDraft = 0.0;

        for (TopExp_Explorer it(shape, TopAbs_FACE); it.More(); it.Next()) {
            ++currentFaceId;
            const TopoDS_Face face = TopoDS::Face(it.Current());
            BRepAdaptor_Surface surface(face, Standard_True);
            const double u0 = surface.FirstUParameter();
            const double u1 = surface.LastUParameter();
            const double v0 = surface.FirstVParameter();
            const double v1 = surface.LastVParameter();
            if (!std::isfinite(u0) || !std::isfinite(u1) ||
                !std::isfinite(v0) || !std::isfinite(v1) ||
                std::abs(u1 - u0) > 1.0e6 || std::abs(v1 - v0) > 1.0e6 ||
                std::abs(u1 - u0) < Precision::Confusion() ||
                std::abs(v1 - v0) < Precision::Confusion()) continue;

            bool faceSampled = false;
            int faceBlockedBothCount = 0;
            int faceValidSampleCount = 0;
            bool faceHasBlockedBoth = false;
            std::vector<float> faceCandidatePoints;
            constexpr int sampleGrid = 7;
            for (int iu = 0; iu < sampleGrid; ++iu) {
                for (int iv = 0; iv < sampleGrid; ++iv) {
                    const double fu = 0.08 + 0.84 * static_cast<double>(iu) /
                        static_cast<double>(sampleGrid - 1);
                    const double fv = 0.08 + 0.84 * static_cast<double>(iv) /
                        static_cast<double>(sampleGrid - 1);
                    const double u = u0 + (u1 - u0) * fu;
                    const double v = v0 + (v1 - v0) * fv;

                    BRepClass_FaceClassifier classifier(face, gp_Pnt2d(u, v),
                                                        Precision::Confusion());
                    if (classifier.State() != TopAbs_IN && classifier.State() != TopAbs_ON) continue;

                    BRepLProp_SLProps properties(surface, u, v, 1, Precision::Confusion());
                    if (!properties.IsNormalDefined()) continue;
                    gp_Dir normal = properties.Normal();
                    if (face.Orientation() == TopAbs_REVERSED) normal.Reverse();

                    const double alignment = std::max(-1.0, std::min(1.0, normal.Dot(pull)));
                    const double draft = std::asin(std::abs(alignment)) * 180.0 /
                                         3.14159265358979323846;
                    const gp_Pnt point = surface.Value(u, v);
                    ++sampledPoints;
                    ++faceValidSampleCount;
                    faceSampled = true;
                    totalDraft += draft;
                    minimumDraft = std::min(minimumDraft, draft);
                    maximumDraft = std::max(maximumDraft, draft);
                    if (alignment < -0.15) ++reverseFacingPoints;
                    else if (alignment > 0.15) ++pullFacingPoints;
                    else ++sideFacingPoints;
                    if (draft < 3.0) ++lowDraftPoints;
                    if (draft < 1.0) ++nearZeroDraftPoints;

                    const gp_Pnt plusOrigin = point.Translated(gp_Vec(pull) * epsilon);
                    const gp_Dir minusPull(-pull.X(), -pull.Y(), -pull.Z());
                    const gp_Pnt minusOrigin = point.Translated(gp_Vec(minusPull) * epsilon);

                    rayTester.Perform(gp_Lin(plusOrigin, pull), 0.0, rayLength);
                    bool plusBlocked = false;
                    if (rayTester.IsDone()) {
                        for (Standard_Integer hit = 1; hit <= rayTester.NbPnt(); ++hit) {
                            if (rayTester.WParameter(hit) > epsilon * 2.0) {
                                plusBlocked = true;
                                break;
                            }
                        }
                    }

                    rayTester.Perform(gp_Lin(minusOrigin, minusPull), 0.0, rayLength);
                    bool minusBlocked = false;
                    if (rayTester.IsDone()) {
                        for (Standard_Integer hit = 1; hit <= rayTester.NbPnt(); ++hit) {
                            if (rayTester.WParameter(hit) > epsilon * 2.0) {
                                minusBlocked = true;
                                break;
                            }
                        }
                    }

                    if (!plusBlocked) ++visiblePlusPoints;
                    if (!minusBlocked) ++visibleMinusPoints;
                    if (plusBlocked && minusBlocked) {
                        ++blockedBothPoints;
                        faceHasBlockedBoth = true;
                        ++faceBlockedBothCount;
                        faceCandidatePoints.push_back(static_cast<float>(point.X()));
                        faceCandidatePoints.push_back(static_cast<float>(point.Y()));
                        faceCandidatePoints.push_back(static_cast<float>(point.Z()));
                    }
                }
            }
            if (faceSampled) ++analysedFaces;
            if (faceHasBlockedBoth) ++faceWithBlockedBoth;
            const int candidateThreshold = std::max(2,
                static_cast<int>(std::ceil(static_cast<double>(faceValidSampleCount) * 0.20)));
            if (faceBlockedBothCount >= candidateThreshold) {
                candidateFaceIds.push_back(static_cast<jint>(currentFaceId));
                candidatePoints.insert(candidatePoints.end(),
                                        faceCandidatePoints.begin(),
                                        faceCandidatePoints.end());
            }
        }

        if (sampledPoints == 0) {
            return env->NewStringUTF("No usable interior face samples were found.");
        }
        // Group candidate faces into edge-connected regions. Faces touching only
        // at a vertex remain separate, which is more useful for side-core planning.
        std::vector<jint> candidateRegionIds(candidateFaceIds.size(), 0);
        int candidateRegionCount = 0;
        if (!candidateFaceIds.empty()) {
            TopTools_IndexedMapOfShape faceMap;
            TopExp::MapShapes(shape, TopAbs_FACE, faceMap);
            std::vector<int> candidateIndexByFace(static_cast<size_t>(faceMap.Extent()) + 1, -1);
            for (size_t i = 0; i < candidateFaceIds.size(); ++i) {
                const jint faceId = candidateFaceIds[i];
                if (faceId > 0 && static_cast<size_t>(faceId) < candidateIndexByFace.size())
                    candidateIndexByFace[static_cast<size_t>(faceId)] = static_cast<int>(i);
            }

            std::vector<size_t> parent(candidateFaceIds.size());
            for (size_t i = 0; i < parent.size(); ++i) parent[i] = i;
            auto findRoot = [&parent](size_t value) {
                size_t root = value;
                while (parent[root] != root) root = parent[root];
                while (parent[value] != value) {
                    const size_t next = parent[value];
                    parent[value] = root;
                    value = next;
                }
                return root;
            };
            auto unite = [&parent, &findRoot](size_t a, size_t b) {
                const size_t rootA = findRoot(a);
                const size_t rootB = findRoot(b);
                if (rootA != rootB) parent[rootB] = rootA;
            };

            TopTools_IndexedDataMapOfShapeListOfShape edgeFaces;
            TopExp::MapShapesAndAncestors(shape, TopAbs_EDGE, TopAbs_FACE, edgeFaces);
            for (Standard_Integer edgeIndex = 1; edgeIndex <= edgeFaces.Extent(); ++edgeIndex) {
                std::vector<size_t> adjacentCandidates;
                const TopTools_ListOfShape& adjacentFaces = edgeFaces.FindFromIndex(edgeIndex);
                for (TopTools_ListIteratorOfListOfShape faceIt(adjacentFaces);
                     faceIt.More(); faceIt.Next()) {
                    const Standard_Integer faceId = faceMap.FindIndex(faceIt.Value());
                    if (faceId <= 0 || static_cast<size_t>(faceId) >= candidateIndexByFace.size()) continue;
                    const int candidateIndex = candidateIndexByFace[static_cast<size_t>(faceId)];
                    if (candidateIndex >= 0) adjacentCandidates.push_back(static_cast<size_t>(candidateIndex));
                }
                for (size_t i = 1; i < adjacentCandidates.size(); ++i)
                    unite(adjacentCandidates[0], adjacentCandidates[i]);
            }

            std::vector<size_t> rootToRegion(candidateFaceIds.size(), 0);
            for (size_t i = 0; i < candidateFaceIds.size(); ++i) {
                const size_t root = findRoot(i);
                if (rootToRegion[root] == 0) rootToRegion[root] = static_cast<size_t>(++candidateRegionCount);
                candidateRegionIds[i] = static_cast<jint>(rootToRegion[root]);
            }
        }

        const double averageDraft = totalDraft / sampledPoints;
        g_undercutCandidatePoints = std::move(candidatePoints);
        g_undercutCandidateFaceIds = std::move(candidateFaceIds);
        g_undercutCandidateRegionIds = std::move(candidateRegionIds);
        const std::string message =
            "Pull " + std::string(pullAxis == 0 ? "X" : pullAxis == 1 ? "Y" : "Z") +
            " | faces=" + std::to_string(analysedFaces) +
            " | samples=" + std::to_string(sampledPoints) +
            " | +pull visible=" + std::to_string(visiblePlusPoints) +
            " | -pull visible=" + std::to_string(visibleMinusPoints) +
            " | blocked both=" + std::to_string(blockedBothPoints) +
            " | faces with blocked samples=" + std::to_string(faceWithBlockedBoth) +
            " | reverse/side/pull normals=" + std::to_string(reverseFacingPoints) + "/" +
            std::to_string(sideFacingPoints) + "/" + std::to_string(pullFacingPoints) +
            " | draft min/avg/max=" + std::to_string(minimumDraft) + "/" +
            std::to_string(averageDraft) + "/" + std::to_string(maximumDraft) + " deg" +
            " | below 3/1 deg=" + std::to_string(lowDraftPoints) + "/" +
            std::to_string(nearZeroDraftPoints) +
            " | candidate faces/edge-connected regions=" +
            std::to_string(g_undercutCandidateFaceIds.size()) + "/" +
            std::to_string(candidateRegionCount) +
            " | grid=7x7, face candidate threshold>=20% blocked samples" +
            ". Screening: ray occlusion is a side-action candidate, not a complete mouldability proof.";
        return env->NewStringUTF(message.c_str());
    } catch (const Standard_Failure& error) {
        const char* detail = error.GetMessageString();
        const std::string message = std::string("OpenCascade undercut analysis failed: ") +
            (detail ? detail : "unknown OCCT error");
        return env->NewStringUTF(message.c_str());
    } catch (const std::exception& error) {
        const std::string message = std::string("Undercut analysis failed: ") + error.what();
        return env->NewStringUTF(message.c_str());
    }
#else
    return env->NewStringUTF("This APK was built without OpenCascade BREP support.");
#endif
}
extern "C" JNIEXPORT jintArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getUndercutCandidateFaceIds(JNIEnv* env, jobject) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (g_undercutCandidateFaceIds.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
        return env->NewIntArray(0);
    jintArray result = env->NewIntArray(static_cast<jsize>(g_undercutCandidateFaceIds.size()));
    if (result && !g_undercutCandidateFaceIds.empty())
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(g_undercutCandidateFaceIds.size()),
                               g_undercutCandidateFaceIds.data());
    return result;
#else
    return env->NewIntArray(0);
#endif
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getUndercutCandidateRegionIds(JNIEnv* env, jobject) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (g_undercutCandidateRegionIds.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
        return env->NewIntArray(0);
    jintArray result = env->NewIntArray(static_cast<jsize>(g_undercutCandidateRegionIds.size()));
    if (result && !g_undercutCandidateRegionIds.empty())
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(g_undercutCandidateRegionIds.size()),
                               g_undercutCandidateRegionIds.data());
    return result;
#else
    return env->NewIntArray(0);
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mould3r_android_NativeModelBridge_getSplitSolidCount(JNIEnv*, jobject) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    return static_cast<jint>(g_splitSolids.size());
#else
    return 0;
#endif
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getSplitSolidVertices(JNIEnv* env, jobject, jint partIndex) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (partIndex < 0 || static_cast<size_t>(partIndex) >= g_splitSolids.size()) return env->NewFloatArray(0);
    std::vector<float> vertices;
    std::vector<uint32_t> indices;
    if (!triangulateShape(g_splitSolids[static_cast<size_t>(partIndex)], vertices, indices) ||
        vertices.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) return env->NewFloatArray(0);
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(vertices.size()));
    if (result && !vertices.empty()) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(vertices.size()), vertices.data());
    return result;
#else
    return env->NewFloatArray(0);
#endif
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getSplitSolidIndices(JNIEnv* env, jobject, jint partIndex) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (partIndex < 0 || static_cast<size_t>(partIndex) >= g_splitSolids.size()) return env->NewIntArray(0);
    std::vector<float> vertices;
    std::vector<uint32_t> indices;
    if (!triangulateShape(g_splitSolids[static_cast<size_t>(partIndex)], vertices, indices) ||
        indices.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) return env->NewIntArray(0);
    std::vector<jint> values(indices.begin(), indices.end());
    jintArray result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result && !values.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
#else
    return env->NewIntArray(0);
#endif
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getSelectedFaceBoundaryEdges(
    JNIEnv* env, jobject /* thiz */, jintArray selectedFaceIds) {
#ifdef MOULD3R_WITH_OCCT
    if (selectedFaceIds == nullptr) return env->NewFloatArray(0);
    const jsize selectedCount = env->GetArrayLength(selectedFaceIds);
    if (selectedCount <= 0) return env->NewFloatArray(0);

    std::vector<jint> requested(static_cast<size_t>(selectedCount));
    env->GetIntArrayRegion(selectedFaceIds, 0, selectedCount, requested.data());
    if (env->ExceptionCheck()) return env->NewFloatArray(0);

    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (!g_lastImportedModel || !g_lastImportedModel->hasShape ||
        g_lastImportedModel->meshes.empty()) return env->NewFloatArray(0);

    const auto& mesh = g_lastImportedModel->meshes.front();
    if (mesh.triangleFaceIds.empty()) return env->NewFloatArray(0);

    std::vector<bool> selected;
    uint32_t maxFaceId = 0;
    for (const auto id : mesh.triangleFaceIds) maxFaceId = std::max(maxFaceId, id);
    selected.resize(static_cast<size_t>(maxFaceId) + 1, false);
    for (const auto id : requested) {
        if (id > 0 && static_cast<size_t>(id) < selected.size()) selected[static_cast<size_t>(id)] = true;
    }

    TopTools_IndexedMapOfShape edgeMap;
    std::vector<int> selectedEdgeUse;
    uint32_t faceId = 0;
    for (TopExp_Explorer faceIt(g_lastImportedModel->shape, TopAbs_FACE);
         faceIt.More(); faceIt.Next()) {
        ++faceId;
        if (static_cast<size_t>(faceId) >= selected.size() || !selected[faceId]) continue;
        const TopoDS_Face face = TopoDS::Face(faceIt.Current());
        for (TopExp_Explorer edgeIt(face, TopAbs_EDGE); edgeIt.More(); edgeIt.Next()) {
            const TopoDS_Edge edge = TopoDS::Edge(edgeIt.Current());
            const Standard_Integer index = edgeMap.Add(edge);
            if (index > static_cast<Standard_Integer>(selectedEdgeUse.size())) {
                selectedEdgeUse.push_back(1);
            } else {
                ++selectedEdgeUse[static_cast<size_t>(index - 1)];
            }
        }
    }

    std::vector<jfloat> lines;
    for (Standard_Integer i = 1; i <= edgeMap.Extent(); ++i) {
        if (selectedEdgeUse[static_cast<size_t>(i - 1)] != 1) continue;
        const TopoDS_Edge edge = TopoDS::Edge(edgeMap(i));
        try {
            BRepAdaptor_Curve curve(edge);
            const double first = curve.FirstParameter();
            const double last = curve.LastParameter();
            if (!std::isfinite(first) || !std::isfinite(last) || !(last > first)) continue;
            constexpr int segments = 16;
            gp_Pnt previous = curve.Value(first);
            for (int step = 1; step <= segments; ++step) {
                const double parameter = first + (last - first) *
                    (static_cast<double>(step) / static_cast<double>(segments));
                const gp_Pnt current = curve.Value(parameter);
                lines.push_back(static_cast<jfloat>(previous.X()));
                lines.push_back(static_cast<jfloat>(previous.Y()));
                lines.push_back(static_cast<jfloat>(previous.Z()));
                lines.push_back(static_cast<jfloat>(current.X()));
                lines.push_back(static_cast<jfloat>(current.Y()));
                lines.push_back(static_cast<jfloat>(current.Z()));
                previous = current;
            }
        } catch (const Standard_Failure&) {
            continue;
        }
    }

    if (lines.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
        return env->NewFloatArray(0);
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(lines.size()));
    if (result && !lines.empty())
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(lines.size()), lines.data());
    return result;
#else
    return env->NewFloatArray(0);
#endif
}


extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mould3r_android_NativeModelBridge_getUndercutCandidatePoints(
    JNIEnv* env, jobject /* thiz */) {
#ifdef MOULD3R_WITH_OCCT
    std::lock_guard<std::mutex> lock(g_modelMutex);
    if (g_undercutCandidatePoints.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
        return env->NewFloatArray(0);
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(g_undercutCandidatePoints.size()));
    if (result && !g_undercutCandidatePoints.empty())
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(g_undercutCandidatePoints.size()),
                                 g_undercutCandidatePoints.data());
    return result;
#else
    return env->NewFloatArray(0);
#endif
}
