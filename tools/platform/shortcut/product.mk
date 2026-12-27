# Inherited from vendor/extra/product.mk. Requires JesusAssistant in the same image.
ifeq ($(TARGET_PRODUCT),lineage_sdk_phone_x86_64)
ifeq ($(TARGET_BUILD_VARIANT),userdebug)
PRODUCT_PACKAGES += JesusShortcutOverlay
endif
endif
