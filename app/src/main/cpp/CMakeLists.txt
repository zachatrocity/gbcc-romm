cmake_minimum_required(VERSION 3.18.1)
project(gbcc)

set(GBCC_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../libs/gbcc)

add_library(gbcc SHARED
	gbcc.cpp
	${GBCC_DIR}/src/apu.c
	${GBCC_DIR}/src/args.c
	${GBCC_DIR}/src/audio.c
	${GBCC_DIR}/src/audio_platform/opensl.c
	${GBCC_DIR}/src/bit_utils.c
	${GBCC_DIR}/src/camera.c
	${GBCC_DIR}/src/cheats.c
	${GBCC_DIR}/src/colour.c
	${GBCC_DIR}/src/config.c
	${GBCC_DIR}/src/core.c
	${GBCC_DIR}/src/cpu.c
	${GBCC_DIR}/src/debug.c
	${GBCC_DIR}/src/gbcc.c
	${GBCC_DIR}/src/hdma.c
	${GBCC_DIR}/src/input.c
	${GBCC_DIR}/src/mbc.c
	${GBCC_DIR}/src/memory.c
	${GBCC_DIR}/src/menu.c
	${GBCC_DIR}/src/ops.c
	${GBCC_DIR}/src/palettes.c
	${GBCC_DIR}/src/ppu.c
	${GBCC_DIR}/src/printer.c
	${GBCC_DIR}/src/save.c
	${GBCC_DIR}/src/time_diff.c
	${GBCC_DIR}/src/vram_window.c
	${GBCC_DIR}/src/wav.c
	${GBCC_DIR}/src/window.c)

target_compile_options(gbcc PRIVATE
	-O3
	-pthread
	-gfull
	-flto=full
	-fno-omit-frame-pointer)

target_link_options(gbcc PRIVATE
	-O3
	-pthread
	-gfull
	-flto=full
	-fno-omit-frame-pointer)

target_include_directories(gbcc PRIVATE
	${GBCC_DIR}/src)

target_compile_definitions(gbcc PRIVATE
	PRINTER_SOUND_PATH="print.wav"
	TILESET_PATH="tileset.png"
	CAMERA_PATH="camera.png"
	SHADER_PATH="shaders/")

target_link_libraries(gbcc PRIVATE
	log
	GLESv3
	OpenSLES)

# mGBA static GBA-only core
set(MGBA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../libs/mgba)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(LIBMGBA_ONLY ON CACHE BOOL "" FORCE)
set(BUILD_STATIC ON CACHE BOOL "" FORCE)
set(BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(M_CORE_GBA ON CACHE BOOL "" FORCE)
set(M_CORE_GB OFF CACHE BOOL "" FORCE)
set(SKIP_GIT ON CACHE BOOL "" FORCE)
set(USE_ZLIB ON CACHE BOOL "" FORCE)
set(BUILD_GL OFF CACHE BOOL "" FORCE)
set(BUILD_GLES2 OFF CACHE BOOL "" FORCE)
set(BUILD_GLES3 OFF CACHE BOOL "" FORCE)
set(BUILD_QT OFF CACHE BOOL "" FORCE)
set(BUILD_SDL OFF CACHE BOOL "" FORCE)
set(BUILD_LIBRETRO OFF CACHE BOOL "" FORCE)
set(USE_DEBUGGERS OFF CACHE BOOL "" FORCE)
set(USE_GDB_STUB OFF CACHE BOOL "" FORCE)
set(USE_EDITLINE OFF CACHE BOOL "" FORCE)
set(USE_FFMPEG OFF CACHE BOOL "" FORCE)
set(USE_LIBZIP OFF CACHE BOOL "" FORCE)
set(USE_MINIZIP OFF CACHE BOOL "" FORCE)
set(USE_LZMA OFF CACHE BOOL "" FORCE)
set(USE_PNG OFF CACHE BOOL "" FORCE)
set(USE_SQLITE3 OFF CACHE BOOL "" FORCE)
set(USE_ELF OFF CACHE BOOL "" FORCE)
set(USE_LUA OFF CACHE BOOL "" FORCE)
set(USE_DISCORD_RPC OFF CACHE BOOL "" FORCE)
set(ENABLE_SCRIPTING OFF CACHE BOOL "" FORCE)

add_subdirectory(${MGBA_DIR} mgba EXCLUDE_FROM_ALL)

set_target_properties(mgba PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_definitions(mgba PRIVATE _GNU_SOURCE)
target_compile_options(mgba PRIVATE -O3)

add_library(gba SHARED
	gba_bridge.cpp
	gba_gl.cpp
	gba_audio.cpp)

target_compile_features(gba PRIVATE cxx_std_17)
target_compile_options(gba PRIVATE -O3 -fvisibility=hidden)
target_link_options(gba PRIVATE -Wl,--exclude-libs,ALL)

target_include_directories(gba PRIVATE
	${MGBA_DIR}/include
	${CMAKE_CURRENT_BINARY_DIR}/mgba/include)

target_compile_definitions(gba PRIVATE
	SHADER_PATH="shaders/")

target_link_libraries(gba PRIVATE
	mgba
	z
	log
	GLESv3
	OpenSLES)
