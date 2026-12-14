// libdshengine.so — JNI entry point that runs Node.js (libnode.so) in-process.
//
// Java side (io.github.jackwener.dsh.engine.NodeRuntime):
//   static native int nativeStart(String[] args, int stdinFd, int stdoutFd, int stderrFd, byte[][] environment);
//
// nativeStart() blocks until the Node event loop exits and returns the exit
// code. node::Start() may only be called once per process (V8/Node global
// state is not re-initializable), so the app must run it in a dedicated
// process (e.g. android:process=":engine") and restart that process to run
// the engine again.

#include <jni.h>
// The pinned Android libnode exports this entry point. Its archive omits the headers.
namespace node { int Start(int argc, char** argv); }

#include <android/log.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {

constexpr const char* kTag = "dshengine";
JavaVM* g_vm = nullptr;
std::atomic<bool> g_started{false};

void RedirectFd(int from, int to) {
  if (from < 0 || from == to) return;
  if (dup2(from, to) < 0) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "dup2(%d, %d) failed: %s", from, to,
                        strerror(errno));
  }
}

// Under native-bridge translation, ART's libc and the guest libc can have separate
// environments. Install the app-supplied UTF-8 values in Node's own libc, never argv.
bool InstallEnvironment(JNIEnv* env, jobjectArray entries) {
  const jsize n = env->GetArrayLength(entries);
  for (jsize i = 0; i < n; ++i) {
    auto entry = static_cast<jbyteArray>(env->GetObjectArrayElement(entries, i));
    if (!entry) return false;
    const jsize size = env->GetArrayLength(entry);
    std::vector<char> bytes(size + 1);
    env->GetByteArrayRegion(entry, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    env->DeleteLocalRef(entry);
    if (env->ExceptionCheck() || memchr(bytes.data(), '\0', size)) return false;
    char* split = strchr(bytes.data(), '=');
    if (!split || split == bytes.data()) return false;
    *split = '\0';
    if (setenv(bytes.data(), split + 1, 1) != 0) return false;
  }
  return true;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
  g_vm = vm;
  return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_jackwener_dsh_engine_NodeRuntime_nativeStart(JNIEnv* env, jclass /*clazz*/,
                                                           jobjectArray args, jint stdinFd,
                                                           jint stdoutFd, jint stderrFd,
                                                           jobjectArray environment) {
  if (g_started.exchange(true)) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "node::Start already called in this process");
    return -1;
  }

  if (!InstallEnvironment(env, environment)) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "Cannot initialize Node environment");
    return -1;
  }
  RedirectFd(stdinFd, STDIN_FILENO);
  RedirectFd(stdoutFd, STDOUT_FILENO);
  RedirectFd(stderrFd, STDERR_FILENO);

  // Node requires argv strings to live in one contiguous block (it may
  // rewrite argv in place for process.title), so pack them together.
  std::vector<std::string> strs;
  strs.emplace_back("node");
  const jsize n = args != nullptr ? env->GetArrayLength(args) : 0;
  for (jsize i = 0; i < n; ++i) {
    auto js = static_cast<jstring>(env->GetObjectArrayElement(args, i));
    if (js == nullptr) {
      strs.emplace_back();
      continue;
    }
    const char* utf = env->GetStringUTFChars(js, nullptr);
    strs.emplace_back(utf != nullptr ? utf : "");
    if (utf != nullptr) env->ReleaseStringUTFChars(js, utf);
    env->DeleteLocalRef(js);
  }

  size_t total = 0;
  for (const auto& s : strs) total += s.size() + 1;
  // Intentionally leaked: node keeps pointers into argv for the process lifetime.
  char* block = static_cast<char*>(calloc(total, 1));
  char** argv = static_cast<char**>(calloc(strs.size() + 1, sizeof(char*)));
  if (block == nullptr || argv == nullptr) return -1;
  char* p = block;
  for (size_t i = 0; i < strs.size(); ++i) {
    memcpy(p, strs[i].data(), strs[i].size());
    argv[i] = p;
    p += strs[i].size() + 1;
  }
  const int argc = static_cast<int>(strs.size());

  __android_log_print(ANDROID_LOG_INFO, kTag, "node::Start argc=%d", argc);
  const int code = node::Start(argc, argv);
  __android_log_print(ANDROID_LOG_INFO, kTag, "node::Start returned %d", code);
  fflush(stdout);
  fflush(stderr);
  return code;
}
