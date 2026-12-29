cmake_minimum_required(VERSION 3.22)

project(libass LANGUAGES C)

set(LIBASS_GENERATED_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated")
file(MAKE_DIRECTORY "${LIBASS_GENERATED_DIR}/ass")
configure_file("${CMAKE_CURRENT_SOURCE_DIR}/config.h.in"
  "${LIBASS_GENERATED_DIR}/config.h" COPYONLY)
configure_file("${CMAKE_CURRENT_SOURCE_DIR}/libass/ass.h"
  "${LIBASS_GENERATED_DIR}/ass/ass.h" COPYONLY)
configure_file("${CMAKE_CURRENT_SOURCE_DIR}/libass/ass_types.h"
  "${LIBASS_GENERATED_DIR}/ass/ass_types.h" COPYONLY)

set(LIBASS_SOURCES
  libass/c/c_be_blur.c
  libass/c/c_blend_bitmaps.c
  libass/c/c_blur.c
  libass/c/c_rasterizer.c
  libass/ass.c
  libass/ass_arabic_charmap.c
  libass/ass_bitmap.c
  libass/ass_bitmap_engine.c
  libass/ass_blur.c
  libass/ass_cache.c
  libass/ass_drawing.c
  libass/ass_filesystem.c
  libass/ass_font.c
  libass/ass_fontselect.c
  libass/ass_library.c
  libass/ass_outline.c
  libass/ass_parse.c
  libass/ass_rasterizer.c
  libass/ass_render.c
  libass/ass_render_api.c
  libass/ass_shaper.c
  libass/ass_string.c
  libass/ass_strtod.c
  libass/ass_utils.c)

add_library(ass STATIC ${LIBASS_SOURCES})
target_compile_features(ass PRIVATE c_std_99)
target_include_directories(ass
  PUBLIC "${LIBASS_GENERATED_DIR}" "${CMAKE_CURRENT_SOURCE_DIR}/libass"
  PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}" "${CMAKE_CURRENT_SOURCE_DIR}/libass")
if(TARGET freetype)
  target_link_libraries(ass PUBLIC freetype)
elseif(TARGET freetype-static)
  target_link_libraries(ass PUBLIC freetype-static)
endif()
if(TARGET fribidi)
  target_link_libraries(ass PUBLIC fribidi)
elseif(TARGET fribidi-static)
  target_link_libraries(ass PUBLIC fribidi-static)
endif()
if(TARGET harfbuzz)
  target_link_libraries(ass PUBLIC harfbuzz)
elseif(TARGET harfbuzz-static)
  target_link_libraries(ass PUBLIC harfbuzz-static)
endif()
set_target_properties(ass PROPERTIES POSITION_INDEPENDENT_CODE ON)
