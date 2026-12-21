LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := ymir_display
LOCAL_SRC_FILES := ymir_display.c
LOCAL_LDLIBS := -landroid
include $(BUILD_SHARED_LIBRARY)
