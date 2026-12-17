cmake_minimum_required(VERSION 3.22.1)
project(ftpmusic_lufs)

add_library(ebur128 STATIC
    libebur128/ebur128.c
    libebur128/ebur128/once.pthread.c
)
target_include_directories(ebur128 PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/libebur128
    ${CMAKE_CURRENT_SOURCE_DIR}/libebur128/queue
)
target_compile_definitions(ebur128 PRIVATE
    USE_SPEEX_RESAMPLER=0
)

add_library(ftpmusic_lufs SHARED
    jni/lufs_jni.cpp
)
target_link_libraries(ftpmusic_lufs
    ebur128
    log
)
target_include_directories(ftpmusic_lufs PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/libebur128
)
