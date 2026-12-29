cmake_minimum_required(VERSION 3.22)

project(fribidi LANGUAGES C)

set(FRIBIDI_VERSION "1.0.13")
set(FRIBIDI_INTERFACE_VERSION "4")
set(PACKAGE "fribidi")
set(PACKAGE_NAME "GNU FriBidi")
set(PACKAGE_BUGREPORT "https://github.com/fribidi/fribidi/issues/new")
set(FRIBIDI_MAJOR_VERSION 1)
set(FRIBIDI_MINOR_VERSION 0)
set(FRIBIDI_MICRO_VERSION 13)

set(FRIBIDI_GENERATED_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated")
file(MAKE_DIRECTORY "${FRIBIDI_GENERATED_DIR}")

set(SIZEOF_INT 4)
set(FRIBIDI_MSVC_BUILD_PLACEHOLDER "#undef FRIBIDI_BUILT_WITH_MSVC")
configure_file(
  "${CMAKE_CURRENT_SOURCE_DIR}/lib/fribidi-config.h.in"
  "${FRIBIDI_GENERATED_DIR}/fribidi-config.h"
  @ONLY)

set(FRIBIDI_CONFIG_H "${FRIBIDI_GENERATED_DIR}/config.h")
file(WRITE "${FRIBIDI_CONFIG_H}"
"#ifndef PICKTV_FRIBIDI_CONFIG_H\n#define PICKTV_FRIBIDI_CONFIG_H 1\n"
"#define HAVE_STDLIB_H 1\n#define HAVE_STRING_H 1\n"
"#define STDC_HEADERS 1\n#define HAVE_MEMORY_H 1\n"
"#define HAVE_STRINGIZE 1\n#endif\n")

set(FRIBIDI_SOURCES
  lib/fribidi.c
  lib/fribidi-arabic.c
  lib/fribidi-bidi.c
  lib/fribidi-bidi-types.c
  lib/fribidi-char-sets.c
  lib/fribidi-char-sets-cap-rtl.c
  lib/fribidi-char-sets-cp1255.c
  lib/fribidi-char-sets-cp1256.c
  lib/fribidi-char-sets-iso8859-6.c
  lib/fribidi-char-sets-iso8859-8.c
  lib/fribidi-char-sets-utf8.c
  lib/fribidi-deprecated.c
  lib/fribidi-joining.c
  lib/fribidi-joining-types.c
  lib/fribidi-mirroring.c
  lib/fribidi-brackets.c
  lib/fribidi-run.c
  lib/fribidi-shape.c)

add_library(fribidi STATIC ${FRIBIDI_SOURCES})
add_library(fribidi-static ALIAS fribidi)
target_compile_features(fribidi PRIVATE c_std_99)
target_compile_definitions(fribidi PRIVATE HAVE_CONFIG_H=1)
target_compile_options(fribidi PRIVATE "-include${FRIBIDI_CONFIG_H}")
target_include_directories(fribidi
  PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/lib"
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${FRIBIDI_GENERATED_DIR}"
  PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/gen.tab"
    )
set_target_properties(fribidi PROPERTIES POSITION_INDEPENDENT_CODE ON)
