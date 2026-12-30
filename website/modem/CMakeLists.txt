# Builds the SDK's own modem for the browser. See build.sh.
cmake_minimum_required(VERSION 3.22.1)
project(noctule_modem_web CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(SDK "${CMAKE_CURRENT_LIST_DIR}/../../noctule-modem-ggwave/src/main/cpp")
include("${SDK}/ggwave_source.cmake")
include("${SDK}/patch_ggwave.cmake")
set(PATCHED "${CMAKE_CURRENT_BINARY_DIR}/ggwave-patched/src/ggwave.cpp")
noctule_patch_ggwave("${GGWAVE_SOURCE_DIR}" "${PATCHED}")

add_executable(modem web_bridge.cpp "${SDK}/modem.cpp" "${PATCHED}")
target_include_directories(modem PRIVATE "${SDK}" "${GGWAVE_SOURCE_DIR}/include" "${GGWAVE_SOURCE_DIR}/src")
target_link_options(modem PRIVATE
    -sMODULARIZE -sEXPORT_ES6 -sSINGLE_FILE -sENVIRONMENT=web,worker,node -sALLOW_MEMORY_GROWTH -sFILESYSTEM=0
    -sEXPORTED_FUNCTIONS=_malloc,_free -sEXPORTED_RUNTIME_METHODS=HEAPU8,HEAPF32)
