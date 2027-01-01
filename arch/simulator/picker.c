// Guest GTK 3 module for the native browser picker. GTK 4 uses chooser.c.
#include <gtk/gtk.h>

// Scale only the GTK thumbnail. The file returned to the browser is unchanged.
static void fit_preview(GtkImage *image, GParamSpec *prop G_GNUC_UNUSED, gpointer data G_GNUC_UNUSED) {
    if (gtk_image_get_storage_type(image) != GTK_IMAGE_PIXBUF)
        return;
    GdkPixbuf *source = gtk_image_get_pixbuf(image);
    if (!source)
        return;
    int width = gdk_pixbuf_get_width(source), height = gdk_pixbuf_get_height(source);
    int longest = MAX(width, height);
    if (longest <= 96)
        return;
    g_autoptr(GdkPixbuf) scaled =
        gdk_pixbuf_scale_simple(source, MAX(1, (gint64)width * 96 / longest),
                                MAX(1, (gint64)height * 96 / longest), GDK_INTERP_BILINEAR);
    gtk_image_set_from_pixbuf(image, scaled);
}

static void compact(GtkWidget *widget, gpointer data) {
    if (GTK_IS_FILE_CHOOSER_DIALOG(widget)) {
        GtkFileChooser *dialog = GTK_FILE_CHOOSER(widget);
        GtkWidget *preview = gtk_file_chooser_get_preview_widget(dialog);
        if (GTK_IS_IMAGE(preview)) {
            g_signal_connect(preview, "notify::pixbuf", G_CALLBACK(fit_preview), NULL);
            fit_preview(GTK_IMAGE(preview), NULL, NULL);
        }
        gtk_file_chooser_set_use_preview_label(dialog, FALSE);
    } else if (GTK_IS_TREE_VIEW(widget)) {
        // Keep the name column and leave room for a finger between rows.
        GList *columns = gtk_tree_view_get_columns(GTK_TREE_VIEW(widget));
        for (GList *l = columns; l; l = l->next) {
            if (g_strcmp0(gtk_tree_view_column_get_title(l->data), "Modified") == 0)
                gtk_tree_view_column_set_visible(l->data, FALSE);
        }
        g_autoptr(GtkCssProvider) css = gtk_css_provider_new();
        gtk_css_provider_load_from_data(css, "treeview { -GtkTreeView-vertical-separator: 22; }", -1, NULL);
        gtk_style_context_add_provider(gtk_widget_get_style_context(widget), GTK_STYLE_PROVIDER(css),
                                       GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
        g_list_free(columns);
    } else if (GTK_IS_PANED(widget)) {
        // Keep the breadcrumb path and let the sidebar collapse.
        GtkWidget *first = gtk_paned_get_child1(GTK_PANED(widget));
        if (GTK_IS_PLACES_SIDEBAR(first)) {
            gtk_container_child_set(GTK_CONTAINER(widget), first, "shrink", TRUE, NULL);
            gtk_paned_set_position(GTK_PANED(widget), 0);
        }
    } else if (GTK_IS_ENTRY(widget)) {
        gtk_entry_set_width_chars(GTK_ENTRY(widget), 8);
    } else if (GTK_IS_STACK(widget)) {
        gtk_stack_set_hhomogeneous(GTK_STACK(widget), FALSE);
    }
    if (GTK_IS_CONTAINER(widget))
        gtk_container_foreach(GTK_CONTAINER(widget), compact, data);
}

static gboolean on_map(GSignalInvocationHint *hint G_GNUC_UNUSED, guint n G_GNUC_UNUSED, const GValue *params,
                       gpointer data G_GNUC_UNUSED) {
    GtkWidget *w = g_value_get_object(params);
    if (GTK_IS_FILE_CHOOSER_DIALOG(w) &&
        gtk_file_chooser_get_action(GTK_FILE_CHOOSER(w)) == GTK_FILE_CHOOSER_ACTION_OPEN &&
        !g_object_get_data(G_OBJECT(w), "phone-picker")) {
        g_object_set_data(G_OBJECT(w), "phone-picker", GINT_TO_POINTER(1));
        compact(w, NULL);
    }
    return TRUE;
}

G_MODULE_EXPORT void gtk_module_init(gint *argc G_GNUC_UNUSED, gchar ***argv G_GNUC_UNUSED) {
    gpointer klass = g_type_class_ref(GTK_TYPE_WIDGET);
    g_signal_add_emission_hook(g_signal_lookup("map", GTK_TYPE_WIDGET), 0, on_map, NULL, NULL);
    g_type_class_unref(klass);
}
