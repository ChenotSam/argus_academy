#include <gio/gio.h>
#include <gio/gunixfdlist.h>
#include <unistd.h>

#define PORTAL "org.freedesktop.portal.Desktop"
#define DESKTOP "/org/freedesktop/portal/desktop"
#define SCREENCAST "org.freedesktop.portal.ScreenCast"
#define REQUEST "org.freedesktop.portal.Request"
#define SESSION "org.freedesktop.portal.Session"

typedef struct {
    GDBusConnection *bus;
    char *handle;
    char *restore_token;
    guint32 node;
    int fd;
} Capture;

typedef struct {
    GMainLoop *loop;
    guint32 code;
    GVariant *results;
} Response;

static void receive_response(GDBusConnection *bus, const char *sender,
                             const char *path, const char *interface,
                             const char *signal, GVariant *params, void *data) {
    (void)bus; (void)sender; (void)path; (void)interface; (void)signal;
    Response *response = data;
    g_variant_get(params, "(u@a{sv})", &response->code, &response->results);
    g_main_loop_quit(response->loop);
}

static gboolean stop_waiting(void *data) {
    g_main_loop_quit(data);
    return G_SOURCE_REMOVE;
}

static char *new_token(void) {
    static gint sequence;
    return g_strdup_printf("argus_%ld_%u", (long)getpid(), g_atomic_int_add(&sequence, 1));
}

static GVariant *request(Capture *capture, const char *method, const char *token,
                         GVariant *parameters, GError **error) {
    g_autofree char *sender = g_strdup(g_dbus_connection_get_unique_name(capture->bus) + 1);
    g_strdelimit(sender, ".", '_');
    g_autofree char *path = g_strdup_printf(DESKTOP "/request/%s/%s", sender, token);
    g_autoptr(GMainContext) context = g_main_context_new();
    g_autoptr(GMainLoop) loop = g_main_loop_new(context, FALSE);
    Response response = {loop, 2, NULL};

    // Subscribe before calling the portal. Fast responses can arrive first.
    g_main_context_push_thread_default(context);
    guint subscription = g_dbus_connection_signal_subscribe(capture->bus, PORTAL, REQUEST,
        "Response", path, NULL, G_DBUS_SIGNAL_FLAGS_NONE, receive_response, &response, NULL);
    g_autoptr(GVariant) reply = g_dbus_connection_call_sync(capture->bus, PORTAL, DESKTOP,
        SCREENCAST, method, parameters, G_VARIANT_TYPE("(o)"),
        G_DBUS_CALL_FLAGS_NONE, 10000, NULL, error);
    if (reply) {
        const char *returned_path;
        g_variant_get(reply, "(&o)", &returned_path);
        if (g_str_equal(path, returned_path)) {
            g_autoptr(GSource) timeout = g_timeout_source_new_seconds(120);
            g_source_set_callback(timeout, stop_waiting, loop, NULL);
            g_source_attach(timeout, context);
            g_main_loop_run(loop);
            g_source_destroy(timeout);
            if (!response.results) {
                g_dbus_connection_call(capture->bus, PORTAL, path, REQUEST, "Close", NULL,
                                       NULL, G_DBUS_CALL_FLAGS_NONE, 1000, NULL, NULL, NULL);
                g_set_error(error, G_IO_ERROR, G_IO_ERROR_TIMED_OUT, "%s timed out.", method);
            } else if (response.code) {
                g_clear_pointer(&response.results, g_variant_unref);
                g_set_error(error, G_IO_ERROR, G_IO_ERROR_FAILED,
                            "%s was cancelled or denied (portal response %u).", method, response.code);
            }
        } else {
            g_set_error(error, G_IO_ERROR, G_IO_ERROR_NOT_SUPPORTED,
                        "The portal returned an unexpected request path.");
        }
    }
    g_dbus_connection_signal_unsubscribe(capture->bus, subscription);
    g_main_context_pop_thread_default(context);
    return response.results;
}

void argus_portal_close(Capture *capture) {
    if (capture->fd >= 0) close(capture->fd);
    if (capture->handle) {
        g_autoptr(GVariant) reply = g_dbus_connection_call_sync(capture->bus, PORTAL,
            capture->handle, SESSION, "Close", NULL, NULL, G_DBUS_CALL_FLAGS_NONE, 2000, NULL, NULL);
    }
    g_clear_object(&capture->bus);
    g_free(capture->handle);
    g_free(capture->restore_token);
    g_free(capture);
}

Capture *argus_portal_open(const char *restore_token, GError **error) {
    Capture *capture = g_new0(Capture, 1);
    capture->fd = -1;
    capture->bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, error);
    g_autofree char *create = new_token();
    g_autofree char *session = new_token();
    g_autofree char *select = new_token();
    g_autofree char *start = new_token();
    g_autoptr(GVariant) created = NULL, selected = NULL, started = NULL;
    g_autoptr(GVariant) handle = NULL, streams = NULL, stream = NULL, remote = NULL;
    g_autoptr(GUnixFDList) fds = NULL;
    GVariantBuilder options;
    gint32 fd_index;
    if (!capture->bus) goto fail;

    g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
    g_variant_builder_add(&options, "{sv}", "handle_token", g_variant_new_string(create));
    g_variant_builder_add(&options, "{sv}", "session_handle_token", g_variant_new_string(session));
    created = request(capture, "CreateSession", create, g_variant_new("(a{sv})", &options), error);
    if (!created) goto fail;
    handle = g_variant_lookup_value(created, "session_handle", NULL);
    if (!handle || !(g_variant_is_of_type(handle, G_VARIANT_TYPE_STRING) ||
                     g_variant_is_of_type(handle, G_VARIANT_TYPE_OBJECT_PATH)) ||
        !g_variant_is_object_path(g_variant_get_string(handle, NULL))) {
        g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_FAILED, "The portal returned no session handle.");
        goto fail;
    }
    capture->handle = g_variant_dup_string(handle, NULL);

    g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
    g_variant_builder_add(&options, "{sv}", "handle_token", g_variant_new_string(select));
    g_variant_builder_add(&options, "{sv}", "types", g_variant_new_uint32(2)); // Window only
    if (restore_token) {
        g_variant_builder_add(&options, "{sv}", "persist_mode", g_variant_new_uint32(2));
        if (*restore_token)
            g_variant_builder_add(&options, "{sv}", "restore_token", g_variant_new_string(restore_token));
    }
    selected = request(capture, "SelectSources", select,
                       g_variant_new("(oa{sv})", capture->handle, &options), error);
    if (!selected) goto fail;

    g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
    g_variant_builder_add(&options, "{sv}", "handle_token", g_variant_new_string(start));
    started = request(capture, "Start", start,
                      g_variant_new("(osa{sv})", capture->handle, "", &options), error);
    if (!started) goto fail;
    streams = g_variant_lookup_value(started, "streams", G_VARIANT_TYPE("a(ua{sv})"));
    if (!streams || g_variant_n_children(streams) != 1) {
        g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_FAILED, "Select one window to record.");
        goto fail;
    }
    stream = g_variant_get_child_value(streams, 0);
    g_variant_get_child(stream, 0, "u", &capture->node);
    g_variant_lookup(started, "restore_token", "s", &capture->restore_token);
    g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
    remote = g_dbus_connection_call_with_unix_fd_list_sync(capture->bus, PORTAL, DESKTOP,
        SCREENCAST, "OpenPipeWireRemote", g_variant_new("(oa{sv})", capture->handle, &options),
        G_VARIANT_TYPE("(h)"), G_DBUS_CALL_FLAGS_NONE, 10000, NULL, &fds, NULL, error);
    if (!remote) goto fail;
    g_variant_get(remote, "(h)", &fd_index);
    if (!fds) {
        g_set_error_literal(error, G_IO_ERROR, G_IO_ERROR_FAILED, "The portal returned no PipeWire connection.");
        goto fail;
    }
    capture->fd = g_unix_fd_list_get(fds, fd_index, error);
    if (capture->fd < 0) goto fail;
    return capture;

fail:
    argus_portal_close(capture);
    return NULL;
}

int argus_portal_fd(Capture *capture) { return capture->fd; }
guint32 argus_portal_node(Capture *capture) { return capture->node; }
const char *argus_portal_token(Capture *capture) { return capture->restore_token; }
const char *argus_portal_error(GError *error) { return error->message; }
void argus_portal_free_error(GError *error) { g_error_free(error); }
