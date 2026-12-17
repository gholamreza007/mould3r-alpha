package com.mould3r.android

/**
 * JNI boundary for the portable C++ geometry layer.
 * The current native target only validates the local file handoff; it does
 * not parse STEP/STL/OBJ geometry until the OCCT Android build is integrated.
 */
object NativeModelBridge {
    init {
        System.loadLibrary("mould3r_native")
    }

    external fun inspectLocalFile(path: String): String
}
