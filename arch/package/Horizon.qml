import QtQuick

// The layered hills and the low sun of JesusOS L, drawn at the panel's resolution.
Canvas {
    id: horizon
    Connections {
        target: MobileTheme
        function onToneChanged() {
            horizon.requestPaint()
        }
    }
    onPaint: {
        const ctx = getContext("2d")
        const w = width, h = height
        const sky = ctx.createLinearGradient(0, 0, 0, h)
        sky.addColorStop(0, MobileTheme.tone("#101d20"))
        sky.addColorStop(0.49, MobileTheme.tone("#20383c"))
        sky.addColorStop(0.75, MobileTheme.tone("#47817e"))
        sky.addColorStop(1, MobileTheme.tone("#112126"))
        ctx.fillStyle = sky
        ctx.fillRect(0, 0, w, h)
        // Keep the bright disk clear of the centered wordmark on short screens.
        const sunX = w > h ? w * 0.8 : w * 0.55
        const scale = Math.min(w, h)
        for (let i = 4; i >= 0; i--) {
            ctx.fillStyle = i ? "rgba(255,228,168,0.035)" : "#ffcf77"
            ctx.beginPath()
            ctx.arc(sunX, h * 0.656, scale * (0.17 + i * 0.102), 0, Math.PI * 2)
            ctx.fill()
        }

        let seed = 41
        function random() {
            seed = (seed * 16807) % 2147483647
            return seed / 2147483647
        }
        const colors = [MobileTheme.tone("#407676"), MobileTheme.tone("#315c60"), MobileTheme.tone("#24494e"), MobileTheme.tone("#18373d"), MobileTheme.tone("#10282d"), MobileTheme.tone("#0a1b20")]
        colors.forEach((color, i) => {
            const ridge = x => h * (0.704 + i * 0.05 + 0.021 * Math.sin(x / w * 4 + 1.9 * i) + 0.007 * Math.sin(x / w * 8 + i))
            ctx.fillStyle = color
            ctx.beginPath()
            ctx.moveTo(0, h)
            for (let x = 0; x <= w; x++)
                ctx.lineTo(x, ridge(x))
            ctx.lineTo(w, h)
            ctx.fill()
            if (i < 2)
                return
            for (let x = 0; x < w + 32; x += random() * i * 3 + 2) {
                const size = i * i * (1.3 + random() * 3.5)
                const y = ridge(x) + 3
                ctx.beginPath()
                ctx.moveTo(x, y - size)
                for (const side of [1, -1]) {
                    for (let j = 0; j < 4; j++) {
                        const step = side > 0 ? j : 3 - j
                        const dx = side * size * (0.065 + 0.036 * step)
                        const dy = y - size * (0.6 - step * 0.2)
                        if (side > 0)
                            ctx.lineTo(x + dx, dy)
                        ctx.lineTo(x + dx * 0.46, dy - size * 0.04)
                        if (side < 0)
                            ctx.lineTo(x + dx, dy)
                    }
                    if (side > 0)
                        ctx.lineTo(x, y + 4)
                }
                ctx.fill()
            }
        })
    }
}
