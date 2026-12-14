# 模块入口由 META-INF/xposed/java_init.list 指定，框架以无参构造加载。
-keep public class im.ixz.mirecorderextender.hook.ModuleEntry {
    public <init>();
    public void onModuleLoaded(...);
    public void onPackageReady(...);
    public void onSystemServerStarting(...);
}

# 保留原生组件及固定的 invokeExact 调用描述符。厂商反射目标在宿主中。
-keep public class io.github.libxposed.service.XposedProvider { public *; }
-keep class im.ixz.mirecorderextender.compat.framework.hyperos4.ClientGetters { *; }

# 保留两端共享的序列化模型，其余使用 kotlinx.serialization 的消费者规则。
-keep @kotlinx.serialization.Serializable class im.ixz.mirecorderextender.** { *; }
