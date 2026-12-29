# Included at every project() call of a native build (CMAKE_PROJECT_INCLUDE). The libraries we
# ship must not say in whose home directory they were built: __FILE__ in an assertion does, and
# some of the projects overwrite the flags they are given, so the option is set per directory.
if(NOT "$ENV{HOME}" STREQUAL "")
  add_compile_options("-ffile-prefix-map=$ENV{HOME}=/build")
endif()
# Marian compiles its whole CMake cache into the library, tool paths included; nothing reads it.
if(PROJECT_NAME STREQUAL "marian")
  set(info "${CMAKE_CURRENT_SOURCE_DIR}/src/common/build_info.cpp.in")
  file(READ "${info}" text)
  string(REGEX REPLACE "@PROJECT_CMAKE_CACHE(_ADVANCED)?@\n" "" without "${text}")
  if(NOT without STREQUAL text)
    file(WRITE "${info}" "${without}")
  endif()
endif()
