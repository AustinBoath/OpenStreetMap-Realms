cmake_minimum_required(VERSION 3.24)
project(RealmsRenderer LANGUAGES CXX)
# The shared SDK exposes its ABI flags on the core target. Use that target's
# definitions and link the DLL import library without rediscovering build tools.
set(sdk "${VCPKG_INSTALLED_DIR}/${VCPKG_TARGET_TRIPLET}")
include("${sdk}/share/mapnik/mapnikTargets.cmake")
get_target_property(defs mapnik::core INTERFACE_COMPILE_DEFINITIONS)
get_target_property(implib mapnik::mapnik IMPORTED_IMPLIB_RELEASE)
add_executable(realms-mapnik render.cpp)
target_compile_features(realms-mapnik PRIVATE cxx_std_20)
target_compile_options(realms-mapnik PRIVATE /bigobj /utf-8)
target_compile_definitions(realms-mapnik PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN BOOST_ALL_NO_LIB ${defs})
target_include_directories(realms-mapnik PRIVATE "${sdk}/include" "${sdk}/include/mapnik/agg" "${sdk}/include/freetype2" "${sdk}/include/harfbuzz")
target_link_libraries(realms-mapnik PRIVATE "${implib}")
