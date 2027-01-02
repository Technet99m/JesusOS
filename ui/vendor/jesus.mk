# SPDX-FileCopyrightText: The JesusOS Project
# SPDX-License-Identifier: Apache-2.0
#
# JesusOS look and feel. Installed as vendor/jesus by ui/apply.sh and inherited
# before the upstream overlays, so the first matching value here wins.

PRODUCT_PACKAGE_OVERLAYS += vendor/jesus/overlay

PRODUCT_PACKAGES += \
    JesusFetch \
    JesusPermissionControllerOverlay \
    JetBrainsMono.ttf

# Lets the monitor widget read /proc/stat
PRODUCT_PRIVATE_SEPOLICY_DIRS += vendor/jesus/sepolicy

TARGET_BOOTANIMATION := vendor/jesus/bootanimation.zip

# Compile into the target APKs, including the platform resource package.
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += vendor/jesus/branding
PRODUCT_PACKAGE_OVERLAYS += vendor/jesus/branding
