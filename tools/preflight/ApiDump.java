// BCV api dump helper for tools/preflight.sh (reflection: BCV's
// kotlinx.validation.api functions are internal).
// Usage: ApiDump <classesDir> <outputFile>
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

public class ApiDump {
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        List<InputStream> streams = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(p -> p.toString().endsWith(".class")).sorted().collect(Collectors.toList())) {
                streams.add(Files.newInputStream(p));
            }
        }
        Class<?> kt = Class.forName("kotlinx.validation.api.KotlinSignaturesLoadingKt");
        Object sequence = Proxy.newProxyInstance(ApiDump.class.getClassLoader(),
            new Class<?>[]{Class.forName("kotlin.sequences.Sequence")},
            (proxy, method, a) -> streams.iterator());
        Object alwaysTrue = Proxy.newProxyInstance(ApiDump.class.getClassLoader(),
            new Class<?>[]{Class.forName("kotlin.jvm.functions.Function1")},
            (proxy, method, a) -> method.getName().equals("invoke") ? Boolean.TRUE : null);
        Method load = null, filter = null, dump = null;
        for (Method m : kt.getMethods()) {
            if (m.getName().equals("loadApiFromJvmClasses") && m.getParameterCount() == 2
                    && m.getParameterTypes()[0].getName().equals("kotlin.sequences.Sequence")) load = m;
            if (m.getName().equals("filterOutNonPublic") && m.getParameterCount() == 3) filter = m;
            if (m.getName().equals("dump") && m.getParameterCount() == 2
                    && m.getParameterTypes()[1] == Appendable.class) dump = m;
        }
        Object api = load.invoke(null, sequence, alwaysTrue);
        api = filter.invoke(null, api, Collections.emptyList(), Collections.emptyList());
        try (BufferedWriter w = Files.newBufferedWriter(Paths.get(args[1]))) {
            dump.invoke(null, api, w);
        }
    }
}
