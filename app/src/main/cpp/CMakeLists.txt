cmake_minimum_required(VERSION 3.22.1)
project("nexframe_engine" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    nexframe_engine
    SHARED
    nexframe_types.h
    optical_flow.cpp
    frame_interpolation.cpp
    radix_upscale.cpp
    voice_changer.cpp
    native_bridge.cpp
)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(nexframe_engine PRIVATE NEXFRAME_HAS_NEON=1)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    target_compile_options(nexframe_engine PRIVATE -mfpu=neon)
    target_compile_definitions(nexframe_engine PRIVATE NEXFRAME_HAS_NEON=1)
else()
    target_compile_definitions(nexframe_engine PRIVATE NEXFRAME_HAS_NEON=0)
endif()

find_library(log-lib log)
find_library(android-lib android)
find_library(jnigraphics-lib jnigraphics)
find_library(vulkan-lib vulkan)

target_link_libraries(
    nexframe_engine
    ${log-lib}
    ${android-lib}
    ${jnigraphics-lib}
    dl
)

if(vulkan-lib)
    target_link_libraries(nexframe_engine ${vulkan-lib})
    target_compile_definitions(nexframe_engine PRIVATE NEXFRAME_HAS_VULKAN_LIB=1)
else()
    target_compile_definitions(nexframe_engine PRIVATE NEXFRAME_HAS_VULKAN_LIB=0)
endif()
