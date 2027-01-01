import QtQuick
import Quickshell
import Quickshell.Io
import "ClockTime.js" as Time

// Create once for the whole session. Alarms, timers and the stopwatch live
// here, so closing ClockApp stops nothing. Only alarms survive a shell restart.
Scope {
    id: state
    property bool hour24: true
    // Bind to the lock cover. A cover that appears during an alarm would hide it.
    property bool locked: false
    property string mono: Qt.fontFamilies().includes("JetBrains Mono") ? "JetBrains Mono" : "JetBrainsMono Nerd Font"
    property bool silent: Quickshell.env("JESUSOS_SIMULATOR") === "1"
    property list<string> soundCommand: ["pw-play", "--media-role", "Alarm", "/usr/share/sounds/freedesktop/stereo/alarm-clock-elapsed.oga"]
    property string error: ""

    property var alarms: []
    property var snoozes: []
    property var timers: []
    property var ringing: []
    property bool stopwatchRunning: false
    property real stopwatchBase: 0
    property real stopwatchStart: 0
    property var laps: []

    property real lastCheck: Date.now()
    property var lastFired: ({})
    readonly property int ringLimit: Time.lateLimit

    // Durations use the monotonic clock. Setting the date must not move them.
    ElapsedTimer {
        id: steady
        Component.onCompleted: restart()
    }
    FileView {
        id: file
        path: Quickshell.statePath("clock.json")
        blockLoading: true
        blockWrites: true
        printErrors: false
        onSaveFailed: state.error = "Could not save alarms"
    }
    Timer {
        id: wake
        onTriggered: state.check()
    }
    Component.onCompleted: {
        alarms = Time.readAlarms(file.text())
        schedule()
    }

    function check() {
        const now = Date.now(), up = steady.elapsedMs()
        const due = Time.dueAlarms(alarms, lastCheck, now).filter(d => lastFired[d.alarm.id] !== d.at)
        lastCheck = now
        if (due.length) {
            const once = due.filter(d => !d.alarm.days.length).map(d => d.alarm.id)
            if (once.length) {
                const next = alarms.map(a => once.includes(a.id) ? Object.assign({}, a, {
                        enabled: false
                    }) : a)
                // A fired one-shot must stay off in this session even if storage fails.
                if (!storeAlarms(next)) {
                    alarms = next
                    error = "Save failed. May ring after restart."
                }
            }
            for (const d of due) {
                lastFired[d.alarm.id] = d.at
                if (d.late)
                    missed("Missed alarm", alarmText(d.alarm))
                else
                    ring("alarm", d.alarm.id, "Alarm", alarmText(d.alarm))
            }
        }
        const awake = snoozes.filter(s => s.endsAt <= up)
        if (awake.length)
            snoozes = snoozes.filter(s => s.endsAt > up)
        for (const s of awake)
            ring("alarm", s.id, "Alarm", s.text)
        const ended = timers.filter(t => t.endsAt && t.endsAt <= up)
        if (ended.length)
            timers = timers.map(t => ended.includes(t) ? Object.assign({}, t, {
                    left: t.duration,
                    endsAt: 0
                }) : t)
        for (const t of ended)
            ring("timer", t.id, "Timer finished", Time.duration(t.duration))
        for (const r of ringing.filter(r => up - r.since >= ringLimit)) {
            missed(r.kind === "alarm" ? "Missed alarm" : "Timer finished", r.text)
            dismiss(r)
        }
        schedule()
    }
    // Recheck at least every 30 seconds while something is pending, because a
    // clock change moves alarms without waking this timer.
    function schedule() {
        const now = Date.now(), up = steady.elapsedMs()
        const waits = alarms.filter(a => a.enabled).map(a => Time.nextAlarm(a, now) - now)
        waits.push(...snoozes.map(s => s.endsAt - up), ...timers.filter(t => t.endsAt).map(t => t.endsAt - up), ...ringing.map(r => r.since + ringLimit - up))
        wake.stop()
        if (!waits.length)
            return
        wake.interval = Math.max(5, Math.min(30000, ...waits))
        wake.start()
    }

    function alarmText(alarm) {
        const at = Time.clock(alarm.hour, alarm.minute, hour24)
        return alarm.label ? at + " · " + alarm.label : at
    }
    function storeAlarms(next) {
        // Commit user changes only after the small state file is saved.
        const sorted = Time.sortAlarms(next)
        error = ""
        file.setText(JSON.stringify({
            alarms: sorted
        }) + "\n")
        if (error) {
            // FileView caches even a failed write and skips identical text.
            file.reload()
            file.waitForJob()
            return false
        }
        alarms = sorted
        return true
    }
    function nextId(items) {
        return items.reduce((id, item) => Math.max(id, item.id), 0) + 1
    }
    function quiet(kind, id) {
        for (const r of ringing.filter(r => r.kind === kind && r.source === id))
            dismiss(r)
    }

    function saveAlarm(alarm) {
        check()
        const saved = Object.assign({}, alarm, {
            id: alarm.id || nextId(alarms),
            label: alarm.label.trim().slice(0, 60),
            enabled: true
        })
        if (!storeAlarms(alarms.filter(a => a.id !== saved.id).concat([saved])))
            return
        cancelSnooze(saved.id)
        quiet("alarm", saved.id)
        delete lastFired[saved.id]
        schedule()
    }
    function enableAlarm(id, enabled) {
        check()
        const next = alarms.map(a => a.id === id ? Object.assign({}, a, {
                enabled
            }) : a)
        if (!storeAlarms(next))
            return
        if (!enabled) {
            cancelSnooze(id)
            quiet("alarm", id)
        }
        schedule()
    }
    function removeAlarm(id) {
        if (!storeAlarms(alarms.filter(a => a.id !== id)))
            return
        cancelSnooze(id)
        quiet("alarm", id)
        schedule()
    }
    function cancelSnooze(id) {
        snoozes = snoozes.filter(s => s.id !== id)
        schedule()
    }
    // The wall time of the earliest alarm or snooze, or Infinity.
    function nextRing() {
        const now = Date.now(), up = steady.elapsedMs()
        return Math.min(Infinity, ...alarms.filter(a => a.enabled).map(a => Time.nextAlarm(a, now)), ...snoozes.map(s => now + s.endsAt - up))
    }
    function snoozeEnd(id) {
        const snooze = snoozes.find(s => s.id === id)
        return snooze ? Date.now() + snooze.endsAt - steady.elapsedMs() : 0
    }

    function changeTimer(id, change) {
        check()
        const up = steady.elapsedMs()
        timers = timers.map(t => t.id === id ? Object.assign({}, t, change(t, up)) : t)
        schedule()
    }
    function remaining(timer) {
        return timer.endsAt ? Math.max(0, timer.endsAt - steady.elapsedMs()) : timer.left
    }
    function addTimer(duration) {
        if (!(duration > 0))
            return
        const id = nextId(timers)
        timers = timers.concat([
            {
                id,
                duration,
                left: duration,
                endsAt: steady.elapsedMs() + duration
            }
        ])
        schedule()
    }
    function toggleTimer(id) {
        quiet("timer", id)
        changeTimer(id, (t, up) => t.endsAt ? {
                left: t.endsAt - up,
                endsAt: 0
            } : {
                endsAt: up + t.left
            })
    }
    function resetTimer(id) {
        quiet("timer", id)
        changeTimer(id, t => ({
                    left: t.duration,
                    endsAt: 0
                }))
    }
    function extendTimer(id) {
        changeTimer(id, t => t.endsAt ? {
                endsAt: t.endsAt + 60000
            } : {
                left: t.left + 60000
            })
    }
    function removeTimer(id) {
        quiet("timer", id)
        timers = timers.filter(t => t.id !== id)
        schedule()
    }

    function stopwatch() {
        return stopwatchBase + (stopwatchRunning ? steady.elapsedMs() - stopwatchStart : 0)
    }
    function toggleStopwatch() {
        stopwatchBase = stopwatch()
        stopwatchStart = steady.elapsedMs()
        stopwatchRunning = !stopwatchRunning
    }
    function lap() {
        if (stopwatchRunning)
            laps = [stopwatch()].concat(laps)
    }
    function resetStopwatch() {
        stopwatchRunning = false
        stopwatchBase = 0
        laps = []
    }

    function ring(kind, source, title, text) {
        quiet(kind, source)
        ringing = ringing.concat([ringer.createObject(state, {
                kind,
                source,
                title,
                text,
                since: steady.elapsedMs()
            })])
    }
    function dismiss(ring) {
        if (!ringing.includes(ring))
            return
        ringing = ringing.filter(r => r !== ring)
        ring.close()
        schedule()
    }
    // Ten more minutes for an alarm, one more for a timer.
    function again(ring) {
        if (!ringing.includes(ring))
            return
        const up = steady.elapsedMs()
        dismiss(ring)
        if (ring.kind === "alarm")
            snoozes = snoozes.concat([
                {
                    id: ring.source,
                    text: ring.text,
                    endsAt: up + 600000
                }
            ])
        else
            timers = timers.map(t => t.id === ring.source ? Object.assign({}, t, {
                    endsAt: up + 60000
                }) : t)
        schedule()
    }
    function missed(title, text) {
        Quickshell.execDetached(["notify-send", "-a", "Clock", "--", title, text])
    }

    // notify-send --wait ends with 0 when its notification closes, so a swipe
    // in the notification list also stops the alarm. SIGINT withdraws it.
    Component {
        id: ringer
        Scope {
            id: ring
            required property string kind
            required property int source
            required property string title
            required property string text
            required property real since
            property bool closed: false
            function close() {
                closed = true
                if (notice.running)
                    notice.signal(2)
                else
                    destroy()
            }
            Process {
                id: notice
                running: true
                command: ["notify-send", "-a", "Clock", "-u", "critical", "-t", "0", "--wait", "--", ring.title, ring.text]
                onExited: code => {
                    if (ring.closed)
                        ring.destroy()
                    else if (code === 0)
                        state.dismiss(ring)
                }
            }
        }
    }
    Process {
        id: sound
        command: state.soundCommand
    }
    readonly property bool audible: ringing.length > 0 && !silent
    onAudibleChanged: sound.running = audible
    Timer {
        interval: 1000
        repeat: true
        running: state.audible && !sound.running
        onTriggered: sound.running = true
    }

    property bool raising: false
    onLockedChanged: if (ringing.length) {
        raising = true
        Qt.callLater(() => state.raising = false)
    }
    LazyLoader {
        active: state.ringing.length > 0 && !state.raising
        ClockAlert {
            readonly property var ring: state.ringing[0] ?? null
            mono: state.mono
            hour24: state.hour24
            title: ring?.title ?? ""
            text: ring?.text ?? ""
            more: state.ringing.length - 1
            againLabel: ring?.kind === "timer" ? "+1 min" : "Snooze 10 min"
            onStopped: state.dismiss(ring)
            onAgain: state.again(ring)
        }
    }
}
