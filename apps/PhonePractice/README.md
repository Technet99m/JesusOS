# Phone Practice

An offline, test-only app for practising phone control. It has 20 made-up destinations, each with a random five-digit code. Tapping one shows its code and an empty **Note** field. There is nothing to submit, nothing is saved and the app has no permissions.

Every fresh launch creates new codes and a new order. Rotation and Back keep the current list. Bringing a running copy to the front does not shuffle it.

[Phone agent tests](../PhoneAgentTests/README.md) can seed a target code. The app then puts it at a random place in the last six rows, starting offscreen, with a decoy above it that differs in one digit. Without a seed, all codes are random.

| Mode       | List                                              | Destination                       |
| ---------- | ------------------------------------------------- | --------------------------------- |
| `semantic` | Accessible buttons                                | Accessible                        |
| `visual`   | Labels exist only as pixels. Rows require a touch | Accessible                        |
| `dialog`   | Accessible buttons                                | A dialog obscures the destination |
| `secure`   | Accessible buttons                                | Protected with `FLAG_SECURE`      |

## Choose a test image

Use the [Phone Use runner](../PhoneAgent/README.md) on a fresh, disposable guest. The `offline` and `parcel` modes need a development image with the assistant and without preinstalled Phone Use. They sideload the controller and use a test process that the built-in controller rejects. For the integrated image, use the runtime check to exercise the installed controller. Live lab modes install a separate test variant signed with the image's development key.

## Build and check

Set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a private output directory outside the checkout.

```bash
apps/Assistant/build.sh "$out" apps/PhonePractice
apps/PhonePractice/check.sh "$out/PhonePractice.apk"
```

The check verifies the package, launcher label, test-only flag, absence of permissions and the list generator. Pass `PhoneAgentTests.apk` as a second argument to check its permissions and signature too. No device is needed.
