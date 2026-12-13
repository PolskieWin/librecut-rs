cmake_minimum_required(VERSION 3.22.1)
project(librecut_whisper LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Enforce 16 KB ELF page alignment on Android 15+
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp")

if(EXISTS "${WHISPER_DIR}/CMakeLists.txt")
    message(STATUS "LibreCut: Building with whisper.cpp from ${WHISPER_DIR}")
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

    add_subdirectory("${WHISPER_DIR}" whisper_build EXCLUDE_FROM_ALL)

    add_library(librecut_whisper SHARED whisper_jni.cpp)
    target_compile_definitions(librecut_whisper PRIVATE LIBRECUT_HAS_WHISPER=1)
    target_include_directories(librecut_whisper PRIVATE
        "${WHISPER_DIR}/include"
        "${WHISPER_DIR}/ggml/include"
    )
    target_link_libraries(librecut_whisper PRIVATE whisper log)
else()
    message(WARNING "LibreCut: whisper.cpp directory not found; building fallback JNI bridge")
    add_library(librecut_whisper SHARED whisper_jni.cpp)
    target_compile_definitions(librecut_whisper PRIVATE LIBRECUT_HAS_WHISPER=0)
    target_link_libraries(librecut_whisper PRIVATE log)
endif()
