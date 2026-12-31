// Adapt the native GTK fallback chooser in the offline editor. Desktop
// portals and their mobile file pickers aren't available in this guest.
#include <gtk/gtk.h>

static void compact(GtkWidget *widget, gpointer data) {
    if (GTK_IS_ENTRY(widget) || GTK_IS_SEARCH_ENTRY(widget)) {
        // GTK requests 45 characters even when the screen is narrower.
        gtk_editable_set_width_chars(GTK_EDITABLE(widget), 8);
        GtkWidget *label = gtk_widget_get_prev_sibling(widget);
        if (GTK_IS_ENTRY(widget) && GTK_IS_LABEL(label) &&
            gtk_widget_get_ancestor(widget, GTK_TYPE_HEADER_BAR)) {
            gtk_entry_set_placeholder_text(GTK_ENTRY(widget), gtk_label_get_text(GTK_LABEL(label)));
            gtk_widget_set_visible(label, FALSE);
        }
    } else if (GTK_IS_DROP_DOWN(widget) && gtk_widget_get_ancestor(widget, GTK_TYPE_ACTION_BAR)) {
        // Stack the encoding and line ending rows, preserving both choices.
        GtkWidget *row = gtk_widget_get_parent(widget);
        GtkWidget *options = gtk_widget_get_parent(row);
        if (GTK_IS_BOX(row) && GTK_IS_BOX(options))
            gtk_orientable_set_orientation(GTK_ORIENTABLE(options), GTK_ORIENTATION_VERTICAL);
    } else if (GTK_IS_CENTER_BOX(widget) && gtk_widget_get_ancestor(widget, GTK_TYPE_ACTION_BAR)) {
        // Open has an additional file type selector after the encoding.
        gtk_orientable_set_orientation(GTK_ORIENTABLE(widget), GTK_ORIENTATION_VERTICAL);
    } else if (GTK_IS_PANED(widget)) {
        gtk_paned_set_shrink_start_child(GTK_PANED(widget), TRUE);
        gtk_paned_set_position(GTK_PANED(widget), 0);
    } else if (GTK_IS_STACK(widget)) {
        // Hidden search and location pages must not widen the file list.
        gtk_stack_set_hhomogeneous(GTK_STACK(widget), FALSE);
    }
    for (GtkWidget *child = gtk_widget_get_first_child(widget); child;
         child = gtk_widget_get_next_sibling(child))
        compact(child, data);
}

static void added(GListModel *list, guint position, guint removed G_GNUC_UNUSED, guint count,
                  gpointer data G_GNUC_UNUSED) {
    for (guint i = 0; i < count; i++) {
        g_autoptr(GtkWindow) window = g_list_model_get_item(list, position + i);
        if (GTK_IS_FILE_CHOOSER(window))
            g_signal_connect(window, "map", G_CALLBACK(compact), NULL);
    }
}

static gboolean watch(gpointer data G_GNUC_UNUSED) {
    g_signal_connect(gtk_window_get_toplevels(), "items-changed", G_CALLBACK(added), NULL);
    return G_SOURCE_REMOVE;
}

__attribute__((constructor)) static void setup(void) {
    // Wait for the editor's main loop before using GTK.
    g_idle_add(watch, NULL);
}
