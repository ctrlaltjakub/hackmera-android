LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := hackmera
LOCAL_C_INCLUDES := $(LOCAL_PATH)/monocypher/src $(LOCAL_PATH)/monocypher/src/optional
LOCAL_SRC_FILES := verify.c monocypher/src/monocypher.c monocypher/src/optional/monocypher-ed25519.c preview.c imaging/film.c imaging/grade.c imaging/raw.c
LOCAL_CFLAGS := -DHM_PREVIEW -O3 -std=c11 -Wall -Wextra -Werror -fvisibility=hidden -ffunction-sections -fdata-sections
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384,--gc-sections
LOCAL_LDLIBS := -ljnigraphics
include $(BUILD_SHARED_LIBRARY)
