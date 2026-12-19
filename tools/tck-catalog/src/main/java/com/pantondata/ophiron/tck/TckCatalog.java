package com.pantondata.ophiron.tck;

import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.json.bind.Jsonb;
import javax.json.bind.JsonbBuilder;
import javax.json.bind.JsonbConfig;
import org.talend.sdk.component.runtime.internationalization.ParameterBundle;
import org.talend.sdk.component.runtime.manager.ComponentFamilyMeta;
import org.talend.sdk.component.runtime.manager.ComponentManager;
import org.talend.sdk.component.runtime.manager.ContainerComponentRegistry;
import org.talend.sdk.component.runtime.manager.ParameterMeta;

/**
 * The build service's catalog of a Talend Component Kit plugin (part 8G): its components as the Component Kit runtime
 * sees them (kind, version, inputs and outputs, the settings tree with its metadata, English labels and help), the
 * libraries a job needs, and the .car's checksum. Talaxie Studio reads the same through its component server.
 *
 * <pre>
 *   java -cp ... com.pantondata.ophiron.tck.TckCatalog &lt;plugin.car&gt; &lt;unzipped .car's MAVEN-INF/repository&gt; &lt;runtime coordinates file&gt; &lt;out.json&gt;
 * </pre>
 */
public final class TckCatalog {
    public static void main(String[] a) throws Exception {
        Path car = Path.of(a[0]);
        Path repo = Path.of(a[1]);
        List<String> runtime = Files.readAllLines(Path.of(a[2])).stream().map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("#")).toList();
        Map<String, String> meta = carMetadata(car);
        String coords = meta.get("component_coordinates");
        String[] gav = coords.split(":");
        Path jar = repo.resolve(gav[0].replace('.', '/')).resolve(gav[1]).resolve(gav[2]).resolve(gav[1] + "-" + gav[2] + ".jar");

        System.setProperty("talend.component.manager.m2.repository", repo.toString());
        ComponentManager mgr = ComponentManager.instance();
        String id = mgr.addPlugin(jar.toString());
        var container = mgr.findPlugin(id).orElseThrow();
        ClassLoader loader = container.getLoader();
        ContainerComponentRegistry reg = container.get(ContainerComponentRegistry.class);

        List<Map<String, Object>> comps = new ArrayList<>();
        for (ComponentFamilyMeta fam : reg.getComponents().values()) {
            List<ComponentFamilyMeta.BaseMeta<?>> all = new ArrayList<>();
            all.addAll(fam.getPartitionMappers().values());
            all.addAll(fam.getProcessors().values());
            all.addAll(fam.getDriverRunners().values());
            for (ComponentFamilyMeta.BaseMeta<?> m : all) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("family", fam.getName());
                c.put("name", m.getName());
                c.put("kind", m instanceof ComponentFamilyMeta.PartitionMapperMeta ? "input" : m instanceof ComponentFamilyMeta.ProcessorMeta ? "processor" : "standalone");
                c.put("version", m.getVersion());
                c.put("icon", m.getIcon());
                var bundle = m.findBundle(loader, Locale.ENGLISH);
                bundle.displayName().ifPresent(v -> c.put("displayName", v));
                bundle.documentation().ifPresent(v -> c.put("documentation", v));
                c.put("categories", fam.getCategories());
                c.put("metadata", new TreeMap<>(m.getMetadata().entrySet().stream()
                        .collect(java.util.stream.Collectors.toMap(e -> e.getKey().toString(), e -> String.valueOf(e.getValue())))));
                if (m instanceof ComponentFamilyMeta.ProcessorMeta p) flows(p, c);
                else if (m instanceof ComponentFamilyMeta.PartitionMapperMeta) {
                    c.put("inputs", List.of());
                    c.put("outputs", List.of("__default__"));
                } else {
                    c.put("inputs", List.of());
                    c.put("outputs", List.of());
                }
                List<ParameterMeta> metas = m.getParameterMetas().get();
                List<Map<String, Object>> ps = params(metas, loader, null);
                for (int i = 0; i < metas.size(); i++) defaults(metas.get(i), ps.get(i), null, true);
                c.put("parameters", ps);
                comps.add(c);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("plugin", coords);
        out.put("container", id);
        out.put("car", car.getFileName().toString());
        out.put("carSha256", sha256(car));
        out.put("carBundler", meta.get("CarBundlerVersion"));
        out.put("runtime", runtime);
        List<String> libs = new ArrayList<>();
        libs.add(gav[0] + ":" + gav[1] + ":" + gav[2]);
        for (String d : dependencies(jar)) libs.add(d);
        out.put("libraries", libs);
        out.put("components", comps);
        try (Jsonb j = JsonbBuilder.create(new JsonbConfig().withFormatting(true))) {
            Files.writeString(Path.of(a[3]), j.toJson(out));
        }
        System.out.println(comps.size() + " components of " + coords);
    }

    /** A processor's inputs and outputs: its listener's @Input / @Output parameters (__default__ when unnamed). */
    static void flows(ComponentFamilyMeta.ProcessorMeta p, Map<String, Object> c) {
        List<String> in = new ArrayList<>();
        List<String> outs = new ArrayList<>();
        var listener = p.getListener();
        if (listener != null) {
            for (Parameter param : listener.getParameters()) {
                String input = null, output = null;
                for (Annotation an : param.getAnnotations()) {
                    String n = an.annotationType().getName();
                    String v = value(an);
                    if (n.equals("org.talend.sdk.component.api.processor.Input")) input = v;
                    if (n.equals("org.talend.sdk.component.api.processor.Output")) output = v;
                }
                if (output != null) outs.add(output);
                else if (input != null) in.add(input);
                else in.add("__default__");
            }
        }
        c.put("inputs", in);
        c.put("outputs", outs);
    }

    static String value(Annotation an) {
        try {
            Object v = an.annotationType().getMethod("value").invoke(an);
            return v == null || String.valueOf(v).isEmpty() ? "__default__" : String.valueOf(v);
        } catch (Exception e) {
            return "__default__";
        }
    }

    static List<Map<String, Object>> params(List<ParameterMeta> ps, ClassLoader loader, ParameterBundle parent) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ParameterMeta p : ps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", p.getPath());
            m.put("name", p.getName());
            m.put("type", p.getType().name());
            ParameterBundle b = null;
            try {
                b = p.findBundle(loader, Locale.ENGLISH);
            } catch (RuntimeException e) {
                // no bundle: no label
            }
            if (b != null) {
                final ParameterBundle bb = b;
                b.displayName(parent).ifPresent(v -> m.put("displayName", v));
                b.placeholder(parent).ifPresent(v -> { if (!v.isBlank()) m.put("placeholder", v); });
                b.documentation(parent).ifPresent(v -> { if (!v.isBlank()) m.put("documentation", v); });
                if (p.getProposals() != null && !p.getProposals().isEmpty()) {
                    Map<String, String> labels = new LinkedHashMap<>();
                    for (String v : p.getProposals()) labels.put(v, bb.enumDisplayName(parent, v).orElse(v));
                    m.put("proposals", labels);
                }
            } else if (p.getProposals() != null && !p.getProposals().isEmpty()) {
                Map<String, String> labels = new LinkedHashMap<>();
                for (String v : p.getProposals()) labels.put(v, v);
                m.put("proposals", labels);
            }
            m.put("metadata", new TreeMap<>(p.getMetadata()));
            if (p.getNestedParameters() != null && !p.getNestedParameters().isEmpty()) m.put("nested", params(p.getNestedParameters(), loader, b));
            out.add(m);
        }
        return out;
    }

    /**
     * Default values, as Studio's component server finds them: an instance of each settings class made with its no-argument
     * constructor, its fields read. A setting with a default in its metadata keeps that one.
     */
    static void defaults(ParameterMeta p, Map<String, Object> out, Object owner, boolean root) {
        Object value = null;
        try {
            if (root) {
                if (p.getJavaType() instanceof Class<?> cls && p.getType() == ParameterMeta.Type.OBJECT) value = newInstance(cls);
            } else if (owner != null) {
                java.lang.reflect.Field f = field(owner.getClass(), p.getName());
                if (f != null) {
                    f.setAccessible(true);
                    value = f.get(owner);
                }
            }
        } catch (Throwable e) {
            value = null;
        }
        switch (p.getType()) {
            case OBJECT -> {
                if (value == null && p.getJavaType() instanceof Class<?> cls) value = newInstance(cls);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> nested = (List<Map<String, Object>>) out.get("nested");
                if (nested != null) for (int i = 0; i < p.getNestedParameters().size(); i++) defaults(p.getNestedParameters().get(i), nested.get(i), value, false);
            }
            case STRING, NUMBER, BOOLEAN, ENUM -> {
                if (value != null && !out.containsKey("default")) out.put("default", value instanceof Enum<?> en ? en.name() : String.valueOf(value));
            }
            default -> {}
        }
    }

    static Object newInstance(Class<?> cls) {
        try {
            var c = cls.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (Throwable e) {
            return null;
        }
    }

    static java.lang.reflect.Field field(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                // the parent's
            }
        }
        return null;
    }

    static Map<String, String> carMetadata(Path car) throws Exception {
        try (ZipInputStream z = new ZipInputStream(Files.newInputStream(car))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (!e.getName().equals("TALEND-INF/metadata.properties")) continue;
                java.util.Properties p = new java.util.Properties();
                p.load(z);
                Map<String, String> m = new TreeMap<>();
                p.forEach((k, v) -> m.put(k.toString(), v.toString()));
                return m;
            }
        }
        throw new IllegalArgumentException(car + " has no TALEND-INF/metadata.properties");
    }

    /** The plugin's own libraries (TALEND-INF/dependencies.txt: group:artifact:type:version:scope). */
    static List<String> dependencies(Path jar) throws Exception {
        List<String> out = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(Files.newInputStream(jar))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (!e.getName().equals("TALEND-INF/dependencies.txt")) continue;
                for (String l : new String(z.readAllBytes()).split("\n")) {
                    String[] p = l.strip().split(":");
                    if (p.length >= 4) out.add(p[0] + ":" + p[1] + ":" + p[3]);
                }
            }
        }
        return out;
    }

    static String sha256(Path f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(f)) {
            d.update(in.readAllBytes());
        }
        return HexFormat.of().formatHex(d.digest());
    }
}
