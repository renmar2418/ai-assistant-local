cmake_minimum_required(VERSION 3.22.1)
project(localagent_llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp")

if(EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(STATUS "Building localagent_llama WITH llama.cpp backend from ${LLAMA_CPP_DIR}")
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)

    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(LLAMA_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "Target ARM64 architecture flags for ggml (override via -DLLAMA_ARM_ARCH=armv8-a for legacy devices)")
        set(GGML_CPU_ARM_ARCH "${LLAMA_ARM_ARCH}" CACHE STRING "" FORCE)
        message(STATUS "Enabling ARM64 SIMD for arm64-v8a: GGML_CPU_ARM_ARCH=${GGML_CPU_ARM_ARCH}")
    endif()

    add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build" EXCLUDE_FROM_ALL)

    add_library(localagent_llama SHARED llama_jni.cpp)
    target_compile_definitions(localagent_llama PRIVATE HAVE_LLAMA_CPP=1)
    target_include_directories(localagent_llama PRIVATE
        "${LLAMA_CPP_DIR}/include"
        "${LLAMA_CPP_DIR}/ggml/include"
    )
    target_link_libraries(localagent_llama PRIVATE llama ggml log android)
else()
    message(STATUS "Building localagent_llama in bridge-ready mode (HAVE_LLAMA_CPP=0)")
    add_library(localagent_llama SHARED llama_jni.cpp)
    target_compile_definitions(localagent_llama PRIVATE HAVE_LLAMA_CPP=0)
    target_link_libraries(localagent_llama PRIVATE log android)
endif()
