cmake_minimum_required(VERSION 3.22.1)
project(lab_blend LANGUAGES CXX)
add_library(lab_blend SHARED blend.cpp)
target_compile_features(lab_blend PRIVATE cxx_std_17)
# Match Kotlin float operations: no contraction or fast-math reassociation.
target_compile_options(lab_blend PRIVATE -O3 -ffp-contract=off -fno-fast-math)
