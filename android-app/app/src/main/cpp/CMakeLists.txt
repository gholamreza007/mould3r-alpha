cmake_minimum_required(VERSION 3.22.1)
project(mould3r_android_native LANGUAGES CXX)

add_library(mould3r_native SHARED
    native_model_bridge.cpp
)

target_compile_features(mould3r_native PRIVATE cxx_std_17)
target_compile_options(mould3r_native PRIVATE -Wall -Wextra -Wpedantic)
