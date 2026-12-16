LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := studio_astc
LOCAL_SRC_FILES := astc_jni.cpp astc/astc.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/astc
# Zip alignment alone does not fix a PT_LOAD built for 4 KiB devices.
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
LOCAL_LDLIBS := -lm
include $(BUILD_SHARED_LIBRARY)
