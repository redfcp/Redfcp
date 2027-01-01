cmake_minimum_required(VERSION 3.22.1)
project(redfcp)

set(FFMPEG_DIR $ENV{FFMPEG_DIR})
include_directories(${FFMPEG_DIR}/include)

add_library(avformat STATIC IMPORTED)
set_target_properties(avformat PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libavformat.a)

add_library(avcodec STATIC IMPORTED)
set_target_properties(avcodec PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libavcodec.a)

add_library(swscale STATIC IMPORTED)
set_target_properties(swscale PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libswscale.a)

add_library(swresample STATIC IMPORTED)
set_target_properties(swresample PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libswresample.a)

add_library(avutil STATIC IMPORTED)
set_target_properties(avutil PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libavutil.a)

add_library(engine SHARED engine.cpp)
find_library(log-lib log)
target_link_options(engine PRIVATE -Wl,-Bsymbolic)
target_link_libraries(engine avformat avcodec swscale swresample avutil ${log-lib} z m dl)
