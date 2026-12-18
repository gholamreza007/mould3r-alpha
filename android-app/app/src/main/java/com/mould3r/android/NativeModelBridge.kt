package com.mould3r.android

/**
 * JNI boundary for the portable C++ geometry layer.
 * The Android ARM64 target uses OpenCascade 7.9.3 to import STEP/STP, STL and
 * OBJ files. Imported mesh statistics are returned to the UI; interactive
 * viewport access to the retained BREP is still under development.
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
}
