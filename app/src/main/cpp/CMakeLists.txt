cmake_minimum_required(VERSION 3.22.1)
project(panorama_stitcher)

add_library(panorama_stitcher SHARED PanoramaNative.cpp)

set(OPENCV_HEADERS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/include")
set(OPENCV_LIB_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
set(OPENCV_STATIC_LIB_DIR "${CMAKE_CURRENT_SOURCE_DIR}/staticlibs/${ANDROID_ABI}")

add_library(opencv_java4 SHARED IMPORTED)
set_target_properties(opencv_java4 PROPERTIES
    IMPORTED_LOCATION "${OPENCV_LIB_DIR}/libopencv_java4.so"
)

function(import_static_lib target_name file_name)
    add_library(${target_name} STATIC IMPORTED)
    set_target_properties(${target_name} PROPERTIES
        IMPORTED_LOCATION "${OPENCV_STATIC_LIB_DIR}/${file_name}"
    )
endfunction()

import_static_lib(opencv_stitching_static "libopencv_stitching.a")
import_static_lib(opencv_core_static "libopencv_core.a")
import_static_lib(opencv_imgproc_static "libopencv_imgproc.a")
import_static_lib(opencv_features2d_static "libopencv_features2d.a")
import_static_lib(opencv_flann_static "libopencv_flann.a")
import_static_lib(opencv_calib3d_static "libopencv_calib3d.a")
import_static_lib(opencv_imgcodecs_static "libopencv_imgcodecs.a")
import_static_lib(opencv_ml_static "libopencv_ml.a")
import_static_lib(opencv_photo_static "libopencv_photo.a")
import_static_lib(opencv_video_static "libopencv_video.a")
import_static_lib(opencv_objdetect_static "libopencv_objdetect.a")
import_static_lib(opencv_highgui_static "libopencv_highgui.a")

find_library(log-lib log)
find_library(android-lib android)

target_include_directories(
    panorama_stitcher
    PRIVATE
    "${OPENCV_HEADERS_DIR}"
)

target_link_libraries(
    panorama_stitcher
    opencv_java4
    opencv_stitching_static
    opencv_core_static
    opencv_imgproc_static
    opencv_features2d_static
    opencv_flann_static
    opencv_calib3d_static
    opencv_imgcodecs_static
    opencv_ml_static
    opencv_photo_static
    opencv_video_static
    opencv_objdetect_static
    opencv_highgui_static
    ${log-lib}
    ${android-lib}
)

