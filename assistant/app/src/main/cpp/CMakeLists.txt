cmake_minimum_required(VERSION 3.22)
project(questquiet LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
# Explicit, pinned CPU-only configuration. No external BLAS, accelerator,
# optional kernel libraries, remotely fetched CMake dependencies or system GGML.
foreach(flag BUILD_SHARED_LIBS WHISPER_BUILD_IS_DEV WHISPER_BUILD_TESTS WHISPER_BUILD_EXAMPLES WHISPER_BUILD_SERVER WHISPER_CURL WHISPER_SDL2 WHISPER_COREML WHISPER_OPENVINO WHISPER_VITISAI WHISPER_USE_SYSTEM_GGML WHISPER_USE_SYSTEM_LLAMA GGML_BACKEND_DL GGML_NATIVE GGML_BLAS GGML_ACCELERATE GGML_LLAMAFILE GGML_OPENMP GGML_OPENMP_FETCH GGML_CPU_KLEIDIAI GGML_CPU_ALL_VARIANTS GGML_CUDA GGML_MUSA GGML_HIP GGML_VULKAN GGML_WEBGPU GGML_METAL GGML_SYCL GGML_OPENVINO GGML_OPENCL GGML_RPC GGML_HEXAGON GGML_ZDNN GGML_VIRTGPU GGML_VIRTGPU_BACKEND GGML_ET GGML_ZENDNN GGML_BUILD_TESTS GGML_BUILD_EXAMPLES)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()
set(GGML_CPU ON CACHE BOOL "" FORCE)
# Quest 3 and 3S support vector FP16 and integer dot products.
set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod" CACHE STRING "" FORCE)
set(FETCHCONTENT_FULLY_DISCONNECTED ON CACHE BOOL "" FORCE)
set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../build/offline-speech/whisper.cpp")
if(NOT EXISTS "${WHISPER_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "Run bash assistant/scripts/prepare-quiet-speech.sh before building")
endif()
add_subdirectory("${WHISPER_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/whisper-build" EXCLUDE_FROM_ALL)
# Android's debuggable build can otherwise append -O0 to the release flags.
foreach(kernel ggml-base ggml-cpu whisper)
    target_compile_options(${kernel} PRIVATE -O3)
endforeach()
add_library(questquiet SHARED quiet_jni.cpp)
target_compile_options(questquiet PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(questquiet PRIVATE whisper log android)

include(flite.cmake)
add_library(questvoice SHARED voice_jni.c)
target_link_libraries(questvoice PRIVATE localvoice)

# Native SPAKE2 is required for Android pairing interoperability. Sources are
# pinned, prepared and security-patched before Gradle configuration.
set(SPAKE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../build/wireless-adb/native")
if(NOT EXISTS "${SPAKE_DIR}/spake2.c")
    message(FATAL_ERROR "Run bash assistant/scripts/prepare-wireless-adb.sh before building")
endif()
add_library(spake2 SHARED "${SPAKE_DIR}/spake2.c" "${SPAKE_DIR}/sha512.c" "${SPAKE_DIR}/spake2_jni.cpp")
target_include_directories(spake2 PRIVATE "${SPAKE_DIR}/include")
target_compile_options(spake2 PRIVATE -O2 -fvisibility=hidden)
