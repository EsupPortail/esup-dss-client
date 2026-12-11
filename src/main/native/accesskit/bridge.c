#define _POSIX_C_SOURCE 200809L
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "accesskit.h"

/* One independent context per JavaFX window. No JavaFX calls on AccessKit worker threads. */
typedef struct {
    accesskit_node_id id, parent;
    int kind, state, index, size, anchor, caret;
    bool disabled, read_only, live;
    char *label, *description, *value;
    accesskit_rect bounds;
} entry;
typedef struct {
    JavaVM *vm;
    jobject owner;
    jmethodID dispatch;
    pthread_mutex_t mutex;
    accesskit_unix_adapter *adapter;
    char *title;
    entry *entries;
    size_t count;
    accesskit_node_id focus;
} context;

static char *copy_string(JNIEnv *env, jstring s) {
    // JavaFX permits null titles (notably the splash stage). Never pass NULL to AccessKit.
    if (s == NULL) return strdup("");
    jclass cls = (*env)->FindClass(env, "java/lang/String");
    if (cls == NULL) return NULL;
    jmethodID get_bytes = (*env)->GetMethodID(env, cls, "getBytes", "(Ljava/lang/String;)[B");
    if (get_bytes == NULL) { (*env)->DeleteLocalRef(env, cls); return NULL; }
    jstring encoding = (*env)->NewStringUTF(env, "UTF-8");
    if (encoding == NULL) { (*env)->DeleteLocalRef(env, cls); return NULL; }
    jbyteArray bytes = (*env)->CallObjectMethod(env, s, get_bytes, encoding);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, encoding);
        (*env)->DeleteLocalRef(env, cls);
        return NULL;
    }
    jsize size = (*env)->GetArrayLength(env, bytes);
    char *result = calloc((size_t)size + 1, 1);
    (*env)->GetByteArrayRegion(env, bytes, 0, size, (jbyte *)result);
    (*env)->DeleteLocalRef(env, bytes);
    (*env)->DeleteLocalRef(env, encoding);
    (*env)->DeleteLocalRef(env, cls);
    return result;
}
static jstring java_string(JNIEnv *env, const char *s) {
    jclass cls = (*env)->FindClass(env, "java/lang/String");
    jmethodID constructor = (*env)->GetMethodID(env, cls, "<init>", "([BLjava/lang/String;)V");
    jsize size = (jsize)strlen(s);
    jbyteArray bytes = (*env)->NewByteArray(env, size);
    (*env)->SetByteArrayRegion(env, bytes, 0, size, (const jbyte *)s);
    jstring encoding = (*env)->NewStringUTF(env, "UTF-8");
    jstring result = (*env)->NewObject(env, cls, constructor, bytes, encoding);
    if ((*env)->ExceptionCheck(env)) return NULL;
    (*env)->DeleteLocalRef(env, bytes);
    (*env)->DeleteLocalRef(env, encoding);
    (*env)->DeleteLocalRef(env, cls);
    return result;
}
static void free_entries(entry *entries, size_t count) {
    for (size_t i = 0; i < count; i++) {
        free(entries[i].label); free(entries[i].description); free(entries[i].value);
    }
    free(entries);
}
static size_t text_run(accesskit_node *run, const char *value) {
    accesskit_node_set_value(run, value);
    size_t length = strlen(value), count = 0;
    uint8_t *lengths = calloc(length + 1, 1);
    for (size_t i = 0; i < length;) {
        unsigned char c = (unsigned char)value[i];
        size_t bytes = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
        if (i + bytes > length) bytes = 1;
        lengths[count++] = (uint8_t)bytes;
        i += bytes;
    }
    accesskit_node_set_character_lengths(run, count, lengths);
    free(lengths);
    return count;
}
static void set_children(context *ctx, accesskit_node *node, accesskit_node_id parent) {
    accesskit_node_id *children = calloc(ctx->count + 1, sizeof(accesskit_node_id));
    size_t count = 0;
    for (size_t i = 0; i < ctx->count; i++) if (ctx->entries[i].parent == parent) children[count++] = ctx->entries[i].id;
    accesskit_node_set_children(node, count, children);
    free(children);
}
static accesskit_role role_for(int kind) {
    switch (kind) {
        case 1: case 16: return ACCESSKIT_ROLE_BUTTON;
        case 2: return ACCESSKIT_ROLE_TEXT_INPUT;
        case 4: return ACCESSKIT_ROLE_SCROLL_VIEW;
        case 5: return ACCESSKIT_ROLE_CHECK_BOX;
        case 6: return ACCESSKIT_ROLE_RADIO_BUTTON;
        case 7: return ACCESSKIT_ROLE_COMBO_BOX;
        case 8: return ACCESSKIT_ROLE_PASSWORD_INPUT;
        case 9: return ACCESSKIT_ROLE_LIST_BOX;
        case 10: return ACCESSKIT_ROLE_LIST_BOX_OPTION;
        case 11: return ACCESSKIT_ROLE_TABLE;
        case 12: return ACCESSKIT_ROLE_ROW;
        case 13: return ACCESSKIT_ROLE_CELL;
        case 14: return ACCESSKIT_ROLE_PROGRESS_INDICATOR;
        case 15: return ACCESSKIT_ROLE_LINK;
        default: return ACCESSKIT_ROLE_LABEL;
    }
}
static accesskit_tree_update *build(void *userdata) {
    context *ctx = userdata;
    pthread_mutex_lock(&ctx->mutex);
    accesskit_tree_update *update = accesskit_tree_update_with_focus(ctx->focus);
    accesskit_tree_info *info = accesskit_tree_info_new(1);
    accesskit_tree_info_set_toolkit_name(info, "Esup-DSS-Client JavaFX / AccessKit");
    accesskit_tree_update_set_tree_info(update, info);
    accesskit_node *root = accesskit_node_new(ACCESSKIT_ROLE_WINDOW);
    accesskit_node_set_label(root, ctx->title);
    set_children(ctx, root, 1);
    accesskit_tree_update_push_node(update, 1, root);
    for (size_t i = 0; i < ctx->count; i++) {
        entry *e = &ctx->entries[i];
        accesskit_node *node = accesskit_node_new(role_for(e->kind));
        accesskit_node_set_label(node, e->label);
        accesskit_node_set_description(node, e->description);
        accesskit_node_set_bounds(node, e->bounds);
        if (e->disabled) accesskit_node_set_disabled(node);
        if (e->kind == 3 || e->kind == 7) accesskit_node_set_value(node, e->value);
        if (e->kind == 5 || e->kind == 6 || e->kind == 16) {
            accesskit_node_set_toggled(node, e->state & 2 ? ACCESSKIT_TOGGLED_MIXED : e->state & 1 ? ACCESSKIT_TOGGLED_TRUE : ACCESSKIT_TOGGLED_FALSE);
        }
        if (e->kind == 7) accesskit_node_set_expanded(node, (e->state & 4) != 0);
        if (e->kind == 10 || e->kind == 12) accesskit_node_set_selected(node, (e->state & 16) != 0);
        if (e->kind == 11) {
            accesskit_node_set_row_count(node, (size_t)e->size);
            accesskit_node_set_column_count(node, (size_t)e->index);
        }
        if (e->kind == 12 || e->kind == 13) accesskit_node_set_row_index(node, (size_t)e->index);
        if (e->kind == 13) accesskit_node_set_column_index(node, (size_t)e->size);
        if (e->kind == 7 || e->kind == 9 || e->kind == 11 || e->kind == 12 || e->kind == 10) set_children(ctx, node, e->id);
        if (e->kind == 14) {
            double progress = strtod(e->value, NULL);
            accesskit_node_set_min_numeric_value(node, 0);
            accesskit_node_set_max_numeric_value(node, 1);
            if (progress >= 0) accesskit_node_set_numeric_value(node, progress);
            else accesskit_node_set_busy(node);
        }
        if (e->live) accesskit_node_set_live(node, ACCESSKIT_LIVE_POLITE);
        if (e->kind == 4) {
            accesskit_node_set_clips_children(node);
            set_children(ctx, node, e->id);
            accesskit_node_set_scroll_y(node, strtod(e->value, NULL));
            accesskit_node_set_scroll_y_min(node, 0);
            accesskit_node_set_scroll_y_max(node, 1);
            if (!e->disabled) {
                accesskit_node_add_action(node, ACCESSKIT_ACTION_SCROLL_UP);
                accesskit_node_add_action(node, ACCESSKIT_ACTION_SCROLL_DOWN);
            }
        }
        if (!e->disabled && (e->kind != 3 && e->kind != 4 && e->kind != 14)) {
            accesskit_node_add_action(node, ACCESSKIT_ACTION_FOCUS);
            accesskit_node_add_action(node, ACCESSKIT_ACTION_SCROLL_INTO_VIEW);
            if (e->kind == 1 || e->kind == 5 || e->kind == 6 || e->kind == 7 || e->kind == 10 || e->kind == 12 || e->kind == 13 || e->kind == 15 || e->kind == 16) accesskit_node_add_action(node, ACCESSKIT_ACTION_CLICK);
            if (e->kind == 7) {
                accesskit_node_add_action(node, ACCESSKIT_ACTION_EXPAND);
                accesskit_node_add_action(node, ACCESSKIT_ACTION_COLLAPSE);
            }
        }
        if (e->kind == 2 || e->kind == 8) {
            accesskit_node_id run_id = e->id + 1;
            accesskit_node_set_children(node, 1, &run_id);
            accesskit_node *run = accesskit_node_new(ACCESSKIT_ROLE_TEXT_RUN);
            accesskit_node_set_bounds(run, e->bounds);
            size_t length = text_run(run, e->value);
            size_t anchor = (size_t)e->anchor < length ? (size_t)e->anchor : length;
            size_t caret = (size_t)e->caret < length ? (size_t)e->caret : length;
            accesskit_text_selection selection = {{run_id, anchor}, {run_id, caret}};
            accesskit_node_set_text_selection(node, selection);
            if (e->read_only) accesskit_node_set_read_only(node);
            if (!e->disabled) {
                accesskit_node_add_action(node, ACCESSKIT_ACTION_SET_TEXT_SELECTION);
                if (!e->read_only) {
                    accesskit_node_add_action(node, ACCESSKIT_ACTION_SET_VALUE);
                    accesskit_node_add_action(node, ACCESSKIT_ACTION_REPLACE_SELECTED_TEXT);
                }
            }
            accesskit_tree_update_push_node(update, run_id, run);
        }
        accesskit_tree_update_push_node(update, e->id, node);
    }
    pthread_mutex_unlock(&ctx->mutex);
    return update;
}
static void action(accesskit_action_request *request, void *userdata) {
    context *ctx = userdata;
    const char *name = NULL, *text = "";
    int anchor = 0, caret = 0;
    switch (request->action) {
        case ACCESSKIT_ACTION_FOCUS: name = "focus"; break;
        case ACCESSKIT_ACTION_SCROLL_INTO_VIEW: name = "scrollIntoView"; break;
        case ACCESSKIT_ACTION_CLICK: name = "click"; break;
        case ACCESSKIT_ACTION_EXPAND: name = "expand"; break;
        case ACCESSKIT_ACTION_COLLAPSE: name = "collapse"; break;
        case ACCESSKIT_ACTION_SCROLL_UP: name = "scrollUp"; break;
        case ACCESSKIT_ACTION_SCROLL_DOWN: name = "scrollDown"; break;
        case ACCESSKIT_ACTION_SET_VALUE: name = "setValue"; break;
        case ACCESSKIT_ACTION_REPLACE_SELECTED_TEXT: name = "replace"; break;
        case ACCESSKIT_ACTION_SET_TEXT_SELECTION: name = "selection"; break;
        default: break;
    }
    if (name != NULL) {
        if (request->data.has_value) {
            accesskit_action_data *data = &request->data.value;
            if (data->tag == ACCESSKIT_ACTION_DATA_VALUE) text = data->value;
            if (data->tag == ACCESSKIT_ACTION_DATA_SET_TEXT_SELECTION) {
                anchor = (int)data->set_text_selection.anchor.character_index;
                caret = (int)data->set_text_selection.focus.character_index;
            }
        }
        JNIEnv *env = NULL;
        jint status = (*ctx->vm)->GetEnv(ctx->vm, (void **)&env, JNI_VERSION_1_8);
        bool attached = status == JNI_EDETACHED;
        if (status == JNI_OK || (attached && (*ctx->vm)->AttachCurrentThreadAsDaemon(ctx->vm, (void **)&env, NULL) == JNI_OK)) {
            jstring jname = (*env)->NewStringUTF(env, name);
            jstring jtext = java_string(env, text);
            (*env)->CallVoidMethod(env, ctx->owner, ctx->dispatch, jname, (jlong)request->target_node, jtext, (jint)anchor, (jint)caret);
            if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
            (*env)->DeleteLocalRef(env, jname);
            (*env)->DeleteLocalRef(env, jtext);
            if (attached) (*ctx->vm)->DetachCurrentThread(ctx->vm);
        }
    }
    accesskit_action_request_free(request);
}
static void deactivate(void *unused) { (void)unused; }
JNIEXPORT jlong JNICALL Java_org_esupportail_esupdssclient_accessibility_AccessKitWindow_create(JNIEnv *env, jobject owner) {
    context *ctx = calloc(1, sizeof(context));
    (*env)->GetJavaVM(env, &ctx->vm);
    ctx->owner = (*env)->NewGlobalRef(env, owner);
    jclass cls = (*env)->GetObjectClass(env, owner);
    ctx->dispatch = (*env)->GetMethodID(env, cls, "dispatch", "(Ljava/lang/String;JLjava/lang/String;II)V");
    (*env)->DeleteLocalRef(env, cls);
    pthread_mutex_init(&ctx->mutex, NULL);
    ctx->title = strdup("Esup-DSS-Client");
    ctx->focus = 1;
    ctx->adapter = accesskit_unix_adapter_new(build, ctx, action, ctx, deactivate, ctx);
    return (jlong)(intptr_t)ctx;
}
static char *string_field(JNIEnv *env, jobject object, jclass cls, const char *name) {
    jfieldID field = (*env)->GetFieldID(env, cls, name, "Ljava/lang/String;");
    if (field == NULL) return NULL;
    jstring text = (*env)->GetObjectField(env, object, field);
    char *result = copy_string(env, text);
    (*env)->DeleteLocalRef(env, text);
    return result;
}
JNIEXPORT void JNICALL Java_org_esupportail_esupdssclient_accessibility_AccessKitWindow_publish
(JNIEnv *env, jclass ignored, jlong handle, jstring title, jobjectArray objects, jlong focus, jboolean active, jdoubleArray bounds) {
    (void)ignored;
    context *ctx = (context *)(intptr_t)handle;
    size_t count = (size_t)(*env)->GetArrayLength(env, objects);
    entry *entries = calloc(count + 1, sizeof(entry));
    for (size_t i = 0; i < count; i++) {
        jobject object = (*env)->GetObjectArrayElement(env, objects, (jsize)i);
        jclass cls = (*env)->GetObjectClass(env, object);
        entry *e = &entries[i];
#define FIELD(name, signature, getter) (*env)->getter(env, object, (*env)->GetFieldID(env, cls, name, signature))
        e->id = (accesskit_node_id)FIELD("id", "J", GetLongField);
        e->parent = (accesskit_node_id)FIELD("parent", "J", GetLongField);
        e->kind = FIELD("kind", "I", GetIntField);
        e->state = FIELD("state", "I", GetIntField);
        e->index = FIELD("index", "I", GetIntField);
        e->size = FIELD("size", "I", GetIntField);
        e->anchor = FIELD("anchor", "I", GetIntField);
        e->caret = FIELD("caret", "I", GetIntField);
        e->disabled = FIELD("disabled", "Z", GetBooleanField);
        e->read_only = FIELD("readOnly", "Z", GetBooleanField);
        e->live = FIELD("live", "Z", GetBooleanField);
        e->bounds = (accesskit_rect){FIELD("x0", "D", GetDoubleField), FIELD("y0", "D", GetDoubleField), FIELD("x1", "D", GetDoubleField), FIELD("y1", "D", GetDoubleField)};
#undef FIELD
        e->label = string_field(env, object, cls, "label");
        if (e->label == NULL) goto failed_entry;
        e->description = string_field(env, object, cls, "description");
        if (e->description == NULL) goto failed_entry;
        e->value = string_field(env, object, cls, "value");
        if (e->value == NULL) goto failed_entry;
        (*env)->DeleteLocalRef(env, cls);
        (*env)->DeleteLocalRef(env, object);
        continue;
failed_entry:
        (*env)->DeleteLocalRef(env, cls);
        (*env)->DeleteLocalRef(env, object);
        free_entries(entries, count);
        return; // Preserve the Java exception and the last valid native snapshot.
    }
    char *window_title = copy_string(env, title);
    if (window_title == NULL) { free_entries(entries, count); return; }
    pthread_mutex_lock(&ctx->mutex);
    free_entries(ctx->entries, ctx->count);
    free(ctx->title);
    ctx->entries = entries; ctx->count = count; ctx->title = window_title; ctx->focus = (accesskit_node_id)focus;
    pthread_mutex_unlock(&ctx->mutex);
    double b[8];
    (*env)->GetDoubleArrayRegion(env, bounds, 0, 8, b);
    accesskit_unix_adapter_set_root_window_bounds(ctx->adapter, (accesskit_rect){b[0], b[1], b[2], b[3]}, (accesskit_rect){b[4], b[5], b[6], b[7]});
    accesskit_unix_adapter_update_if_active(ctx->adapter, build, ctx);
    accesskit_unix_adapter_update_window_focus_state(ctx->adapter, active);
}
JNIEXPORT void JNICALL Java_org_esupportail_esupdssclient_accessibility_AccessKitWindow_destroy(JNIEnv *env, jclass ignored, jlong handle) {
    (void)ignored;
    context *ctx = (context *)(intptr_t)handle;
    accesskit_unix_adapter_free(ctx->adapter);
    (*env)->DeleteGlobalRef(env, ctx->owner);
    free_entries(ctx->entries, ctx->count);
    free(ctx->title);
    pthread_mutex_destroy(&ctx->mutex);
    free(ctx);
}
