cmake_minimum_required(VERSION 3.22.1)
project(better_translation C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # LlamaModel.available checks for these instructions before loading.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod" CACHE STRING "" FORCE)
endif()

# LLAMA_CPP_DIR may point to an existing checkout; otherwise the pinned version is fetched.
if(LLAMA_CPP_DIR)
    add_subdirectory(${LLAMA_CPP_DIR} llama.cpp EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(llama_cpp
        # Pull request 22836 (not merged yet): adds the STQ1_0 format of the 1.25-bit model
        URL https://github.com/ggml-org/llama.cpp/archive/1e411d8f5a1e23525fa3265dfb4bd76265465397.tar.gz)
    FetchContent_MakeAvailable(llama_cpp)
endif()

if(ANDROID)
    add_library(better_translation SHARED jni.cpp translator_core.cpp)
    target_link_libraries(better_translation PRIVATE llama log)
    target_link_options(better_translation PRIVATE -Wl,-z,max-page-size=16384)
else()
    # Only for checking on a computer: compiles the same code, including the JNI part.
    find_package(JNI REQUIRED)
    add_library(better_translation SHARED jni.cpp translator_core.cpp)
    target_include_directories(better_translation PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(better_translation PRIVATE llama)
    set_target_properties(better_translation llama PROPERTIES POSITION_INDEPENDENT_CODE ON)
endif()
