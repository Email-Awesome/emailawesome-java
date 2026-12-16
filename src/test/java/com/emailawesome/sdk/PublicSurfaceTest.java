package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The exported public surface is sealed. Only {@code com.emailawesome.sdk},
 * {@code .model} and {@code .errors} are exported from a module descriptor, no public type there
 * exposes {@code fromWire}, and no public signature there mentions an {@code internal} type.
 */
class PublicSurfaceTest {

  private static final String ROOT = "com.emailawesome.sdk";
  private static final String INTERNAL = ROOT + ".internal";
  private static final Set<String> EXPORTED =
      new TreeSet<>(Arrays.asList(ROOT, ROOT + ".model", ROOT + ".errors"));

  private static Path classesDir() throws URISyntaxException {
    return Path.of(Version.class.getProtectionDomain().getCodeSource().getLocation().toURI());
  }

  /** Every public class (including nested) in the exported packages, from the compiled output. */
  private static List<Class<?>> exportedClasses() throws Exception {
    final Path dir = classesDir();
    final List<Class<?>> out = new ArrayList<>();
    try (Stream<Path> files = Files.walk(dir)) {
      for (Path f : files.filter(p -> p.toString().endsWith(".class")).collect(Collectors.toList())) {
        final String rel = dir.relativize(f).toString().replace('/', '.').replace('\\', '.');
        final String name = rel.substring(0, rel.length() - ".class".length());
        if (name.equals("module-info") || name.endsWith("package-info")) {
          continue;
        }
        final int dot = name.lastIndexOf('.');
        final String pkg = dot < 0 ? "" : name.substring(0, dot);
        if (!EXPORTED.contains(pkg)) {
          continue;
        }
        final Class<?> c = Class.forName(name, false, PublicSurfaceTest.class.getClassLoader());
        if (Modifier.isPublic(c.getModifiers())) {
          out.add(c);
        }
      }
    }
    return out;
  }

  private static boolean visible(int modifiers) {
    return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
  }

  private static void collect(Type t, Set<String> names) {
    if (t instanceof Class) {
      Class<?> c = (Class<?>) t;
      while (c.isArray()) {
        c = c.getComponentType();
      }
      names.add(c.getName());
    } else if (t instanceof ParameterizedType) {
      final ParameterizedType p = (ParameterizedType) t;
      collect(p.getRawType(), names);
      for (Type a : p.getActualTypeArguments()) {
        collect(a, names);
      }
    } else if (t instanceof GenericArrayType) {
      collect(((GenericArrayType) t).getGenericComponentType(), names);
    } else if (t instanceof WildcardType) {
      final WildcardType w = (WildcardType) t;
      for (Type b : w.getUpperBounds()) {
        collect(b, names);
      }
      for (Type b : w.getLowerBounds()) {
        collect(b, names);
      }
    } else if (t instanceof TypeVariable) {
      for (Type b : ((TypeVariable<?>) t).getBounds()) {
        collect(b, names);
      }
    }
  }

  @Test
  void exportedClassesAreFoundSoTheScanIsNotVacuous() throws Exception {
    final List<String> names =
        exportedClasses().stream().map(Class::getName).collect(Collectors.toList());
    assertThat(names)
        .contains(
            ROOT + ".EmailAwesomeClient",
            ROOT + ".model.BulkValidationResult",
            ROOT + ".errors.ApiException");
  }

  @Test
  void noPublicOrProtectedFromWireInExportedPackages() throws Exception {
    final List<String> offenders = new ArrayList<>();
    for (Class<?> c : exportedClasses()) {
      for (Method m : c.getDeclaredMethods()) {
        if (m.getName().equals("fromWire") && visible(m.getModifiers())) {
          offenders.add(c.getName() + "#" + m.getName());
        }
      }
    }
    assertThat(offenders).as("public/protected fromWire in exported packages").isEmpty();
  }

  @Test
  void noPublicSignatureMentionsAnInternalType() throws Exception {
    final List<String> offenders = new ArrayList<>();
    for (Class<?> c : exportedClasses()) {
      final Set<String> names = new TreeSet<>();
      if (c.getGenericSuperclass() != null) {
        collect(c.getGenericSuperclass(), names);
      }
      for (Type i : c.getGenericInterfaces()) {
        collect(i, names);
      }
      for (Field f : c.getDeclaredFields()) {
        if (visible(f.getModifiers())) {
          collect(f.getGenericType(), names);
        }
      }
      for (Constructor<?> k : c.getDeclaredConstructors()) {
        if (visible(k.getModifiers())) {
          Arrays.stream(k.getGenericParameterTypes()).forEach(t -> collect(t, names));
          Arrays.stream(k.getGenericExceptionTypes()).forEach(t -> collect(t, names));
        }
      }
      for (Method m : c.getDeclaredMethods()) {
        if (visible(m.getModifiers()) && !m.isSynthetic()) {
          collect(m.getGenericReturnType(), names);
          Arrays.stream(m.getGenericParameterTypes()).forEach(t -> collect(t, names));
          Arrays.stream(m.getGenericExceptionTypes()).forEach(t -> collect(t, names));
        }
      }
      for (String n : names) {
        if (n.startsWith(INTERNAL + ".")) {
          offenders.add(c.getName() + " -> " + n);
        }
      }
    }
    assertThat(offenders).as("exported signatures mentioning internal types").isEmpty();
  }

  @Test
  void moduleDescriptorExportsExactlyTheThreePublicPackages() throws Exception {
    final Path descriptor = classesDir().resolve("module-info.class");
    assertThat(descriptor).as("module-info.class in the main build output").exists();
    try (InputStream in = Files.newInputStream(descriptor)) {
      final ModuleDescriptor md = ModuleDescriptor.read(in);
      final Set<String> exports =
          md.exports().stream()
              .map(ModuleDescriptor.Exports::source)
              .collect(Collectors.toCollection(TreeSet::new));
      assertThat(md.name()).isEqualTo(ROOT);
      assertThat(md.isAutomatic()).isFalse();
      assertThat(exports).isEqualTo(EXPORTED);
      assertThat(exports).doesNotContain(INTERNAL);
      // Nothing may open the internal package to reflection either, except via qualified targets.
      assertThat(md.opens().stream().map(ModuleDescriptor.Opens::source))
          .doesNotContain(INTERNAL);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }
}
