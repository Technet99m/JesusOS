# SPDX-FileCopyrightText: The JesusOS Project
# SPDX-License-Identifier: Apache-2.0
#
# JesusOS look and feel. Installed as vendor/jesus by ui/apply.sh and inherited
# before the LineageOS overlays, so the first matching value here wins.

PRODUCT_PACKAGE_OVERLAYS += vendor/jesus/overlay

PRODUCT_PACKAGES += \
    JesusFetch \
    JetBrainsMono.ttf

TARGET_BOOTANIMATION := vendor/jesus/bootanimation.zip
