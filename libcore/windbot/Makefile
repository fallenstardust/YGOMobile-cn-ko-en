# ============================================================
# WindBot 原生库构建脚本（本模块的 “Android.mk” 等价物）
# 产物：mobile/libs/arm64-v8a/libwindbot.so、mobile/libs/x86_64/libwindbot.so
# 卡表由 Java 读库后以快照注入，不再编译/打包 libsqlite3.so。
# 用法：./gradlew :libcore:buildWindbotNative（推荐）或设置 ANDROID_NDK_HOME 后 make -f libcore/windbot/Makefile
# 变量：NDK（默认取 ANDROID_NDK_HOME）、WINDBOT_DIR（默认 ../../../windbot）、OUT_DIR、DOTNET、CLANG
# ============================================================

MK_DIR := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))

# 主机平台（决定 NDK 预编译工具链目录与可执行后缀）
ifeq ($(OS),Windows_NT)
    HOST_TAG := windows-x86_64
    EXE      := .exe
    SEP      := ;
    MKDIR    = if not exist "$(1)" mkdir "$(1)"
else
    UNAME_S := $(shell uname -s)
    ifeq ($(UNAME_S),Darwin)
        HOST_TAG := darwin-x86_64
    else
        HOST_TAG := linux-x86_64
    endif
    EXE   :=
    SEP   := :
    MKDIR = mkdir -p "$(1)"
endif

NDK         ?= $(ANDROID_NDK_HOME)
WINDBOT_DIR ?= $(abspath $(MK_DIR)/../../../windbot)
OUT_DIR     ?= $(abspath $(MK_DIR)/../../mobile/libs)
DOTNET      ?= dotnet

ifeq ($(strip $(NDK)),)
$(error 未找到 Android NDK：请设置环境变量 ANDROID_NDK_HOME 或传入 NDK=<ndk 路径>)
endif

TOOLCHAIN_BIN ?= $(NDK)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin
CLANG         ?= $(TOOLCHAIN_BIN)/clang$(EXE)

# NativeAOT 需要 clang 在 PATH 首位：这里自动注入，手动执行时也无需额外设置
export PATH := $(TOOLCHAIN_BIN)$(SEP)$(PATH)
export DOTNET_CLI_TELEMETRY_OPTOUT := 1

CSPROJ := $(MK_DIR)/WindBot.Android.csproj

AOT_FLAGS    = -c Release -p:PublishAotUsingRuntimePack=true -p:DisableUnsupportedError=true

.PHONY: all windbot windbot-arm64 windbot-x64

all: windbot-arm64 windbot-x64

windbot: windbot-arm64 windbot-x64

# libwindbot.so：.NET NativeAOT 共享库（AssemblyName=libwindbot，产物即 libwindbot.so）
# JNI 导出见 glue/JniExports.cs；windbot 标准库源码只读引用，保持零改动
windbot-arm64:
	"$(DOTNET)" publish "$(CSPROJ)" $(AOT_FLAGS) -r linux-bionic-arm64 -p:WindbotSourceDir="$(WINDBOT_DIR)" -p:AndroidNdkDirectory="$(NDK)" -o "$(OUT_DIR)/arm64-v8a"

windbot-x64:
	"$(DOTNET)" publish "$(CSPROJ)" $(AOT_FLAGS) -r linux-bionic-x64 -p:WindbotSourceDir="$(WINDBOT_DIR)" -p:AndroidNdkDirectory="$(NDK)" -o "$(OUT_DIR)/x86_64"
