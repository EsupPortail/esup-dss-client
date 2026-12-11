#define _POSIX_C_SOURCE 200809L
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "accesskit.h"

/* Single-window prototype. The native snapshot is the only data read by AccessKit worker threads. */
static JavaVM *vm;
static jclass java_class;
static jmethodID dispatch;
static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static accesskit_unix_adapter *adapter;
static char *title, *button, *field, *list, *value;
static int selected = 0, focus = 3, anchor = 0, caret = 0;
static double boxes[20];

static accesskit_rect rect(int i) {
    return (accesskit_rect){boxes[i], boxes[i+1], boxes[i+2], boxes[i+3]};
}
static accesskit_node *node(accesskit_role role, const char *label, int bound) {
    accesskit_node *n = accesskit_node_new(role);
    accesskit_node_set_label(n, label);
    if (bound >= 0) accesskit_node_set_bounds(n, rect(bound));
    return n;
}
static accesskit_tree_update *build(void *unused) {
    (void) unused;
    pthread_mutex_lock(&mutex);
    accesskit_tree_update *u = accesskit_tree_update_with_focus(focus);
    accesskit_tree_info *tree = accesskit_tree_info_new(1);
    accesskit_tree_info_set_toolkit_name(tree, "JavaFX AccessKit prototype");
    accesskit_tree_update_set_tree_info(u, tree);
    accesskit_node *root = node(ACCESSKIT_ROLE_WINDOW, title, -1);
    accesskit_node_id children[] = {3, 4, 2};
    accesskit_node_set_children(root, 3, children);
    accesskit_tree_update_push_node(u, 1, root);
    accesskit_node *b = node(ACCESSKIT_ROLE_BUTTON, button, 8);
    accesskit_node_add_action(b, ACCESSKIT_ACTION_FOCUS);
    accesskit_node_add_action(b, ACCESSKIT_ACTION_CLICK);
    accesskit_tree_update_push_node(u, 2, b);
    accesskit_node *f = node(ACCESSKIT_ROLE_TEXT_INPUT, field, 12);
    accesskit_node_id run_id = 5;
    accesskit_node_set_children(f, 1, &run_id);
    accesskit_node_add_action(f, ACCESSKIT_ACTION_FOCUS);
    accesskit_node_add_action(f, ACCESSKIT_ACTION_SET_VALUE);
    accesskit_node_add_action(f, ACCESSKIT_ACTION_REPLACE_SELECTED_TEXT);
    accesskit_node_add_action(f, ACCESSKIT_ACTION_SET_TEXT_SELECTION);
    accesskit_text_selection selection = {{5, (size_t)anchor}, {5, (size_t)caret}};
    accesskit_node_set_text_selection(f, selection);
    accesskit_tree_update_push_node(u, 3, f);
    accesskit_node *run = node(ACCESSKIT_ROLE_TEXT_RUN, "", 12);
    accesskit_node_set_value(run, value);
    size_t length = strlen(value), count = 0;
    uint8_t *lengths = calloc(length + 1, 1);
    for (size_t i = 0; i < length;) {
        unsigned char c = (unsigned char)value[i];
        size_t bytes = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
        if (i + bytes > length) bytes = 1;
        lengths[count++] = bytes;
        i += bytes;
    }
    accesskit_node_set_character_lengths(run, count, lengths);
    free(lengths);
    accesskit_tree_update_push_node(u, 5, run);
    accesskit_node *l = node(ACCESSKIT_ROLE_LIST_BOX, list, 16);
    accesskit_node_id options[] = {6, 7};
    accesskit_node_set_children(l, 2, options);
    accesskit_node_add_action(l, ACCESSKIT_ACTION_FOCUS);
    accesskit_tree_update_push_node(u, 4, l);
    for (int i = 0; i < 2; i++) {
        accesskit_node *option = node(ACCESSKIT_ROLE_LIST_BOX_OPTION, i == 0 ? "https://signature.example.org" : "https://test.example.org", 16);
        accesskit_rect option_bounds = rect(16);
        option_bounds.x0 += 2;
        option_bounds.y0 += 2 + i * 40;
        option_bounds.y1 = option_bounds.y0 + 40;
        accesskit_node_set_bounds(option, option_bounds);
        accesskit_node_set_selected(option, selected == i);
        accesskit_node_add_action(option, ACCESSKIT_ACTION_FOCUS);
        accesskit_node_add_action(option, ACCESSKIT_ACTION_CLICK);
        accesskit_tree_update_push_node(u, 6 + i, option);
    }
    pthread_mutex_unlock(&mutex);
    return u;
}
static void action(accesskit_action_request *request, void *unused) {
    (void) unused;
    const char *name = "unsupported", *text = "";
    int a = 0, c = 0;
    switch (request->action) {
        case ACCESSKIT_ACTION_FOCUS: name = "focus"; break;
        case ACCESSKIT_ACTION_CLICK: name = "click"; break;
        case ACCESSKIT_ACTION_SET_VALUE: name = "setValue"; break;
        case ACCESSKIT_ACTION_REPLACE_SELECTED_TEXT: name = "replace"; break;
        case ACCESSKIT_ACTION_SET_TEXT_SELECTION: name = "selection"; break;
        default: break;
    }
    if (request->data.has_value) {
        accesskit_action_data *data = &request->data.value;
        if (data->tag == ACCESSKIT_ACTION_DATA_VALUE) text = data->value;
        if (data->tag == ACCESSKIT_ACTION_DATA_SET_TEXT_SELECTION) {
            a = data->set_text_selection.anchor.character_index;
            c = data->set_text_selection.focus.character_index;
        }
    }
    JNIEnv *env;
    int attached = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8) == JNI_EDETACHED;
    if (!attached || (*vm)->AttachCurrentThreadAsDaemon(vm, (void **)&env, NULL) == JNI_OK) {
        jstring jname = (*env)->NewStringUTF(env, name);
        jclass string_class = (*env)->FindClass(env, "java/lang/String");
        jmethodID constructor = (*env)->GetMethodID(env, string_class, "<init>", "([BLjava/lang/String;)V");
        jsize size = (jsize)strlen(text);
        jbyteArray bytes = (*env)->NewByteArray(env, size);
        (*env)->SetByteArrayRegion(env, bytes, 0, size, (const jbyte *)text);
        jstring encoding = (*env)->NewStringUTF(env, "UTF-8");
        jstring jtext = (*env)->NewObject(env, string_class, constructor, bytes, encoding);
        (*env)->CallStaticVoidMethod(env, java_class, dispatch, jname, (jlong)request->target_node, jtext, (jint)a, (jint)c);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionDescribe(env);
        (*env)->DeleteLocalRef(env, jname);
        (*env)->DeleteLocalRef(env, jtext);
        (*env)->DeleteLocalRef(env, bytes);
        (*env)->DeleteLocalRef(env, encoding);
        (*env)->DeleteLocalRef(env, string_class);
        if (attached) (*vm)->DetachCurrentThread(vm);
    }
    accesskit_action_request_free(request);
}
static void deactivate(void *unused) { (void) unused; }
static char *copy_string(JNIEnv *env, jstring s) {
    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    jmethodID get_bytes = (*env)->GetMethodID(env, string_class, "getBytes", "(Ljava/lang/String;)[B");
    jstring encoding = (*env)->NewStringUTF(env, "UTF-8");
    jbyteArray bytes = (*env)->CallObjectMethod(env, s, get_bytes, encoding);
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *result = calloc((size_t)length + 1, 1);
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *)result);
    (*env)->DeleteLocalRef(env, bytes);
    (*env)->DeleteLocalRef(env, encoding);
    (*env)->DeleteLocalRef(env, string_class);
    return result;
}
JNIEXPORT void JNICALL Java_org_esupportail_esupdssclient_accesskit_AccessKitAssociationsPrototype_startBridge
(JNIEnv *env, jclass cls, jstring t, jstring b, jstring f, jstring l) {
    (*env)->GetJavaVM(env, &vm);
    java_class = (*env)->NewGlobalRef(env, cls);
    dispatch = (*env)->GetStaticMethodID(env, cls, "dispatch", "(Ljava/lang/String;JLjava/lang/String;II)V");
    title = copy_string(env, t); button = copy_string(env, b); field = copy_string(env, f); list = copy_string(env, l);
    value = strdup("https://signature.example.org");
    adapter = accesskit_unix_adapter_new(build, NULL, action, NULL, deactivate, NULL);
}
JNIEXPORT void JNICALL Java_org_esupportail_esupdssclient_accesskit_AccessKitAssociationsPrototype_publish
(JNIEnv *env, jclass cls, jstring v, jint a, jint c, jint s, jint f, jboolean active, jdoubleArray r, jstring b) {
    (void) cls;
    pthread_mutex_lock(&mutex);
    free(value); value = copy_string(env, v);
    free(button); button = copy_string(env, b);
    selected = s; focus = f; anchor = a; caret = c;
    (*env)->GetDoubleArrayRegion(env, r, 0, 20, boxes);
    accesskit_rect outer = rect(0), inner = rect(4);
    pthread_mutex_unlock(&mutex);
    accesskit_unix_adapter_set_root_window_bounds(adapter, outer, inner);
    accesskit_unix_adapter_update_if_active(adapter, build, NULL);
    accesskit_unix_adapter_update_window_focus_state(adapter, active);
}
JNIEXPORT void JNICALL Java_org_esupportail_esupdssclient_accesskit_AccessKitAssociationsPrototype_stopBridge
(JNIEnv *env, jclass cls) {
    (void) cls;
    accesskit_unix_adapter_free(adapter); adapter = NULL;
    (*env)->DeleteGlobalRef(env, java_class);
    free(title); free(button); free(field); free(list); free(value);
}
