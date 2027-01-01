// Guest-only CSS overlays for the existing GTK keyboard and editor.
// Watching the generated stylesheet avoids restarting either application.
#include <gtk/gtk.h>

#if GTK_MAJOR_VERSION == 3
#define STYLESHEET "/run/phone/keys.css"
#else
#define STYLESHEET "/run/phone/editor.css"
#endif

static void reload(GFileMonitor *monitor G_GNUC_UNUSED, GFile *file G_GNUC_UNUSED, GFile *other G_GNUC_UNUSED,
                   GFileMonitorEvent event, GtkCssProvider *style) {
    if (event != G_FILE_MONITOR_EVENT_CHANGES_DONE_HINT && event != G_FILE_MONITOR_EVENT_CREATED)
        return;
#if GTK_MAJOR_VERSION == 3
    gtk_css_provider_load_from_path(style, STYLESHEET, NULL);
#else
    gtk_css_provider_load_from_path(style, STYLESHEET);
#endif
}

static gboolean watch_style(gpointer data G_GNUC_UNUSED) {
    g_autoptr(GFile) file = g_file_new_for_path(STYLESHEET);
    GFileMonitor *monitor = g_file_monitor_file(file, G_FILE_MONITOR_NONE, NULL, NULL);
    if (!monitor)
        return G_SOURCE_REMOVE;
    GtkCssProvider *style = gtk_css_provider_new();
    const guint priority = GTK_STYLE_PROVIDER_PRIORITY_USER + 1;
#if GTK_MAJOR_VERSION == 3
    gtk_style_context_add_provider_for_screen(gdk_screen_get_default(), GTK_STYLE_PROVIDER(style), priority);
#else
    gtk_style_context_add_provider_for_display(gdk_display_get_default(), GTK_STYLE_PROVIDER(style),
                                               priority);
#endif
    g_signal_connect(monitor, "changed", G_CALLBACK(reload), style);
    if (g_file_query_exists(file, NULL))
        reload(monitor, file, NULL, G_FILE_MONITOR_EVENT_CREATED, style);
    return G_SOURCE_REMOVE;
}

__attribute__((constructor)) static void setup_style(void) { g_idle_add(watch_style, NULL); }
