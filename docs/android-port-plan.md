# Mould3r Android port

## Target

Produce a native Android APK for Mould3r. A Linux desktop build is not a product target; Linux runners are used only as disposable CI infrastructure when useful.

## Current upstream architecture

The existing application is a C++20 desktop program. Its UI and viewport are built around wxWidgets and OpenGL, while its geometry and exchange layer uses OpenCascade (OCCT), GLM and other native libraries. The current CMake target links the desktop UI and geometry dependencies into one executable, so it is not yet an Android application.

The README documents STEP/STL/OBJ import, fixture placement, sprue/runner/gate/vent design, mould-half boolean generation and STEP export. Those workflows are desktop-oriented today.

## Android strategy

1. Establish a reproducible Android Gradle/NDK application and APK CI pipeline.
2. Separate portable geometry, file-format and project-data code from wxWidgets windows, dialogs and desktop-specific services.
3. Build the portable C++ layer as Android ARM64 native libraries with the Android NDK and CMake.
4. Expose a narrow native API to the Android UI through JNI.
5. Implement a touch-first Android interface and 3D viewport. Keep CAD operations in C++ rather than rewriting geometry in Kotlin.
6. Port workflows incrementally and validate each one with geometry tests and real STEP round-trips on Android.

## Important technical constraints

- Do not attempt to compile the current desktop executable unchanged for Android.
- wxWidgets desktop windows, desktop file paths and the current OpenGL canvas are not an Android UI.
- OCCT Android/NDK compatibility, third-party dependency builds, ABI packaging and licensing must be validated in CI before claiming native CAD support.
- The initial Android app shell is only a packaging/CI milestone. It does not yet import models or perform CAD operations.
- The first useful vertical slice should be: open a STEP file through Android's Storage Access Framework, read it with an Android-built OCCT library, display a triangulated preview, then export a STEP file.

## User-facing scope

The long-term target is a specialist mould-design tool, with the upstream injection-mould workflows retained where practical and later extensions for multi-part tooling and investment-casting wax moulds. No such additional wax-mould functionality is claimed to exist in the current upstream source.


## Android native bridge milestone

The Android app now has an NDK/CMake shared-library target and a Kotlin/JNI boundary.
The current native bridge verifies that a selected STEP/STP/STL/OBJ document was copied
to app-private storage and reports its byte size. This is deliberately only a file-handoff
smoke test: it does not parse geometry. The next native milestone is to build and package
OpenCascade for Android ARM64, then connect the existing FileImporter implementation
without wxWidgets or the desktop OpenGL canvas.
