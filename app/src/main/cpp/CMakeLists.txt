cmake_minimum_required(VERSION 3.18)
project(hongguo_v5 C)

add_library(hongguo_v5 SHARED v5digest.c)

# 只用 C，不链 STL：APK 里已经有自己的 libc++_shared.so。
set_target_properties(hongguo_v5 PROPERTIES
        C_STANDARD 11
        C_STANDARD_REQUIRED ON)
