// Keep the exact Glass Green palette until a different tint is chosen.
const glass = "#87d5d3"

function valid(value) {
    return typeof value === "string" && /^#[0-9a-f]{6}$/i.test(value)
}

function readTint(text) {
    return valid(text) ? text.toLowerCase() : glass
}

function rgb(hex) {
    return [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16))
}

function hex(channels) {
    return "#" + channels.map(c => Math.round(c).toString(16).padStart(2, "0")).join("")
}

function luminance(channels) {
    const [r, g, b] = channels.map(c => c <= 10 ? c / 3294.6 : Math.pow((c / 255 + 0.055) / 1.055, 2.4))
    return r * 0.2126 + g * 0.7152 + b * 0.0722
}

function palette(tint) {
    const source = rgb(tint)
    const low = Math.min(...source)
    // Nearly neutral choices should produce nearly neutral surfaces.
    const range = Math.max(48, Math.max(...source) - low)
    const hue = source.map(c => (c - low) / range)
    let accent = source
    // Lighten dark custom colors until text on a panel has 4.5:1 contrast.
    while (luminance(accent) < 0.45)
        accent = accent.map(c => Math.round(0.92 * c + 0.08 * 255))
    function tone(base) {
        if (base === glass)
            return hex(accent)
        if (tint === glass)
            return base
        const original = rgb(base)
        const floor = Math.min(...original)
        const span = Math.max(...original) - floor
        return hex(hue.map(h => floor + h * span))
    }
    return tone
}
