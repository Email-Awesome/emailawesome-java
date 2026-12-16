package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Review hardening: the models' {@code of(Map)} factories stay non-public, the
 * module descriptor is not open and opens nothing unqualified, and the model package has no public
 * constructor taking a wire map.
 */
class PublicSurfaceHardeningTest {

  private static final String MODEL = "com.emailawesome.sdk.model";
  private static final String[] WIRE_MODELS = {
    "Validation", "BulkValidationResult", "RealtimeResult", "ValidationList",
    "ValidationListDetails", "ListExport", "AccountStatus", "Subscription"
  };

  private static ModuleDescriptor descriptor() throws Exception {
    final Path dir;
    try {
      dir = Path.of(Version.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    } catch (URISyntaxException e) {
      throw new AssertionError(e);
    }
    try (InputStream in = Files.newInputStream(dir.resolve("module-info.class"))) {
      return ModuleDescriptor.read(in);
    }
  }

  @Test
  void everyWireModelFactoryTakingAMapIsNonPublicAndNonProtected() throws Exception {
    final List<String> offenders = new ArrayList<>();
    for (final String name : WIRE_MODELS) {
      final Class<?> c = Class.forName(MODEL + "." + name);
      int found = 0;
      for (final Method m : c.getDeclaredMethods()) {
        if (m.getName().equals("of")
            && m.getParameterCount() == 1
            && Map.class.isAssignableFrom(m.getParameterTypes()[0])) {
          found++;
          if (Modifier.isPublic(m.getModifiers()) || Modifier.isProtected(m.getModifiers())) {
            offenders.add(name + "#of");
          }
        }
      }
      assertThat(found).as(name + " has an of(Map) factory").isEqualTo(1);
      for (final Constructor<?> k : c.getDeclaredConstructors()) {
        if (Modifier.isPublic(k.getModifiers()) || Modifier.isProtected(k.getModifiers())) {
          offenders.add(name + " constructor");
        }
      }
    }
    assertThat(offenders).isEmpty();
  }

  @Test
  void theModuleIsNotOpenAndOpensNothingUnqualified() throws Exception {
    final ModuleDescriptor md = descriptor();
    assertThat(md.isOpen()).isFalse();
    final List<String> unqualified =
        md.opens().stream()
            .filter(o -> !o.isQualified())
            .map(ModuleDescriptor.Opens::source)
            .collect(Collectors.toList());
    assertThat(unqualified).isEmpty();
  }

  @Test
  void theModuleExportsNothingQualifiedAndRequiresOnlyWhatItUses() throws Exception {
    final ModuleDescriptor md = descriptor();
    assertThat(md.exports().stream().filter(ModuleDescriptor.Exports::isQualified)).isEmpty();
    final Set<String> requires =
        md.requires().stream()
            .map(ModuleDescriptor.Requires::name)
            .collect(Collectors.toCollection(TreeSet::new));
    assertThat(requires)
        .isEqualTo(
            new TreeSet<>(
                Arrays.asList(
                    "java.base", "java.net.http", "com.fasterxml.jackson.databind")));
    assertThat(md.requires().stream().filter(r -> r.modifiers().contains(
        ModuleDescriptor.Requires.Modifier.TRANSITIVE))).isEmpty();
  }

  @Test
  void theInternalAndAccessClassesAreNotInAnExportedPackageAsPublic() throws Exception {
    final Class<?> access = Class.forName(MODEL + ".Access");
    assertThat(Modifier.isPublic(access.getModifiers())).isFalse();
    final Class<?> modelAccess = Class.forName("com.emailawesome.sdk.internal.ModelAccess");
    assertThat(md().exports().stream().map(ModuleDescriptor.Exports::source))
        .doesNotContain(modelAccess.getPackageName());
  }

  private static ModuleDescriptor md() throws Exception {
    return descriptor();
  }
}
