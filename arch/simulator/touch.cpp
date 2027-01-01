// The nested compositor has no physical input devices. Register a single
// contact through the same Aquamarine interface used by a real touchscreen.
#include <hyprland/src/plugins/PluginAPI.hpp>
#include <hyprland/src/Compositor.hpp>
#include <hyprland/src/desktop/state/FocusState.hpp>
#include <hyprland/src/event/EventBus.hpp>
#include <hyprland/src/managers/SeatManager.hpp>
#include <hyprland/src/managers/input/InputManager.hpp>
#include <hyprland/src/protocols/PrimarySelection.hpp>
#include <hyprland/src/protocols/core/Compositor.hpp>
#include <aquamarine/input/Input.hpp>
#include <wayland-server-core.h>
#include <chrono>
#include <fcntl.h>
#include <unistd.h>

namespace {
struct Screen : Aquamarine::ITouch {
    const std::string& getName() override {
        static const std::string name = "JesusOS viewer";
        return name;
    }
};

SP<Screen> screen;
wl_event_source* source = nullptr;
int pipeFD = -1;

// PRIMARY survives app switches. Remember the window at selection time only
// when its Wayland client owns the offer. Never request the text here.
CHyprSignalListener selectionChanged, pointerButton;
PHLWINDOWREF owner;
uint64_t generation = 0;

void trackSelection() {
    ++generation;
    owner.reset();
    const auto selection = dynamicPointerCast<CPrimarySelectionSource>(
        g_pSeatManager->m_selection.currentPrimarySelection.lock());
    const auto window = Desktop::focusState()->window();
    if (!selection || !window)
        return;
    const auto device = selection->m_device.lock();
    const auto surface = window->resource();
    if (device && surface && device->client() == surface->client())
        owner = window;
}

// Chromium can keep offering a previously highlighted word after a tap
// into a text field. A new press in the document requires a fresh offer.
void documentPress(const WP<CWLSurfaceResource>& focus) {
    const auto window = owner.lock();
    const auto target = focus.lock();
    if (!window || !target)
        return;
    // The page may be rendered on a subsurface of the browser window.
    if (const auto surface = window->resource(); surface && surface->client() == target->client())
        owner.reset();
}

int receive(int fd, uint32_t, void*) {
    // Each write is atomic, one action and two big-endian output fractions.
    uint8_t packet[5];
    while (read(fd, packet, sizeof(packet)) == sizeof(packet)) {
        const auto time = std::chrono::steady_clock::now().time_since_epoch();
        const uint32_t ms = std::chrono::duration_cast<std::chrono::milliseconds>(time).count();
        const Vector2D pos{(packet[1] * 256 + packet[2]) / 65535., (packet[3] * 256 + packet[4]) / 65535.};
        switch (packet[0]) {
        case 'd':
            screen->events.down.emit({ms, 0, pos});
            documentPress(g_pSeatManager->m_state.touchFocus);
            break;
        case 'm':
            screen->events.move.emit({ms, 0, pos});
            break;
        case 'c':
            // Hyprland 0.57 does not deliver Aquamarine's cancel to clients.
            // Cancel the gesture before releasing the device contact.
            g_pSeatManager->sendTouchCancel();
            [[fallthrough]];
        case 'u':
            screen->events.up.emit({ms, 0});
            break;
        default:
            continue;
        }
        screen->events.frame.emit();
    }
    return 0;
}
} // namespace

APICALL EXPORT std::string PLUGIN_API_VERSION() {
    return HYPRLAND_API_VERSION;
}

APICALL EXPORT PLUGIN_DESCRIPTION_INFO PLUGIN_INIT(HANDLE handle) {
    if (!getenv("JESUSOS_SIMULATOR") ||
        std::string_view(__hyprland_api_get_hash()) != __hyprland_api_get_client_hash())
        throw std::runtime_error("Expected the simulator and matching Hyprland headers");
    pipeFD = open("/run/phone/touch", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (pipeFD < 0)
        throw std::runtime_error("Missing simulator touch pipe");
    source = wl_event_loop_add_fd(g_pCompositor->m_wlEventLoop, pipeFD, WL_EVENT_READABLE, receive, nullptr);
    if (!source) {
        close(pipeFD);
        pipeFD = -1;
        throw std::runtime_error("Cannot watch simulator touch pipe");
    }
    screen = makeShared<Screen>();
    g_pInputManager->newTouchDevice(screen);
    g_pInputManager->updateCapabilities();
    selectionChanged = g_pSeatManager->m_events.setPrimarySelection.listen(trackSelection);
    pointerButton = Event::bus()->m_events.input.mouse.button.listen([](const auto& button, auto&) {
        if (button.state == WL_POINTER_BUTTON_STATE_PRESSED)
            documentPress(g_pSeatManager->m_state.pointerFocus);
    });
    HyprlandAPI::registerHyprCtlCommand(handle, {
        .name = "jesus-primary",
        .handler = [](const IPC::Socket1::SRequest&) -> IPC::Socket1::SResponse {
            const auto window = owner.lock();
            if (!window || !window->mapped() || !g_pSeatManager->m_selection.currentPrimarySelection)
                return "none";
            return std::format("{}:{}", static_cast<void*>(window.get()), generation);
        },
    });
    return {"jesusos-touch", "Simulator touchscreen", "JesusOS", "1"};
}

APICALL EXPORT void PLUGIN_EXIT() {
    pointerButton.reset();
    selectionChanged.reset();
    owner.reset();
    if (source)
        wl_event_source_remove(source);
    if (pipeFD >= 0)
        close(pipeFD);
    screen.reset();
}
