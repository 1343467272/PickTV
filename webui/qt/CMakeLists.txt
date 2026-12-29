cmake_minimum_required(VERSION 3.16)
project(picktv-app LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

# 本机优化：面向当前构建机器的 CPU 指令集与微架构（仅适合本机/同机分发）
if(CMAKE_CXX_COMPILER_ID MATCHES "GNU|Clang")
    add_compile_options(-march=native -mtune=native)
endif()

find_package(Qt6 REQUIRED COMPONENTS Widgets WebEngineWidgets WebEngineQuick)

qt_add_executable(picktv-app main.cpp)
target_link_libraries(picktv-app PRIVATE
    Qt6::Widgets
    Qt6::WebEngineWidgets
    Qt6::WebEngineQuick
)
