cmake_minimum_required(VERSION 3.22.1)
project(engine)

set(FF_DIR ${CMAKE_BINARY_DIR}/ff)
file(MAKE_DIRECTORY ${FF_DIR})

if(NOT EXISTS ${FF_DIR}/aar/jni/${ANDROID_ABI}/libavformat.so)
    file(DOWNLOAD
        https://repo1.maven.org/maven2/dev/jdtech/mpv/libmpv/0.5.0/libmpv-0.5.0.aar
        ${FF_DIR}/libmpv.aar SHOW_PROGRESS)
    file(ARCHIVE_EXTRACT INPUT ${FF_DIR}/libmpv.aar
        DESTINATION ${FF_DIR}/aar)
endif()

if(NOT EXISTS ${FF_DIR}/ffmpeg-7.1.1/libavformat/avformat.h)
    file(DOWNLOAD
        https://ffmpeg.org/releases/ffmpeg-7.1.1.tar.xz
        ${FF_DIR}/ffmpeg.tar.xz SHOW_PROGRESS)
    file(ARCHIVE_EXTRACT INPUT ${FF_DIR}/ffmpeg.tar.xz
        DESTINATION ${FF_DIR})
endif()

file(MAKE_DIRECTORY ${FF_DIR}/gen/libavutil)
file(WRITE ${FF_DIR}/gen/libavutil/avconfig.h
"#ifndef AVUTIL_AVCONFIG_H
#define AVUTIL_AVCONFIG_H
#define AV_HAVE_BIGENDIAN 0
#define AV_HAVE_FAST_UNALIGNED 1
#define AV_HAVE_INCOMPATIBLE_LIBAV_ABI 0
#endif
")
file(WRITE ${FF_DIR}/gen/libavutil/ffversion.h
"#ifndef AVUTIL_FFVERSION_H
#define AVUTIL_FFVERSION_H
#define FFMPEG_VERSION \"7.1.1\"
#endif
")

foreach(lib avformat avcodec avutil swscale swresample)
    add_library(${lib} SHARED IMPORTED)
    set_target_properties(${lib} PROPERTIES IMPORTED_LOCATION
        ${FF_DIR}/aar/jni/${ANDROID_ABI}/lib${lib}.so)
endforeach()

add_library(engine SHARED engine.cpp)
target_include_directories(engine PRIVATE
    ${FF_DIR}/gen
    ${FF_DIR}/ffmpeg-7.1.1)
target_link_libraries(engine
    avformat avcodec avutil swscale swresample
    log android)
