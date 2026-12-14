package im.ixz.mirecorderextender.compat.framework.hyperos4;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** 用 javac 固定 invokeExact 调用描述符，避免 Android Kotlin 桩生成 Object[] 可变参数。 */
final class ClientGetters {
    private final MethodHandle name;
    private final MethodHandle uid;

    ClientGetters(Class<?> recording) throws ReflectiveOperationException {
        name = getter(recording, "getClientPackageName", String.class);
        uid = getter(recording, "getClientUid", int.class);
    }

    private static MethodHandle getter(Class<?> owner, String name, Class<?> type)
            throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findVirtual(owner, name, MethodType.methodType(type))
                .asType(MethodType.methodType(type, Object.class));
    }

    String packageName(Object recording) throws Throwable {
        return (String) name.invokeExact(recording);
    }

    int uid(Object recording) throws Throwable {
        return (int) uid.invokeExact(recording);
    }
}
