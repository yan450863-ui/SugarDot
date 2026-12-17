## 4.0.10

- 修复 Android 兼容模式下 WebAssembly 可见但无法实际运行时，图片处理可能导致引擎崩溃的问题。
- 图片处理启动时进行真实 WebAssembly 编译、实例化和函数调用探测。Sharp 加载或图片运行时不可用时，统一返回 `IMAGE_RUNTIME_UNAVAILABLE`。
- 图片隐私扫描仍采用失败即拒绝发送的保护策略。视频生成功能未纳入本次版本。
