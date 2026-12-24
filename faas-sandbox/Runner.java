import java.io.File;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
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
 * Compiles the source on stdin and runs its Main class. This shares a JVM with user
 * code, so nothing it reports is trusted: the worker relies on the container's exit
 * code and its own clock. A job that fakes an exit code only mislabels itself.
 */
public final class Runner {

    /** Must match Sandbox.COMPILE_ERROR in the worker. */
    private static final int COMPILE_ERROR = 120;

    public static void main(String[] args) throws Throwable {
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
            System.err.print(messages);
            System.exit(COMPILE_ERROR);
        }
        if (!new File(classes.toFile(), "Main.class").exists()) {
            System.err.println("The code must define a class named Main, outside any package.");
            System.exit(COMPILE_ERROR);
        }

        URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);
        Method main;
        try {
            main = loader.loadClass("Main").getMethod("main", String[].class);
            main.setAccessible(true);
        } catch (NoSuchMethodException e) {
            System.err.println("Main must have a method: public static void main(String[] args)");
            System.exit(COMPILE_ERROR);
            return;
        }
        try {
            main.invoke(null, (Object) new String[0]);
        } catch (InvocationTargetException e) {
            e.getCause().printStackTrace();
            System.exit(1);
        }
        // Returning lets the JVM wait for any threads the program started, as `java Main` would.
    }
}
