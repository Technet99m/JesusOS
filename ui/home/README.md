# Agents on the first home screen

A resource overlay for Launcher3 that puts `org.jesusos.assistant/.T3Activity` on the first page,
above the dock. It is the Agents app; the component keeps its earlier name so pinned icons survive an
upgrade. It works with or without the JesusOS theme.

Copy `overlay/` to `vendor/extra/overlay-home/`, then add this to `vendor/extra/product.mk` inside
its `lineage_sdk_phone_x86_64` and `userdebug` conditions:

```make
PRODUCT_PACKAGE_OVERLAYS += vendor/extra/overlay-home
```

- The activity must be exported, with `MAIN` and `LAUNCHER`, and be part of the image. The launcher
  skips the entry if the app is missing.
- The layout is read once, when the launcher first creates its database. Test with wiped data.
- It covers the 4 by 5 grid on the 360 dp test phone and the 5 by 5 grid on larger phones.
- The stock entries for Google apps are left out. JesusOS does not ship them, and their folder title
  is a launcher string that a generated overlay package cannot be relied on to find.
