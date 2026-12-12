# ============================================================
# WindBot 原生库构建脚本（本模块的 “Android.mk” 等价物）
#
# 产物（直接生成到 mobile/libs，APK 打包无需任何 Gradle 改动）：
#   mobile/libs/arm64-v8a/libsqlite3.so     mobile/libs/x86_64/libsqlite3.so
#   mobile/libs/arm64-v8a/libwindbot.so     mobile/libs/x86_64/libwindbot.so
#
# 说明：
#   - libsqlite3.so 等价于 Android.mk 的 BUILD_SHARED_LIBRARY；
#   - libwindbot.so 由 C# 源码经 .NET NativeAOT 交叉编译，ndk-build 无法编译 C#，
#     因此两者统一用 GNU make 描述命令，由开发者/CI 直接调用：
#       ./gradlew :libcore:buildWindbotNative      # 推荐：windbot 目录取 local.properties 的 windbot.dir
#       make -f libcore/windbot/Makefile            # 全部
#       make -f libcore/windbot/Makefile sqlite      # 仅 libsqlite3.so
#       make -f libcore/windbot/Makefile windbot     # 仅 libwindbot.so
#
# Windows（使用 NDK 自带的 make）：
#   $env:ANDROID_NDK_HOME = "F:\Android\Sdk\ndk\29.0.14206865"
#   & "$env:ANDROID_NDK_HOME\prebuilt\windows-x86_64\bin\make.exe" -f libcore/windbot/Makefile
#
# Linux / macOS：
#   ANDROID_NDK_HOME=/path/to/ndk make -f libcore/windbot/Makefile
#
# 变量（一般无需指定，均已自动推导或从环境变量读取）：
#   NDK          Android NDK 根目录（默认取 ANDROID_NDK_HOME）
#   WINDBOT_DIR  windbot 标准库源码目录（默认 ../../../windbot；CI 用 windbot 克隆目录传入，
#                Gradle 任务 buildWindbotNative 从 local.properties 的 windbot.dir 读取）
#   OUT_DIR      产物目录（默认 ../../mobile/libs）
#   SQLITE_SRC   sqlite3.c 路径（默认 ../../Classes/sqlite3/sqlite3.c）
#   DOTNET       dotnet 可执行文件（默认 dotnet）
#   CLANG        NDK clang 完整路径（默认由 NDK + 主机平台推导）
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
SQLITE_SRC  ?= $(abspath $(MK_DIR)/../../Classes/sqlite3/sqlite3.c)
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

SQLITE_FLAGS = -O2 -fPIC -shared -Wl,-soname,libsqlite3.so -Wl,-z,max-page-size=16384
AOT_FLAGS    = -c Release -p:PublishAotUsingRuntimePack=true -p:DisableUnsupportedError=true

.PHONY: all sqlite sqlite-arm64 sqlite-x64 windbot windbot-arm64 windbot-x64

all: sqlite-arm64 sqlite-x64 windbot-arm64 windbot-x64

sqlite: sqlite-arm64 sqlite-x64

windbot: windbot-arm64 windbot-x64

# 随包 SQLite（windbot 通过 P/Invoke("sqlite3") 读取 cards.cdb）
sqlite-arm64:
	@$(call MKDIR,$(OUT_DIR)/arm64-v8a)
	"$(CLANG)" --target=aarch64-linux-android24 $(SQLITE_FLAGS) -o "$(OUT_DIR)/arm64-v8a/libsqlite3.so" "$(SQLITE_SRC)"

sqlite-x64:
	@$(call MKDIR,$(OUT_DIR)/x86_64)
	"$(CLANG)" --target=x86_64-linux-android24 $(SQLITE_FLAGS) -o "$(OUT_DIR)/x86_64/libsqlite3.so" "$(SQLITE_SRC)"

# libwindbot.so：.NET NativeAOT 共享库（AssemblyName=libwindbot，产物即 libwindbot.so）
# JNI 导出见 glue/JniExports.cs；windbot 标准库源码只读引用，保持零改动
windbot-arm64:
	"$(DOTNET)" publish "$(CSPROJ)" $(AOT_FLAGS) -r linux-bionic-arm64 -p:WindbotSourceDir="$(WINDBOT_DIR)" -p:AndroidNdkDirectory="$(NDK)" -o "$(OUT_DIR)/arm64-v8a"

windbot-x64:
	"$(DOTNET)" publish "$(CSPROJ)" $(AOT_FLAGS) -r linux-bionic-x64 -p:WindbotSourceDir="$(WINDBOT_DIR)" -p:AndroidNdkDirectory="$(NDK)" -o "$(OUT_DIR)/x86_64"
