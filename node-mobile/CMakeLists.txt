cmake_minimum_required(VERSION 3.22.1)
project(picktv_node_mobile)

add_library(libnode SHARED IMPORTED)
set_target_properties(libnode PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/build/generated/node-runtime/jniLibs/${ANDROID_ABI}/libnode.so")

add_library(picktv-node SHARED src/main/cpp/node_runtime.cpp)
find_library(log-lib log)
target_link_options(picktv-node PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(picktv-node libnode ${log-lib})
