package com.example.faas;

import javax.tools.*;
import java.io.*;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;

public class JavaExecutor {

    public static void run(String code) {
        try {
            Path dir = Files.createTempDirectory("faas");
            Path file = dir.resolve("Main.java");
            Files.writeString(file, code);

            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            compiler.run(null, null, null, file.toString());

            URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()});
            Class<?> cls = loader.loadClass("Main");
            Method m = cls.getMethod("main", String[].class);
            m.invoke(null, (Object) new String[]{});

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
