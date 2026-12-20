# SPDX-License-Identifier: Apache-2.0
# Include from a product after setting DEVICE_CODENAME and the opt-in flag.
# Never use TARGET_PRODUCT or a common board name as a device identity.
ifeq ($(TARGET_ENABLE_RR_PIXEL_COLOR_PRESETS),true)
# The device opt-in alone must be inert in a checkout without Pixel Essentials.
ifneq ($(wildcard vendor/pixel-essentials/product.mk),)
ifeq ($(TARGET_PRODUCT),rr_$(DEVICE_CODENAME))
_rr_pixel_color_devices := \
    sailfish marlin walleye taimen \
    blueline crosshatch sargo bonito \
    flame coral sunfish bramble redfin \
    oriole raven bluejay panther cheetah lynx felix tangorpro \
    shiba husky akita tokay caiman komodo comet tegu \
    frankel blazer mustang rango stallion \
    cubs grizzly kodiak yogi
ifeq ($(words $(DEVICE_CODENAME)),1)
ifneq ($(filter $(_rr_pixel_color_devices),$(DEVICE_CODENAME)),)
PRODUCT_PACKAGE_OVERLAYS += frameworks/base/rr/pixel-colors/overlay
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += frameworks/base/rr/pixel-colors/overlay
endif
endif
_rr_pixel_color_devices :=
endif
endif
endif
# Product makefiles can be evaluated consecutively in the same make process.
TARGET_ENABLE_RR_PIXEL_COLOR_PRESETS :=
