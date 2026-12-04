# libtgflipcalls.so: the voice part of calls (docs/calls-plan.md). build.sh puts this file into a folder
# that links Telegram Android's native folder, so the paths below (third_party/..., voip/..., tgcalls/...)
# are theirs. Their voip/CMakeLists.txt defines the tgcalls and WebRTC targets (source lists only; it builds
# no Telegram code into tgcalls); the target voipandroid also holds Telegram's own glue (voip/*.cpp, GPL),
# which is taken out below, so the library is tgcalls (LGPL-3.0), WebRTC (BSD), their prebuilt codec and
# BoringSSL archives, and our glue (tgflip/, src/ here).
cmake_minimum_required(VERSION 3.16)
project(tgflipcalls C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_FLAGS "-DANDROID")
set(CMAKE_C_FLAGS "-w -std=c11 -DANDROID -D_LARGEFILE_SOURCE=1 -Wno-error=implicit-function-declaration")
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -ffunction-sections -fdata-sections -fvisibility=hidden")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden")
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,--gc-sections -Wl,--icf=safe -Wl,-Bsymbolic")

set(CAN_COMPILE_SME FALSE CACHE INTERNAL "Disable libyuv SME" FORCE)
add_subdirectory(third_party/libyuv ${CMAKE_CURRENT_BINARY_DIR}/libyuv EXCLUDE_FROM_ALL)

# Abseil as C++20 with NDEBUG, as WebRTC is compiled (its containers change with NDEBUG)
set(CMAKE_CXX_STANDARD 20)
set(ABSL_PROPAGATE_CXX_STD ON)
set(ABSL_BUILD_TESTING OFF)
set(ABSL_ENABLE_INSTALL OFF)
get_directory_property(SAVED_DEFS COMPILE_DEFINITIONS)
add_compile_definitions(NDEBUG)
add_subdirectory(third_party/absl ${CMAKE_CURRENT_BINARY_DIR}/absl EXCLUDE_FROM_ALL)
set_directory_properties(PROPERTIES COMPILE_DEFINITIONS "${SAVED_DEFS}")
set(CMAKE_CXX_STANDARD 17)

add_library(webrtc_absl INTERFACE)
target_link_libraries(webrtc_absl INTERFACE
        absl::base absl::strings absl::str_format absl::cord absl::synchronization absl::time absl::status
        absl::statusor absl::hash absl::flat_hash_map absl::flat_hash_set absl::flags absl::flags_parse
        absl::random_random absl::random_distributions absl::crc32c absl::log absl::check)

foreach(lib avutil avformat avcodec swresample swscale crypto ssl libvpx libdav1d libopus tde2e tdutils)
    add_library(${lib} STATIC IMPORTED)
    string(REGEX REPLACE "^lib" "" file ${lib})
    set_target_properties(${lib} PROPERTIES
            IMPORTED_LOCATION ${CMAKE_HOME_DIRECTORY}/prebuild/lib/${ANDROID_ABI}/lib${file}.a)
endforeach()

include(${CMAKE_HOME_DIRECTORY}/voip/CMakeLists.txt)

# WebRTC asks the NDK's cpufeatures which ARM features the phone has (NEON)
add_library(cpufeatures STATIC ${ANDROID_NDK}/sources/android/cpufeatures/cpu-features.c)
target_include_directories(cpufeatures PUBLIC ${ANDROID_NDK}/sources/android/cpufeatures)
target_link_libraries(cpufeatures PUBLIC dl)
target_link_libraries(tgcalls PUBLIC cpufeatures)
target_link_libraries(voipandroid PUBLIC cpufeatures)

# Telegram's own glue out of voipandroid: only tgcalls' Android platform code and WebRTC's Android SDK stay
get_target_property(VOIP_ANDROID_SOURCES voipandroid SOURCES)
list(FILTER VOIP_ANDROID_SOURCES EXCLUDE REGEX "^voip/[^/]+\\.cpp$|^voip/broadcast/")
set_property(TARGET voipandroid PROPERTY SOURCES ${VOIP_ANDROID_SOURCES})

add_library(tgflipcalls SHARED tgflip/tgflip_calls.cpp)
set_target_properties(tgflipcalls PROPERTIES CXX_STANDARD 20 CXX_STANDARD_REQUIRED ON)
target_link_options(tgflipcalls PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(tgflipcalls
        -Wl,--whole-archive rnnoise openh264 voipandroid -Wl,--no-whole-archive
        webrtc_absl tgcalls tgcalls_tp
        avformat avcodec swresample swscale libvpx libdav1d libopus tde2e tdutils yuv avutil ssl crypto
        log z GLESv2 EGL android OpenSLES)
