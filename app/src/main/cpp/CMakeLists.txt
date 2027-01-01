cmake_minimum_required(VERSION 3.22.1)
project(redfcp)

add_library(engine SHARED engine.cpp)
find_library(log-lib log)
target_link_libraries(engine ${log-lib})
