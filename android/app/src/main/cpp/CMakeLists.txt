cmake_minimum_required(VERSION 3.22.1)
project(firingorder_jni LANGUAGES CXX)

add_library(firingorder_jni SHARED firing_order_android.cpp)

target_include_directories(firingorder_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../../..
)

target_compile_features(firingorder_jni PRIVATE cxx_std_17)
target_compile_options(firingorder_jni PRIVATE -O3 -Wall -Wextra)
target_link_options(firingorder_jni PRIVATE "-Wl,-z,max-page-size=16384")

find_library(AAUDIO_LIB aaudio REQUIRED)
find_library(LOG_LIB log REQUIRED)

target_link_libraries(firingorder_jni PRIVATE ${AAUDIO_LIB} ${LOG_LIB})
