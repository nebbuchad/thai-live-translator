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
    # Every phone with enough memory for this model has these instructions.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod" CACHE STRING "" FORCE)
endif()

# LLAMA_CPP_DIR may point to an existing checkout; otherwise the pinned version is fetched.
if(LLAMA_CPP_DIR)
    add_subdirectory(${LLAMA_CPP_DIR} llama.cpp EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(llama_cpp
        # tag b13758
        URL https://github.com/ggml-org/llama.cpp/archive/df263f8d224348370e1c5cd0cab7cd04c863f953.tar.gz)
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
