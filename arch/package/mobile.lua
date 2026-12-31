hl.config({
    general = {
        layout = "scrolling", gaps_in = 2, gaps_out = 2, border_size = 1,
        col = {
            active_border = { colors = { "rgb(87d5d3)", "rgb(232e30)" }, angle = 90 },
            inactive_border = "rgb(232e30)",
        },
    },
    scrolling = { column_width = 1.0, direction = "right", focus_fit_method = 0, wrap_focus = false },
    decoration = { rounding = 10 },
})
hl.curve("jesus-decel", { type = "bezier", points = { { 0.05, 0.7 }, { 0.1, 1 } } })
hl.animation({ leaf = "windows", enabled = true, speed = 3, bezier = "jesus-decel", style = "popin 60%" })
