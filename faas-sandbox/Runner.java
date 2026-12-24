import java.io.File;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * Compiles the source on stdin and runs its Main class.
 *
 * <p>The first two bytes on stdout tell the worker how far it has got: STARTED, then
 * COMPILED or REJECTED. Both are sent before any user code runs, so user code cannot fake
 * them. After COMPILED this shares a JVM with user code, so nothing more it says is trusted:
 * the worker relies on the container's exit code and its own clock.
 */
public final class Runner {

    /** These must match the constants in the worker's Sandbox class. */
    private static final int STARTED = 'S';
    private static final int COMPILED = 'C';
    private static final int REJECTED = 'R';
    private static final int HEAP_FULL = 121;

    /** A compiler message repeats the faulty line, which can be as long as the whole source. */
    private static final int MAX_LINE = 300;
    private static final int MAX_MESSAGES = 16_000;

    public static void main(String[] args) throws Throwable {
        tell(STARTED);
        String source = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        Path classes = Files.createTempDirectory("classes");

        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Main.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        StringWriter messages = new StringWriter();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        boolean compiled = compiler.getTask(messages, null, null,
                List.of("-proc:none", "-d", classes.toString()), null, List.of(file)).call();
        if (!compiled) {
            reject(shorten(messages.toString()));
        }
        if (!new File(classes.toFile(), "Main.class").exists()) {
            reject("The code must define a class named Main, outside any package.\n");
        }

        URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);
        Method main;
        try {
            // Does not initialise the class, so no user code runs yet.
            main = loader.loadClass("Main").getMethod("main", String[].class);
            main.setAccessible(true);
        } catch (NoSuchMethodException e) {
            reject("Main must have a method: public static void main(String[] args)\n");
            return;
        }
        if (!Modifier.isStatic(main.getModifiers())) {
            reject("The main method must be static.\n");
        }
        tell(COMPILED);
        try {
            main.invoke(null, (Object) new String[0]);
        } catch (InvocationTargetException e) {
            e.getCause().printStackTrace();
            boolean heapFull = e.getCause() instanceof OutOfMemoryError
                    && !String.valueOf(e.getCause().getMessage()).contains("native thread");
            System.exit(heapFull ? HEAP_FULL : 1);
        }
        // Returning lets the JVM wait for any threads the program started, as `java Main` would.
    }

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
