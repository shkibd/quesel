add_library(btapi SHARED bergamot_c.cpp bergamot_translate.cpp bergamot_jni.cpp)
target_include_directories(btapi PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
# Quesel's shared JNI text/exception helpers (tools/jni).
target_include_directories(btapi PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../jni)
target_link_libraries(btapi PRIVATE bergamot-translator)
if(ANDROID)
  # jni.h is in the NDK sysroot.
else()
  find_package(JNI REQUIRED)
  target_include_directories(btapi PRIVATE ${JNI_INCLUDE_DIRS})
endif()
set_target_properties(btapi PROPERTIES
  OUTPUT_NAME bergamot
  CXX_VISIBILITY_PRESET hidden
  POSITION_INDEPENDENT_CODE ON)

if(ANDROID)
  target_link_options(btapi PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
elseif(NOT APPLE)
  target_link_options(btapi PRIVATE -Wl,--gc-sections)
endif()

if(NOT APPLE)
  target_link_options(btapi PRIVATE
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/bt.map)
endif()

add_executable(bt-cli bt_cli.cpp)
target_link_libraries(bt-cli PRIVATE btapi)
set_target_properties(bt-cli PROPERTIES
  BUILD_RPATH "$ORIGIN"
  INSTALL_RPATH "$ORIGIN")
