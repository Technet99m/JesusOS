// Time rules without QML types, so Bun can test them in any time zone.
const lateLimit = 600000

function nextAlarm(alarm, after) {
    const day = new Date(after)
    for (let i = 0; i < 9; i++) {
        const at = new Date(day.getFullYear(), day.getMonth(), day.getDate() + i, alarm.hour, alarm.minute)
        if (at.getTime() > after && (!alarm.days.length || alarm.days.includes(at.getDay())))
            return at.getTime()
    }
    return Infinity
}

// The alarms that came due in (from, to]. A clock set back returns none.
function dueAlarms(alarms, from, to) {
    return alarms.filter(alarm => alarm.enabled).map(alarm => ({
                alarm,
                at: nextAlarm(alarm, from)
            })).filter(due => due.at <= to).map(due => Object.assign(due, {
                late: to - due.at > lateLimit
            }))
}

function readAlarms(text) {
    let saved
    try {
        saved = JSON.parse(text).alarms
    } catch (e) {
        return []
    }
    if (!Array.isArray(saved))
        return []
    const whole = (n, end) => Number.isInteger(n) && n >= 0 && n < end
    return saved.filter(a => a && whole(a.hour, 24) && whole(a.minute, 60) && Array.isArray(a.days) && a.days.every(d => whole(d, 7))).map((a, i) => ({
                id: i + 1,
                hour: a.hour,
                minute: a.minute,
                days: a.days,
                label: String(a.label || "").slice(0, 60),
                enabled: a.enabled === true
            }))
}

function sortAlarms(alarms) {
    return alarms.slice().sort((a, b) => a.hour - b.hour || a.minute - b.minute || a.id - b.id)
}

function two(n) {
    return String(n).padStart(2, "0")
}

function clock(hour, minute, hour24) {
    return hour24 ? two(hour) + ":" + two(minute) : (hour % 12 || 12) + ":" + two(minute) + (hour < 12 ? " am" : " pm")
}

function duration(ms) {
    const s = Math.floor(ms / 1000)
    const tail = two(Math.floor(s / 60) % 60) + ":" + two(s % 60)
    return s < 3600 ? tail : Math.floor(s / 3600) + ":" + tail
}

// A countdown shows its last second until it ends.
function countdown(ms) {
    return duration(Math.ceil(ms / 1000) * 1000)
}

function hundredths(ms) {
    return "." + two(Math.floor(ms / 10) % 100)
}

// Keypad digits fill from the right: 130 is one minute thirty.
function keypad(digits) {
    const d = digits.padStart(6, "0")
    return (Number(d.slice(0, 2)) * 3600 + Number(d.slice(2, 4)) * 60 + Number(d.slice(4))) * 1000
}

function until(ms) {
    const minutes = Math.max(1, Math.ceil(ms / 60000))
    const parts = [[Math.floor(minutes / 1440), "d"], [Math.floor(minutes / 60) % 24, "h"], [minutes % 60, "min"]]
    return "in " + parts.filter(part => part[0]).map(part => part.join(" ")).join(" ")
}

function dayNames(days) {
    if (!days.length)
        return "Once"
    if (days.length === 7)
        return "Every day"
    const key = days.slice().sort().join("")
    if (key === "12345")
        return "Weekdays"
    if (key === "06")
        return "Weekends"
    return [1, 2, 3, 4, 5, 6, 0].filter(d => days.includes(d)).map(d => ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"][d]).join(" ")
}
