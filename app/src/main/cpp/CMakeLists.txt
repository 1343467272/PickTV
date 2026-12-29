cmake_minimum_required(VERSION 3.22.1)
project(picktv_ass)

option(PICKTV_ENABLE_LIBASS "Enable the pinned libass backend" ON)

set(PICKTV_SUPPORTED_ABIS arm64-v8a armeabi-v7a)
set(PICKTV_NATIVE_DEPS_READY FALSE)
if(ANDROID AND CMAKE_ANDROID_ARCH_ABI)
    list(FIND PICKTV_SUPPORTED_ABIS "${CMAKE_ANDROID_ARCH_ABI}" PICKTV_ABI_INDEX)
    if(PICKTV_ABI_INDEX GREATER -1)
        set(PICKTV_NATIVE_DEPS_READY TRUE)
    else()
        message(STATUS "libass backend disabled for unsupported ABI: ${CMAKE_ANDROID_ARCH_ABI}")
    endif()
elseif(PICKTV_ENABLE_LIBASS)
    message(STATUS "libass backend disabled outside Android cross compilation")
endif()

add_library(picktv_ass SHARED picktv_ass_jni.cpp)
target_compile_features(picktv_ass PRIVATE cxx_std_17)

# Native libass sources are consumed only from the pinned repository checkout
# (or an explicitly supplied equivalent path). Keep local/debug builds usable
# when that checkout is absent; the JNI bridge still enforces the same
# lifecycle and size limits and safely falls back.
set(PICKTV_LIBASS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libass" CACHE PATH "Pinned libass source directory")
set(PICKTV_FREETYPE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/freetype" CACHE PATH "Pinned freetype source directory")
set(PICKTV_FRIBIDI_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/fribidi" CACHE PATH "Pinned fribidi source directory")
set(PICKTV_HARFBUZZ_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/harfbuzz" CACHE PATH "Pinned HarfBuzz source directory")
set(PICKTV_NATIVE_VERSION_OK FALSE)
if(EXISTS "${PICKTV_LIBASS_DIR}/RELEASEVERSION")
  file(READ "${PICKTV_LIBASS_DIR}/RELEASEVERSION" PICKTV_LIBASS_VERSION)
  string(STRIP "${PICKTV_LIBASS_VERSION}" PICKTV_LIBASS_VERSION)
  if(PICKTV_LIBASS_VERSION STREQUAL "0.17.5")
    set(PICKTV_NATIVE_VERSION_OK TRUE)
  endif()
endif()
set(PICKTV_FREETYPE_VERSION_OK FALSE)
if(EXISTS "${PICKTV_FREETYPE_DIR}/include/freetype/freetype.h")
  file(READ "${PICKTV_FREETYPE_DIR}/include/freetype/freetype.h" PICKTV_FREETYPE_HEADER)
  if(PICKTV_FREETYPE_HEADER MATCHES "#define[ \t]+FREETYPE_MAJOR[ \t]+2" AND
     PICKTV_FREETYPE_HEADER MATCHES "#define[ \t]+FREETYPE_MINOR[ \t]+13" AND
     PICKTV_FREETYPE_HEADER MATCHES "#define[ \t]+FREETYPE_PATCH[ \t]+3")
    set(PICKTV_FREETYPE_VERSION_OK TRUE)
  endif()
endif()
set(PICKTV_FRIBIDI_VERSION_OK FALSE)
if(EXISTS "${PICKTV_FRIBIDI_DIR}/configure.ac")
  file(READ "${PICKTV_FRIBIDI_DIR}/configure.ac" PICKTV_FRIBIDI_CONFIGURE)
  if(PICKTV_FRIBIDI_CONFIGURE MATCHES "m4_define\\(fribidi_major_version, 1\\)" AND
     PICKTV_FRIBIDI_CONFIGURE MATCHES "m4_define\\(fribidi_minor_version, 0\\)" AND
     PICKTV_FRIBIDI_CONFIGURE MATCHES "m4_define\\(fribidi_micro_version, 13\\)")
    set(PICKTV_FRIBIDI_VERSION_OK TRUE)
  endif()
endif()
set(PICKTV_NATIVE_HASH_OK TRUE)
set(PICKTV_HASH_FILES
    "${PICKTV_LIBASS_DIR}/RELEASEVERSION"
    "${PICKTV_FREETYPE_DIR}/CMakeLists.txt"
    "${PICKTV_FRIBIDI_DIR}/configure.ac"
    "${PICKTV_HARFBUZZ_DIR}/CMakeLists.txt")
# SHA-256 of the pinned build files and of the complete dependency trees.
# They pin the vendored snapshot in third_party/, so they have to be
# refreshed in the same change that updates that snapshot; a stale pin
# silently drops the native renderer and falls back to Media3.
set(PICKTV_HASH_VALUES
    "C023A1FCB3128CEEC3C14EA262C66AABD075B94B2424A5C14BEF8BC90C69E8F3"
    "8F810E2558C7A29FD44053FAC9F87785DAD775619CC57B6C4B983EA9C25C6C37"
    "7B748E75E8D2830230E060F675D6198750C017DE70E14EFBCFADFF10C2CBF252"
    "9DAD7D6A955F868CF885C82D877E9466FED55894659FB1229FB85A40C1AEA91B")
list(LENGTH PICKTV_HASH_FILES PICKTV_HASH_COUNT)
math(EXPR PICKTV_HASH_LAST "${PICKTV_HASH_COUNT} - 1")
foreach(PICKTV_HASH_INDEX RANGE ${PICKTV_HASH_LAST})
  list(GET PICKTV_HASH_FILES ${PICKTV_HASH_INDEX} PICKTV_HASH_FILE)
  list(GET PICKTV_HASH_VALUES ${PICKTV_HASH_INDEX} PICKTV_HASH_EXPECTED)
  if(NOT EXISTS "${PICKTV_HASH_FILE}")
    set(PICKTV_NATIVE_HASH_OK FALSE)
  else()
    file(SHA256 "${PICKTV_HASH_FILE}" PICKTV_HASH_ACTUAL)
    string(TOUPPER "${PICKTV_HASH_ACTUAL}" PICKTV_HASH_ACTUAL_NORMALIZED)
    string(TOUPPER "${PICKTV_HASH_EXPECTED}" PICKTV_HASH_EXPECTED_NORMALIZED)
    if(NOT PICKTV_HASH_ACTUAL_NORMALIZED STREQUAL PICKTV_HASH_EXPECTED_NORMALIZED)
      set(PICKTV_NATIVE_HASH_OK FALSE)
      message(STATUS "Native source hash mismatch: ${PICKTV_HASH_FILE}")
    endif()
  endif()
endforeach()

function(picktv_tree_sha256 ROOT OUTPUT)
  file(GLOB_RECURSE PICKTV_TREE_FILES RELATIVE "${ROOT}" "${ROOT}/*")
  list(SORT PICKTV_TREE_FILES)
  set(PICKTV_TREE_MANIFEST "")
  foreach(PICKTV_TREE_FILE IN LISTS PICKTV_TREE_FILES)
    if(NOT IS_DIRECTORY "${ROOT}/${PICKTV_TREE_FILE}")
      file(SHA256 "${ROOT}/${PICKTV_TREE_FILE}" PICKTV_TREE_FILE_HASH)
      string(TOLOWER "${PICKTV_TREE_FILE_HASH}" PICKTV_TREE_FILE_HASH)
      string(APPEND PICKTV_TREE_MANIFEST
          "${PICKTV_TREE_FILE}:${PICKTV_TREE_FILE_HASH}\n")
    endif()
  endforeach()
  string(SHA256 PICKTV_TREE_HASH "${PICKTV_TREE_MANIFEST}")
  set(${OUTPUT} "${PICKTV_TREE_HASH}" PARENT_SCOPE)
endfunction()

if(PICKTV_ENABLE_LIBASS AND PICKTV_NATIVE_HASH_OK)
  set(PICKTV_TREE_DIRS
      "${PICKTV_LIBASS_DIR}"
      "${PICKTV_FREETYPE_DIR}"
      "${PICKTV_FRIBIDI_DIR}"
      "${PICKTV_HARFBUZZ_DIR}")
  # Refreshed after the vendored freetype/fribidi/harfbuzz trees were stripped of their
  # test/documentation data; libass was untouched and keeps its original pin.
  set(PICKTV_TREE_HASHES
      "a2422e479045e462b0a9ae64a147ef8afee3feb1a1515b46f4101f096966a6ad"
      "8275f5f3931a06a808105fcd69288c565ac29e680300411b4f7b8b7a262bb264"
      "1e0380548816526338b95a5b1408e8196e8075f4a72dbb75f3d4d6c336c6e4c3"
      "a7520af9b4fc7c3d7cbcfc1d3d2c766035cc66b8ad4fac9b99aab4260f640d64")
  foreach(PICKTV_TREE_INDEX RANGE 0 3)
    list(GET PICKTV_TREE_DIRS ${PICKTV_TREE_INDEX} PICKTV_TREE_DIR)
    list(GET PICKTV_TREE_HASHES ${PICKTV_TREE_INDEX} PICKTV_TREE_EXPECTED)
    if(NOT EXISTS "${PICKTV_TREE_DIR}")
      set(PICKTV_NATIVE_HASH_OK FALSE)
    else()
      picktv_tree_sha256("${PICKTV_TREE_DIR}" PICKTV_TREE_ACTUAL)
      if(NOT PICKTV_TREE_ACTUAL STREQUAL PICKTV_TREE_EXPECTED)
        set(PICKTV_NATIVE_HASH_OK FALSE)
        message(STATUS "Native source tree hash mismatch: ${PICKTV_TREE_DIR}")
      endif()
    endif()
  endforeach()
endif()

set(PICKTV_NATIVE_CMAKE_TARGETS_READY FALSE)
if(PICKTV_ENABLE_LIBASS AND PICKTV_NATIVE_DEPS_READY
   AND PICKTV_NATIVE_VERSION_OK
   AND PICKTV_FREETYPE_VERSION_OK
   AND PICKTV_FRIBIDI_VERSION_OK
   AND PICKTV_NATIVE_HASH_OK
   AND EXISTS "${PICKTV_LIBASS_DIR}/CMakeLists.txt"
   AND EXISTS "${PICKTV_FREETYPE_DIR}/CMakeLists.txt"
   AND EXISTS "${PICKTV_FRIBIDI_DIR}/CMakeLists.txt"
   AND EXISTS "${PICKTV_HARFBUZZ_DIR}/CMakeLists.txt"
   AND (EXISTS "${PICKTV_LIBASS_DIR}/include/ass/ass.h" OR EXISTS "${PICKTV_LIBASS_DIR}/libass/ass.h"))
  # Add only repository-provided dependencies. No find_package/download path
  # is allowed here: an incomplete checkout must remain a JNI fallback build.
  set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
  if(EXISTS "${PICKTV_FREETYPE_DIR}/CMakeLists.txt" AND NOT TARGET freetype)
    add_subdirectory("${PICKTV_FREETYPE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/freetype")
  endif()
  if(EXISTS "${PICKTV_FRIBIDI_DIR}/CMakeLists.txt" AND NOT TARGET fribidi)
    add_subdirectory("${PICKTV_FRIBIDI_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/fribidi")
  endif()
  # Shaping must come from the same repository checkout.  In particular, do
  # not accept an imported/host HarfBuzz target which would make a release
  # build depend on the developer machine.
  set(HB_BUILD_TESTS OFF CACHE BOOL "" FORCE)
  set(HB_BUILD_UTILS OFF CACHE BOOL "" FORCE)
  set(HB_BUILD_SUBSET OFF CACHE BOOL "" FORCE)
  if(EXISTS "${PICKTV_HARFBUZZ_DIR}/CMakeLists.txt" AND NOT TARGET harfbuzz AND NOT TARGET harfbuzz-static)
    add_subdirectory("${PICKTV_HARFBUZZ_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/harfbuzz")
  endif()
  add_subdirectory("${PICKTV_LIBASS_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/libass")
  # libass also requires HarfBuzz for shaping. Do not use a host-installed
  # library: a release checkout must provide a repository-local target.
  # Do not enable the native path unless every dependency produced a real
  # local target.  This keeps a partial checkout on the JNI fallback path.
  if(TARGET ass AND (TARGET freetype OR TARGET freetype-static)
     AND (TARGET fribidi OR TARGET fribidi-static)
     AND (TARGET harfbuzz OR TARGET harfbuzz-static))
    set(PICKTV_NATIVE_CMAKE_TARGETS_READY TRUE)
    set(PICKTV_LIBASS_GENERATED_DIR
        "${CMAKE_CURRENT_BINARY_DIR}/generated")
    file(MAKE_DIRECTORY "${PICKTV_LIBASS_GENERATED_DIR}")
    configure_file(
      "${CMAKE_CURRENT_SOURCE_DIR}/picktv_libass_config.h.in"
      "${PICKTV_LIBASS_GENERATED_DIR}/picktv_libass_config.h"
      @ONLY)
    target_link_libraries(picktv_ass PRIVATE ass)
    if(TARGET freetype)
      target_link_libraries(picktv_ass PRIVATE freetype)
    elseif(TARGET freetype-static)
      target_link_libraries(picktv_ass PRIVATE freetype-static)
    endif()
    if(TARGET fribidi)
      target_link_libraries(picktv_ass PRIVATE fribidi)
    elseif(TARGET fribidi-static)
      target_link_libraries(picktv_ass PRIVATE fribidi-static)
    endif()
    target_include_directories(picktv_ass PRIVATE
      "${PICKTV_LIBASS_DIR}"
      "${PICKTV_LIBASS_GENERATED_DIR}")
    target_compile_definitions(picktv_ass PRIVATE PICKTV_HAS_LIBASS=1)
  else()
    message(STATUS "Pinned subtitle dependencies have incomplete CMake targets (including HarfBuzz); using JNI fallback")
  endif()
else()
  message(STATUS "libass backend disabled or incomplete; building safe JNI fallback")
endif()

if(PICKTV_NATIVE_CMAKE_TARGETS_READY)
  message(STATUS "Pinned libass CMake targets complete; native ASS renderer enabled")
  target_compile_definitions(picktv_ass PRIVATE PICKTV_LIBASS_CMAKE_TARGETS_READY=1)
else()
  # Keep this definition explicit for build diagnostics and make the fallback
  # state observable without relying on an external package or download.
  target_compile_definitions(picktv_ass PRIVATE PICKTV_LIBASS_CMAKE_TARGETS_READY=0)
endif()

set_target_properties(picktv_ass PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
