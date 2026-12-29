LOCAL_PATH := $(call my-dir)/..
IRRLICHT_PROJECT_PATH := $(LOCAL_PATH)

#include $(CLEAR_VARS)
#LOCAL_MODULE := Irrlicht
#LOCAL_SRC_FILES := $(IRRLICHT_PROJECT_PATH)/../irrlicht/lib/Android/$(TARGET_ARCH_ABI)/libIrrlicht.a
#include $(PREBUILT_STATIC_LIBRARY)

# libYGOMobile.so 仅编译 arm64-v8a；armeabi-v7a / x86 / x86_64 只编译下方 libygoengine.so
ifeq ($(TARGET_ARCH_ABI),arm64-v8a)
include $(CLEAR_VARS)

LOCAL_MODULE := YGOMobile

LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384

LOCAL_CFLAGS := -D_IRR_ANDROID_PLATFORM_ -pipe -fno-rtti -fno-exceptions -fstrict-aliasing -D_ANDROID -fPIC -DLUA_COMPAT_5_2
TARGET_FORMAT_STRING_CFLAGS := 

LOCAL_CPPFLAGS := -std=c++14

ifndef NDEBUG
LOCAL_CFLAGS += -g -D_DEBUG 
else
LOCAL_CFLAGS += -fexpensive-optimizations -O3 
endif

ifeq ($(TARGET_ARCH_ABI),x86)
LOCAL_CFLAGS += -fno-stack-protector
endif

ifeq ($(TARGET_ARCH_ABI), armeabi-v7a)
LOCAL_CFLAGS += -mno-unaligned-access
endif
 
LOCAL_C_INCLUDES += $(LOCAL_PATH)
LOCAL_C_INCLUDES := $(LOCAL_PATH)/../irrlicht/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../irrlicht/source/Irrlicht
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../irrlicht/source/Irrlicht/Android
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/freetype/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/sqlite3
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/libevent/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/libsndfile/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/mpg123/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/openal/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/liblzma/api

LOCAL_SRC_FILES := $(LOCAL_PATH)/android/android_tools.cpp \
				$(LOCAL_PATH)/android/xstring.cpp \
				$(LOCAL_PATH)/android/TouchEventTransferAndroid.cpp \
				$(LOCAL_PATH)/android/CAndroidGUIEditBox.cpp \
				$(LOCAL_PATH)/android/CAndroidGUIComboBox.cpp \
				$(LOCAL_PATH)/android/CAndroidGUISkin.cpp \
				$(LOCAL_PATH)/android/CustomShaderConstantSetCallBack.cpp \
				$(LOCAL_PATH)/android/YGOGameOptions.cpp \
				$(LOCAL_PATH)/../Classes/gframe/CGUIEditBox.cpp \
				$(LOCAL_PATH)/../Classes/gframe/CGUIButton.cpp \
				$(LOCAL_PATH)/../Classes/gframe/CGUIComboBox.cpp \
				$(LOCAL_PATH)/../Classes/gframe/CGUITTFont.cpp \
				$(LOCAL_PATH)/../Classes/gframe/card_codes.cpp \
				$(LOCAL_PATH)/../Classes/gframe/client_card.cpp \
				$(LOCAL_PATH)/../Classes/gframe/client_field.cpp \
				$(LOCAL_PATH)/../Classes/gframe/data_manager.cpp \
				$(LOCAL_PATH)/../Classes/gframe/deck_con.cpp \
				$(LOCAL_PATH)/../Classes/gframe/deck_manager.cpp \
				$(LOCAL_PATH)/../Classes/gframe/drawing.cpp \
				$(LOCAL_PATH)/../Classes/gframe/duelclient.cpp \
				$(LOCAL_PATH)/../Classes/gframe/event_handler.cpp \
				$(LOCAL_PATH)/../Classes/gframe/file_system.cpp \
				$(LOCAL_PATH)/../Classes/gframe/game.cpp \
				$(LOCAL_PATH)/../Classes/gframe/gframe.cpp \
				$(LOCAL_PATH)/../Classes/gframe/image_manager.cpp \
				$(LOCAL_PATH)/../Classes/gframe/image_utility.cpp \
				$(LOCAL_PATH)/../Classes/gframe/materials.cpp \
				$(LOCAL_PATH)/../Classes/gframe/menu_handler.cpp \
				$(LOCAL_PATH)/../Classes/gframe/netserver.cpp \
				$(LOCAL_PATH)/../Classes/gframe/replay_mode.cpp \
				$(LOCAL_PATH)/../Classes/gframe/replay.cpp \
				$(LOCAL_PATH)/../Classes/gframe/single_duel.cpp \
				$(LOCAL_PATH)/../Classes/gframe/single_mode.cpp \
				$(LOCAL_PATH)/../Classes/gframe/sound_manager.cpp \
				$(LOCAL_PATH)/../Classes/gframe/sound_openal.cpp \
				$(LOCAL_PATH)/../Classes/gframe/tag_duel.cpp \
				$(LOCAL_PATH)/../Classes/gframe/utils.cpp \
				$(LOCAL_PATH)/jni/cn_garymb_ygomobile_core_IrrlichtBridge.cpp

LOCAL_LDLIBS := -lEGL -llog -lGLESv1_CM -lGLESv2 -landroid -lOpenSLES

LOCAL_STATIC_LIBRARIES := Irrlicht
LOCAL_STATIC_LIBRARIES += android_native_app_glue
LOCAL_STATIC_LIBRARIES += libssl_static
LOCAL_STATIC_LIBRARIES += libcrypto_static
LOCAL_STATIC_LIBRARIES += libevent2
LOCAL_STATIC_LIBRARIES += libocgcore_static
LOCAL_STATIC_LIBRARIES += liblua5.4
LOCAL_STATIC_LIBRARIES += libsndfile
LOCAL_STATIC_LIBRARIES += libmpg123
LOCAL_STATIC_LIBRARIES += openal
LOCAL_STATIC_LIBRARIES += clzma
LOCAL_STATIC_LIBRARIES += liblzma_xz
LOCAL_STATIC_LIBRARIES += cspmemvfs
LOCAL_STATIC_LIBRARIES += sqlite3
LOCAL_STATIC_LIBRARIES += libft2

include $(BUILD_SHARED_LIBRARY)
endif

$(call import-add-path,$(LOCAL_PATH)/../Classes)
$(call import-add-path,$(LOCAL_PATH)/../irrlicht/source)
$(call import-add-path,$(LOCAL_PATH)/android)
$(call import-module,Irrlicht/Android/jni)
$(call import-module,openssl)
$(call import-module,libevent)
$(call import-module,sqlite3)
$(call import-module,ocgcore)
$(call import-module,lua)
$(call import-module,libsndfile)
$(call import-module,mpg123)
$(call import-module,openal)
$(call import-module,freetype)
$(call import-module,gframe/lzma)
$(call import-module,liblzma)
$(call import-module,gframe/spmemvfs)

$(call import-module,android/native_app_glue)

# ==========================================================================
# 薄 JNI 决斗引擎 libygoengine.so —— 与 libYGOMobile.so 共用同一次 ndk-build 产出。
# 仅链接 ocgcore + lua（卡表由 Java 快照注入，不再内嵌 sqlite3），不引入 irrlicht/渲染/音频/网络栈；
# 录像 LZMA 压缩在 Java 侧（org.tukaani）完成，故本 .so 无需 lzma/spmemvfs。
# 供局域网主机 / 残局 / 人机 复用，源码位于 jni/。
# ==========================================================================
include $(CLEAR_VARS)
# 注意：不能再用 $(call my-dir)，因为前面多次 import-module 后 my-dir 已指向 NDK core 目录；
# 复用文件顶部保存的工程根路径 IRRLICHT_PROJECT_PATH（= libcore）。
LOCAL_PATH := $(IRRLICHT_PROJECT_PATH)

LOCAL_MODULE := ygoengine

LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384

# 与 ocgcore 保持一致的 C++ 标准与 RTTI（interpreter 依赖 std::type_info）
LOCAL_CFLAGS := -D_IRR_ANDROID_PLATFORM_ -pipe -fexceptions -fPIC -DLUA_COMPAT_5_2
LOCAL_CPPFLAGS := -frtti -std=gnu++14

ifndef NDEBUG
LOCAL_CFLAGS += -g -D_DEBUG
else
LOCAL_CFLAGS += -O3
endif

ifeq ($(TARGET_ARCH_ABI),x86)
LOCAL_CFLAGS += -fno-stack-protector
endif

ifeq ($(TARGET_ARCH_ABI),armeabi-v7a)
LOCAL_CFLAGS += -mno-unaligned-access
endif

LOCAL_C_INCLUDES += $(LOCAL_PATH)/../Classes/ocgcore

# LOCAL_PATH 上方已重置为工程根 libcore（= $(call my-dir)/..），源文件实际在 jni/ 子目录，
# 故须带 jni/ 前缀，否则会在 libcore/ 下找不到 ygo_engine_jni.cpp。
LOCAL_SRC_FILES := jni/ygo_engine_jni.cpp

# -lz：scripts.zip 直读索引需要 zlib 的 raw inflate（deflate 条目）；
# -landroid：经 AAssetManager 直读 APK assets 内的 data/scripts.zip（AAsset 随机读 API）
LOCAL_LDLIBS := -llog -lz -landroid

LOCAL_STATIC_LIBRARIES := libocgcore_static liblua5.4

include $(BUILD_SHARED_LIBRARY)


