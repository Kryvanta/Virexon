cmake_minimum_required(VERSION 3.22.1)

project(Virexon)

set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O2 -Wno-unused-function -Wimplicit-function-declaration")

add_subdirectory(patchelf)

# Virexon native runtime library (OpenXR VR disabled for mobile MVP; prebuilt libevshim/libSDL2 packaged via jniLibs).
add_library(winlator SHARED
        xr/xr_stub.c
        winlator/drawable.c
        winlator/gpu_image.c
        winlator/sysvshared_memory.c
        winlator/xconnector_epoll.c
        winlator/alsa_client.c
        winlator/patchelf_wrapper.cpp
        winlator/vulkan.cpp
)

target_link_libraries(winlator
        log
        android
        jnigraphics
        aaudio
        EGL
        GLESv2
        GLESv3
)
