# Builds the SDK's own modem for the browser. See build.sh.
cmake_minimum_required(VERSION 3.22.1)
project(noctule_modem_web CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(SDK "${CMAKE_CURRENT_LIST_DIR}/../../noctule-modem-ggwave/src/main/cpp")

add_executable(modem web_bridge.cpp "${SDK}/modem.cpp" "${SDK}/receiver.cpp" "${SDK}/sender.cpp")
target_include_directories(modem PRIVATE "${SDK}")
target_link_options(modem PRIVATE
    -sMODULARIZE -sEXPORT_ES6 -sSINGLE_FILE -sENVIRONMENT=web,worker,node -sALLOW_MEMORY_GROWTH -sFILESYSTEM=0
    -sEXPORTED_FUNCTIONS=_malloc,_free -sEXPORTED_RUNTIME_METHODS=HEAPU8,HEAPF32)
