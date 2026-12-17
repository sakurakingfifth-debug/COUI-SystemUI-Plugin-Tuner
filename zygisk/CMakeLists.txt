cmake_minimum_required(VERSION 3.22)
project(fctzygisk CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 由 build_zygisk.sh 传入
if (NOT DEFINED LSPLANT_DIR)
    set(LSPLANT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../.zygisk_deps")
endif ()
if (NOT DEFINED SHADOWHOOK_SO)
    set(SHADOWHOOK_SO "${CMAKE_CURRENT_SOURCE_DIR}/../../.zygisk_deps/libshadowhook.so")
endif ()
if (NOT DEFINED PAYLOAD_DEX)
    set(PAYLOAD_DEX "${CMAKE_CURRENT_SOURCE_DIR}/../../.zygisk_deps/payload.dex")
endif ()

set(BLOB_DIR ${CMAKE_CURRENT_BINARY_DIR}/blobs)
file(MAKE_DIRECTORY ${BLOB_DIR})
configure_file(${PAYLOAD_DEX} ${BLOB_DIR}/payload.dex COPYONLY)

set(BLOBS "")
foreach (name payload.dex)
    get_filename_component(stem ${name} NAME_WE)
    set(obj ${BLOB_DIR}/${stem}.o)
    add_custom_command(
            OUTPUT ${obj}
            COMMAND ${CMAKE_OBJCOPY} -I binary -O elf64-littleaarch64 -B aarch64 ${name} ${stem}.o
            DEPENDS ${BLOB_DIR}/${name}
            WORKING_DIRECTORY ${BLOB_DIR})
    list(APPEND BLOBS ${obj})
endforeach ()

add_library(fctzygisk SHARED
        jni/entry.cpp
        jni/bridge.cpp
        jni/art_symbols.cpp
        ${BLOBS})

target_include_directories(fctzygisk PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/jni
        ${LSPLANT_DIR}/include)

target_link_libraries(fctzygisk
        ${LSPLANT_DIR}/liblsplant_static.a
        ${LSPLANT_DIR}/libdobby.a
        ${LSPLANT_DIR}/libdex_builder_static.a
        log dl z)

# Zygisk 要求导出入口符号
target_link_options(fctzygisk PRIVATE -Wl,--export-dynamic)
