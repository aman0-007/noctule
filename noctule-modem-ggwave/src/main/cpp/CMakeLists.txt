cmake_minimum_required(VERSION 3.22.1)
project(noctule_modem_ggwave CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

include(ggwave_source.cmake)
include(patch_ggwave.cmake)

# Host-only: "address,undefined" or "thread". See the nativeTest tasks in build.gradle.kts.
set(NOCTULE_SANITIZE "" CACHE STRING "Sanitizers for the host test binary")
if(NOCTULE_SANITIZE)
    add_compile_options(-fsanitize=${NOCTULE_SANITIZE} -fno-omit-frame-pointer -g)
    add_link_options(-fsanitize=${NOCTULE_SANITIZE})
endif()

# Hidden, so our copy of ggwave and its mutable globals cannot be shared with another library's.
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

set(GGWAVE_PATCHED_CPP "${CMAKE_CURRENT_BINARY_DIR}/ggwave-patched/src/ggwave.cpp")
noctule_patch_ggwave("${GGWAVE_SOURCE_DIR}" "${GGWAVE_PATCHED_CPP}")

add_library(ggwave_pinned STATIC "${GGWAVE_PATCHED_CPP}")
target_include_directories(ggwave_pinned SYSTEM PUBLIC "${GGWAVE_SOURCE_DIR}/include")
target_include_directories(ggwave_pinned PRIVATE "${GGWAVE_SOURCE_DIR}/src")

add_library(noctule_modem_core STATIC modem.cpp)
target_link_libraries(noctule_modem_core PUBLIC ggwave_pinned)
target_compile_options(noctule_modem_core PRIVATE -Wall -Wextra -Werror)

add_library(noctule_modem_ggwave SHARED jni_bridge.cpp)
target_link_libraries(noctule_modem_ggwave PRIVATE noctule_modem_core)
target_compile_options(noctule_modem_ggwave PRIVATE -Wall -Wextra -Werror)
if(UNIX AND NOT APPLE)
    target_link_options(noctule_modem_ggwave PRIVATE -Wl,--exclude-libs,ALL)
endif()

if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(noctule_modem_ggwave SYSTEM PRIVATE ${JNI_INCLUDE_DIRS})

    find_package(Threads REQUIRED)
    add_executable(modem_test "${CMAKE_CURRENT_LIST_DIR}/../../test/cpp/modem_test.cpp")
    target_include_directories(modem_test PRIVATE "${CMAKE_CURRENT_LIST_DIR}")
    target_link_libraries(modem_test PRIVATE noctule_modem_core Threads::Threads)
endif()
