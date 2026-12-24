import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * What runs inside a sandbox. The worker picks one of three modes:
 * <ul>
 * <li>{@code run}: compile the source on stdin and run its main method
 * <li>{@code build}: compile the source on stdin and write the classes to stdout; never runs them
 * <li>{@code call}: read built classes and an input from stdin, and write what handle(input) returns
 * </ul>
 *
 * <p>The first two bytes on stdout tell the worker how far this has got: STARTED, then READY or
 * REJECTED. Both are sent before any user code runs, so user code cannot fake them. After READY
 * this may share a JVM with user code, so nothing more it says is trusted: the worker relies on
 * the container's exit code and its own clock.
 */
public final class Runner {

    /** These must match the constants in the worker's Sandbox class. */
    private static final int STARTED = 'S';
    private static final int READY = 'C';
    private static final int REJECTED = 'R';
    private static final int HEAP_FULL = 121;

    /** A compiler message repeats the faulty line, which can be as long as the whole source. */
    private static final int MAX_LINE = 300;
    private static final int MAX_MESSAGES = 16_000;

    public static void main(String[] args) throws Throwable {
        tell(STARTED);
        switch (args[0]) {
            case "run" -> {
                Map<String, byte[]> classes = compile(System.in.readAllBytes());
                Method main = find(classes, "main", String[].class, void.class,
                        "Main must have a method: public static void main(String[] args)");
                tell(READY);
                invoke(main, new String[0]);
                // Returning lets the JVM wait for any threads the program started, as `java Main` would.
            }
            case "build" -> {
                Map<String, byte[]> classes = compile(System.in.readAllBytes());
                find(classes, "handle", String.class, String.class,
                        "Main must have a method: public static String handle(String input)");
                byte[] zip = zip(classes);
                tell(READY);
                System.out.write(zip);
                System.out.flush();
            }
            case "call" -> {
                DataInputStream in = new DataInputStream(System.in);
                Map<String, byte[]> classes = unzip(in.readNBytes(in.readInt()));
                String input = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                Method handle = find(classes, "handle", String.class, String.class, "This build has no handle method");
                PrintStream result = System.out;
                tell(READY);
                // Whatever the function prints is a log line, not its result.
                System.setOut(System.err);
                Object value = invoke(handle, input);
                result.write(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
                result.flush();
                System.err.flush();
                // An invocation ends when it returns, whatever threads it left behind.
                Runtime.getRuntime().halt(0);
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static Object invoke(Method method, Object argument) throws IllegalAccessException {
        try {
            return method.invoke(null, argument);
        } catch (InvocationTargetException e) {
            e.getCause().printStackTrace();
            boolean heapFull = e.getCause() instanceof OutOfMemoryError
                    && !String.valueOf(e.getCause().getMessage()).contains("native thread");
            System.exit(heapFull ? HEAP_FULL : 1);
            throw new AssertionError();
        }
    }

    // ---- Compiling, all in memory

    private static Map<String, byte[]> compile(byte[] source) {
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Main.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return new String(source, StandardCharsets.UTF_8);
            }
        };
        Map<String, ByteArrayOutputStream> output = new TreeMap<>();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        JavaFileManager files = new ForwardingJavaFileManager<JavaFileManager>(
                compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            @Override
            public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                    FileObject sibling) {
                return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + kind.extension), kind) {
                    @Override
                    public ByteArrayOutputStream openOutputStream() {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        output.put(className, bytes);
                        return bytes;
                    }
                };
            }
        };
        StringWriter messages = new StringWriter();
        if (!compiler.getTask(messages, files, null, List.of("-proc:none"), null, List.of(file)).call()) {
            reject(shorten(messages.toString()));
        }
        Map<String, byte[]> classes = new TreeMap<>();
        output.forEach((name, bytes) -> classes.put(name, bytes.toByteArray()));
        return classes;
    }

    /** Loading a class does not initialise it, so no user code runs here. */
    private static Method find(Map<String, byte[]> classes, String name, Class<?> parameter, Class<?> returns,
            String otherwise) {
        ClassLoader loader = new ClassLoader("user", ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> findClass(String className) throws ClassNotFoundException {
                byte[] bytes = classes.get(className);
                if (bytes == null) {
                    throw new ClassNotFoundException(className);
                }
                return defineClass(className, bytes, 0, bytes.length);
            }
        };
        Thread.currentThread().setContextClassLoader(loader);
        if (!classes.containsKey("Main")) {
            reject("The code must define a class named Main, outside any package.\n");
        }
        try {
            Method method = loader.loadClass("Main").getMethod(name, parameter);
            if (Modifier.isStatic(method.getModifiers()) && method.getReturnType() == returns) {
                method.setAccessible(true);
                return method;
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            // Reported below.
        }
        reject(otherwise + "\n");
        throw new AssertionError();
    }

    // ---- Classes as bytes

    private static byte[] zip(Map<String, byte[]> classes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> classes = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                classes.put(entry.getName(), zip.readAllBytes());
            }
        }
        return classes;
    }

    // ---- Talking to the worker

    private static void tell(int stage) {
        System.out.write(stage);
        System.out.flush();
    }

    private static void reject(String reason) {
        System.err.print(reason);
        System.err.flush();
        tell(REJECTED);
        System.exit(1);
    }

    private static String shorten(String messages) {
        StringBuilder text = new StringBuilder();
        for (String line : messages.lines().toList()) {
            if (text.length() > MAX_MESSAGES) {
                return text.append("(more messages left out)\n").toString();
            }
            text.append(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + " ..." : line).append('\n');
        }
        return text.toString();
    }
}
