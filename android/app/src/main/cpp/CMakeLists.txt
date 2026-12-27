cmake_minimum_required(VERSION 3.22.1)
project(firingorder_jni LANGUAGES CXX)

set(FO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../..")
set(FO_SRC "${FO_ROOT}/firing-order.cpp")
set(FO_ECO_GEN "${CMAKE_CURRENT_BINARY_DIR}/firing_order_eco_gen.inc")

file(READ "${FO_SRC}" FO_CONTENT)
string(REPLACE "constexpr int    RATE = 48000;" "constexpr int    RATE = 24000;" FO_ECO_CONTENT "${FO_CONTENT}")
if(FO_CONTENT STREQUAL FO_ECO_CONTENT)
    message(FATAL_ERROR "Failed to generate ECO simulation source: RATE = 48000 line not found in firing-order.cpp")
endif()

set(WRITE_ECO TRUE)
if(EXISTS "${FO_ECO_GEN}")
    file(READ "${FO_ECO_GEN}" EXISTING_ECO)
    if(EXISTING_ECO STREQUAL FO_ECO_CONTENT)
        set(WRITE_ECO FALSE)
    endif()
endif()
if(WRITE_ECO)
    file(WRITE "${FO_ECO_GEN}" "${FO_ECO_CONTENT}")
endif()

set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${FO_SRC}")

add_library(firingorder_jni SHARED
    firing_order_android.cpp
    sim_hq.cpp
    sim_eco.cpp
)

target_include_directories(firingorder_jni PRIVATE
    "${FO_ROOT}"
    "${CMAKE_CURRENT_BINARY_DIR}"
)

target_compile_features(firingorder_jni PRIVATE cxx_std_17)
target_compile_options(firingorder_jni PRIVATE -O3 -fno-math-errno -fno-trapping-math -Wall -Wextra)
target_link_options(firingorder_jni PRIVATE "-Wl,-z,max-page-size=16384")

find_library(AAUDIO_LIB aaudio REQUIRED)
find_library(LOG_LIB log REQUIRED)

target_link_libraries(firingorder_jni PRIVATE ${AAUDIO_LIB} ${LOG_LIB})
