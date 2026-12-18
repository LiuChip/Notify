cmake_minimum_required(VERSION 3.22.1)
project(message_ai_audio LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

add_subdirectory(third_party/whisper.cpp whisper-build)

# Unoptimized inference kernels can time out even on short audio in Debug builds.
# Keep the JNI bridge debuggable and leave Release optimization flags untouched.
foreach(kernel IN ITEMS ggml-base ggml-cpu whisper)
    target_compile_options(${kernel} PRIVATE $<$<CONFIG:Debug>:-O2>)
endforeach()

add_library(message_ai_whisper SHARED whisper_jni.cpp)
find_library(android-log log)
target_link_libraries(message_ai_whisper PRIVATE whisper ${android-log})
target_compile_options(message_ai_whisper PRIVATE -fvisibility=hidden -fno-exceptions)
# Android 15+ devices may use 16 KiB memory pages; align every PT_LOAD segment.
target_link_options(message_ai_whisper PRIVATE "-Wl,-z,max-page-size=16384")
