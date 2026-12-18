package com.mould3r.android

/**
 * JNI boundary for the portable C++ geometry layer.
 * The Android ARM64 target uses OpenCascade 7.9.3 to import STEP/STP, STL and
 * OBJ files. Imported meshes, STEP face identifiers, and selected-face boundary curves
 * are exposed to the Android viewport through JNI.
 */
object NativeModelBridge {
    init {
        System.loadLibrary("mould3r_native")
    }

    external fun inspectLocalFile(path: String): String
    external fun getLastMeshVertices(): FloatArray
    external fun getLastMeshIndices(): IntArray
    external fun getLastMeshFaceIds(): IntArray
    external fun getSelectedFaceBoundaryEdges(faceIds: IntArray): FloatArray
    external fun splitModelByPlane(axis: Int, offset: Float): String
    external fun analyzeUndercuts(pullAxis: Int): String
    external fun getUndercutCandidatePoints(): FloatArray
    external fun getUndercutCandidateFaceIds(): IntArray
    external fun getUndercutCandidateRegionIds(): IntArray
    external fun getSplitSolidCount(): Int
    external fun getSplitSolidVertices(partIndex: Int): FloatArray
    external fun getSplitSolidIndices(partIndex: Int): IntArray
}
