# WireGuard support on Android 17

**Prefer the kernel backend.** Both x86_64 kernels inspected on 2026-12-26 include WireGuard. The integration work is in Android’s VPN lifecycle, route selection, DNS and traffic isolation. These findings describe build inputs and source code. A successful kernel probe still needs separate tests through the system service from ordinary apps.

## Kernel evidence

| Target                        | Evidence                                                                                                                                                                                                             | Result                                                                                                                          |
| ----------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| LineageOS 24.0 phone emulator | [Goldfish selection][goldfish] and [x86_64 prebuilt][kernel], `6.12.58-android16-6-gccafb60de224-ab14828483`                                                                                                         | Built in. No separate WireGuard module among 97 GKI and 45 Goldfish modules.                                                    |
| Stock SDK control             | [Android SDK repository][sdk], `x86_64-37.0_r06.zip`, default image, `6.12.81-android16-6-g4f69fc7b210c-ab16167562`                                                                                                  | Built in. No separate WireGuard module among 97 system and 44 vendor modules.                                                   |
| OnePlus 8 Pro                 | The [device board][board] includes [SM8250 settings][common]. The [4.19.325 kernel][version] includes a [WireGuard backport][backport]. [Kona defconfig][kona] enables it and [oplus.config][oplus] has no override. | Source evidence only. Verify the final merged config and running kernel before relying on it. No handset sync or hardware test. |

Both emulator images have `CONFIG_WIREGUARD=y`, `CONFIG_TUN=y`, `CONFIG_IP_MULTIPLE_TABLES=y` and `CONFIG_IPV6_MULTIPLE_TABLES=y`. To reproduce, inspect the embedded kernel config in `kernel-6.12` and `kernel-ranchu` with Linux `extract-ikconfig` and LZ4 support. Compare with `/proc/config.gz` on each booted guest. The host kernel and `lsmod` alone cannot establish guest support.

| Kernel file     | SHA-256                                                            |
| --------------- | ------------------------------------------------------------------ |
| `kernel-6.12`   | `4b8a752539c967c3959af6768c1e118a0e41b36b53dcf03a122a011725c14896` |
| `kernel-ranchu` | `b044f78db74915d62f87d70824538e6061c923883c808af88b905af41cee12be` |

## One Android VPN owner, independent tunnels

[Android’s VPN service][vpn] permits one active connection per profile. [VpnManagerService][manager] indexes its VPN controllers by user. [Vpn.establish][establish] retires the old interface on replacement. Both [ConnectivityService][selection] and [netd][lookup] select one applicable VPN for a UID. The [platform profiles][profiles] have no WireGuard type.

1. **Own the lifecycle in the framework.** Extend the per-profile VPN controller. Keep one VPN `NetworkAgent`, virtual network ID, consent flow, always-on policy and lockdown state. Give each tunnel its own interface, protected key, peers, addresses, handshake time, counters and independent stop/retry operations. Bind requests to the calling UID and profile.
2. **Keep privilege in netd.** Extend [`IOemNetd`][oem] for the native operations and keep the versioned `INetd` API stable. [Access to it][binder] requires network-stack permission. Recheck each method’s caller and interface ownership. Expose typed operations only. Use route netlink for link lifecycle and [`WG_CMD_SET_DEVICE` and `WG_CMD_GET_DEVICE`][uapi] for configuration and status. Return only counters and handshake times from status reads. The [netd service][rc] has `NET_ADMIN` and [policy][policy] allows route and generic netlink. Preserve [app restrictions][neverallow] and test with SELinux enforcing.
3. **Route by destination across all active tunnels.** [VirtualNetwork][virtual] accepts multiple interfaces. [RouteController][routing] creates interface-specific tables, so a default in one table can win before a narrower route in another. Provide a combined longest-prefix lookup for the profile’s covered UIDs, reject duplicate ownership and retain unreachable routes for failed prefixes. Use [Android’s mark layout][mark] to route only the encrypted outer traffic over the selected underlying network. Reevaluate on network changes.
4. **Verify ingress and DNS.** [Stacked links][links] can describe multiple interfaces. [Ingress address checks][ingress] associate addresses with the primary interface, and [VPN isolation][isolation] also assumes one interface. Account for every owning interface in filtering and lockdown. [`TYPE_VPN_OEM` skips part of this filtering][vpn-type], so choosing that type alone cannot establish isolation. Keep one explicit DNS policy per virtual network. Reject conflicting resolver requirements until domain routing exists. [netd can use default DNS][dns] if the VPN supplies none.

## Userspace fallback

Use one foreground `VpnService` and one [Android TUN][builder] for the union of approved routes. The upstream Android [GoBackend][backend] stops its current tunnel when switching. Create a separate [wireguard-go device][go] per configuration, each with its own packet queue and UDP bind. A single TUN reader dispatches by destination. Verify the inner source address matches the chosen tunnel and check return traffic before writing back. Call `VpnService.protect` on each transport socket before use, including replacements. On protection failure, stop the affected instance and drop its traffic. On revocation, close every instance.

Test IPv4 and IPv6, a default plus narrower routes in both start orders, endpoint changes, resolver isolation, process death and profile switching. During each outage prove the unaffected tunnel still works and the failed prefix reaches neither the broader tunnel nor the underlying network.

[goldfish]: https://github.com/LineageOS/android_device_generic_goldfish/blob/6efd5b01f89f585edd0fa1c8076f06ca731b7b0d/board/kernel/x86_64.mk#L20-L23
[kernel]: https://android.googlesource.com/platform/prebuilts/qemu-kernel/+/7fe7e19e1bdb1850d637ce32b206db0b61fc937e/x86_64/6.12/
[sdk]: https://dl.google.com/android/repository/sys-img/android/sys-img2-3.xml
[board]: https://github.com/LineageOS/android_device_oneplus_instantnoodlep/blob/4187bfac8b4254754954971f735a88015a8d735d/BoardConfig.mk#L8
[common]: https://github.com/LineageOS/android_device_oneplus_sm8250-common/blob/ad949be2005cbca4a251f23cf5950b4e31132fa4/BoardConfigCommon.mk#L92-L93
[version]: https://github.com/LineageOS/android_kernel_oneplus_sm8250/blob/592f8d58a29f3691ea332d493806ff58c3075501/Makefile#L2-L4
[backport]: https://github.com/LineageOS/android_kernel_oneplus_sm8250/blob/592f8d58a29f3691ea332d493806ff58c3075501/drivers/net/Makefile#L13
[kona]: https://github.com/LineageOS/android_kernel_oneplus_sm8250/blob/592f8d58a29f3691ea332d493806ff58c3075501/arch/arm64/configs/vendor/kona-perf_defconfig#L325-L326
[oplus]: https://github.com/LineageOS/android_kernel_oneplus_sm8250/blob/592f8d58a29f3691ea332d493806ff58c3075501/arch/arm64/configs/vendor/oplus.config
[vpn]: https://developer.android.com/reference/android/net/VpnService
[manager]: https://github.com/LineageOS/android_frameworks_base/blob/a13cf5bff16adc794aabde96c1855f2851fcbd4f/services/core/java/com/android/server/VpnManagerService.java#L274-L280
[establish]: https://github.com/LineageOS/android_frameworks_base/blob/a13cf5bff16adc794aabde96c1855f2851fcbd4f/services/core/java/com/android/server/connectivity/Vpn.java#L1837-L1854
[selection]: https://github.com/LineageOS/android_packages_modules_Connectivity/blob/7c04d866538e6f689823b769fb5c1e614ca0e295/service/src/com/android/server/ConnectivityService.java#L3082-L3096
[lookup]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/NetworkController.cpp#L882-L890
[profiles]: https://github.com/LineageOS/android_frameworks_base/blob/a13cf5bff16adc794aabde96c1855f2851fcbd4f/core/java/com/android/internal/net/VpnProfile.java#L68-L78
[oem]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/Android.bp#L11-L23
[binder]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/NetdNativeService.cpp#L1148-L1153
[uapi]: https://github.com/LineageOS/android_bionic/blob/ff3bb041547924ac1a7504e4b3bd3ea18169ca2f/libc/kernel/uapi/linux/wireguard.h
[rc]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/netd.rc#L16-L19
[policy]: https://github.com/LineageOS/android_system_sepolicy/blob/50f04a0f2c10954c74fb4df1947db338332430d8/private/netd.te#L51-L75
[neverallow]: https://github.com/LineageOS/android_system_sepolicy/blob/50f04a0f2c10954c74fb4df1947db338332430d8/private/app.te#L597-L601
[virtual]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/VirtualNetwork.cpp#L69-L80
[routing]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/RouteController.cpp#L1025-L1047
[mark]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/include/Fwmark.h#L25-L38
[links]: https://github.com/LineageOS/android_packages_modules_Connectivity/blob/7c04d866538e6f689823b769fb5c1e614ca0e295/framework/src/android/net/LinkProperties.java#L784-L790
[ingress]: https://github.com/LineageOS/android_packages_modules_Connectivity/blob/7c04d866538e6f689823b769fb5c1e614ca0e295/service/src/com/android/server/ConnectivityService.java#L12016-L12034
[isolation]: https://github.com/LineageOS/android_packages_modules_Connectivity/blob/7c04d866538e6f689823b769fb5c1e614ca0e295/service/src/com/android/server/ConnectivityService.java#L12512-L12542
[vpn-type]: https://github.com/LineageOS/android_packages_modules_Connectivity/blob/7c04d866538e6f689823b769fb5c1e614ca0e295/service/src/com/android/server/ConnectivityService.java#L14784-L14789
[dns]: https://github.com/LineageOS/android_system_netd/blob/fb7e47052620fd1139522e2b3d1343c8680f7c0f/server/NetworkController.cpp#L238-L263
[builder]: https://developer.android.com/reference/android/net/VpnService.Builder
[backend]: https://github.com/WireGuard/wireguard-android/blob/e7b3a3c118836e112620b1302a8ba1873ad4daac/tunnel/src/main/java/com/wireguard/android/backend/GoBackend.java#L225-L235
[go]: https://github.com/WireGuard/wireguard-go/blob/b3bc704ef0ee21a36298601a9e1e5ff90377ac52/device/device.go#L284-L307
