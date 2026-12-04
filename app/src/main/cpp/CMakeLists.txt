# Native LLM bridge: llama.cpp (vendored, CPU backend) + JNI wrapper.
cmake_minimum_required(VERSION 3.22.1)
project(unwritten_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)

if (ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    # Galaxy S24 FE (Exynos 2400e) cores are Armv9.2; armv8.2-a+dotprod+fp16 keeps compatibility with
    # older arm64 devices. Add +i8mm after on-device benchmarking confirms the gain.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

add_subdirectory(llama.cpp)

add_library(unwritten_llm SHARED llama_jni.cpp)
target_link_libraries(unwritten_llm PRIVATE llama ggml)
if (ANDROID)
    target_link_libraries(unwritten_llm PRIVATE android log)
else()
    find_package(JNI REQUIRED)
    target_include_directories(unwritten_llm PRIVATE ${JNI_INCLUDE_DIRS})
endif()
