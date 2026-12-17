cmake_minimum_required(VERSION 3.22.1)
project(mould3r_android_native LANGUAGES CXX)

add_library(mould3r_native SHARED
    native_model_bridge.cpp
)
target_compile_features(mould3r_native PRIVATE cxx_std_17)
target_compile_options(mould3r_native PRIVATE -Wall -Wextra -Wpedantic -fexceptions -frtti)

# The ordinary APK workflow can still build the shell without OCCT. The
# dedicated OCCT workflow supplies OCCT_ROOT and enables the real importer.
if(DEFINED OCCT_ROOT AND EXISTS "${OCCT_ROOT}/include/opencascade/STEPControl_Reader.hxx")
    include(FetchContent)
    set(GLM_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    FetchContent_Declare(glm
        GIT_REPOSITORY https://github.com/g-truc/glm.git
        GIT_TAG 1.0.1
        GIT_SHALLOW TRUE
    )
    FetchContent_MakeAvailable(glm)

    file(GLOB OCCT_LIBRARIES "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/arm64-v8a/libTK*.so")
    if(NOT OCCT_LIBRARIES)
        message(FATAL_ERROR "No OpenCascade shared libraries found in app/src/main/jniLibs/arm64-v8a")
    endif()

    target_sources(mould3r_native PRIVATE
        geometry/FileImporter.cpp
        geometry/MeshSimplify.cpp
        geometry/MeshImportSettingsAndroid.cpp
    )
    target_include_directories(mould3r_native PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/geometry"
        "${OCCT_ROOT}/include"
        "${OCCT_ROOT}/include/opencascade"
    )
    target_link_libraries(mould3r_native PRIVATE glm::glm ${OCCT_LIBRARIES})
    target_compile_definitions(mould3r_native PRIVATE MOULD3R_WITH_OCCT=1)
    message(STATUS "Mould3r Android geometry importer enabled: ${OCCT_ROOT}")
else()
    message(WARNING "OCCT_ROOT not supplied; building file-handoff-only native bridge")
endif()
