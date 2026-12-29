// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.launch.platform.container.ContainerHandleVirtual;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.mixin.MixinEnvironment.Phase;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.IPropertyKey;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;

/**
 * Applies mixins with the game's own Mixin library, so that a test can run a hook where another mod hooks the same
 * method. One a JVM, as Mixin keeps its state in statics.
 */
public final class AppliedMixins {
    private static final Map<String, String> CONFIGS = new HashMap<>();
    private static final Set<String> PACKAGES = new HashSet<>();
    private final IMixinTransformer transformer;

    /** @param mixins class names; the order is that of the mods they stand for */
    public AppliedMixins(List<String> mixins) throws ReflectiveOperationException {
        System.setProperty("mixin.service", Service.class.getName());
        MixinBootstrap.init();
        transformer = Service.instance.factory().createTransformer();
        MixinExtrasBootstrap.init();
        for (String mixin : mixins) {
            int name = mixin.lastIndexOf('.') + 1;
            String config = mixin.substring(name) + ".json";
            CONFIGS.put(config, """
                    {"required": true, "minVersion": "0.8", "package": "%s", "compatibilityLevel": "JAVA_21",
                     "mixins": ["%s"], "injectors": {"defaultRequire": 1}}
                    """.formatted(mixin.substring(0, name - 1), mixin.substring(name)));
            PACKAGES.add(packageOf(mixin));
            Mixins.addConfiguration(config);
        }
        Method phase = MixinEnvironment.class.getDeclaredMethod("gotoPhase", Phase.class);
        phase.setAccessible(true);
        phase.invoke(null, Phase.INIT);
        phase.invoke(null, Phase.DEFAULT);
    }

    private static String packageOf(String name) {
        return name.substring(0, name.lastIndexOf('.'));
    }

    /** {@code name}'s bytes with its mixins in them; throws where one can't be applied. */
    public byte[] apply(String name) throws IOException {
        return transformer.transformClassBytes(name, name, Service.bytes(name));
    }

    /** {@code name} with its mixins, in a class loader of its own; everything it uses is shared with the test. */
    public Class<?> load(String name) throws ClassNotFoundException {
        return loader(name::equals, Set.of()).loadClass(name);
    }

    /**
     * A class loader with its own copy, mixins and all, of each class {@code own} names; the rest is shared, but for
     * {@code absent}, which aren't there.
     */
    public ClassLoader loader(Predicate<String> own, Set<String> absent) {
        return new ClassLoader(AppliedMixins.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String wanted, boolean resolve) throws ClassNotFoundException {
                if (absent.contains(wanted)) throw new ClassNotFoundException(wanted);
                synchronized (getClassLoadingLock(wanted)) {
                    if (!own.test(wanted)) return super.loadClass(wanted, resolve);
                    Class<?> loaded = findLoadedClass(wanted);
                    if (loaded != null) return loaded;
                    try {
                        // the interface of an accessor is a mixin itself, which Mixin won't transform
                        byte[] applied = PACKAGES.contains(packageOf(wanted)) ? Service.bytes(wanted) : apply(wanted);
                        return defineClass(wanted, applied, 0, applied.length);
                    } catch (IOException failure) {
                        throw new ClassNotFoundException(wanted, failure);
                    }
                }
            }
        };
    }

    /** Named in META-INF/services, as Mixin looks nowhere else for it. */
    public static final class Properties implements IGlobalPropertyService {
        private record Key(String name) implements IPropertyKey {
        }

        private final Map<IPropertyKey, Object> values = new HashMap<>();

        @Override
        public IPropertyKey resolveKey(String name) {
            return new Key(name);
        }

        @Override
        public <T> T getProperty(IPropertyKey key) {
            return getProperty(key, null);
        }

        @Override
        public void setProperty(IPropertyKey key, Object value) {
            values.put(key, value);
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> T getProperty(IPropertyKey key, T otherwise) {
            return (T) values.getOrDefault(key, otherwise);
        }

        @Override
        public String getPropertyString(IPropertyKey key, String otherwise) {
            return String.valueOf(this.<Object>getProperty(key, otherwise));
        }
    }

    /** Mixin's view of the test's class path. */
    public static final class Service extends MixinServiceAbstract implements IClassProvider, IClassBytecodeProvider {
        private static Service instance;

        public Service() {
            instance = this;
        }

        IMixinTransformerFactory factory() {
            return getInternal(IMixinTransformerFactory.class);
        }

        static byte[] bytes(String name) throws IOException {
            try (InputStream stream = resource(name.replace('.', '/') + ".class")) {
                if (stream == null) throw new IOException("no class " + name);
                return stream.readAllBytes();
            }
        }

        private static InputStream resource(String name) {
            return Service.class.getClassLoader().getResourceAsStream(name);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            String config = CONFIGS.get(name);
            return config == null ? resource(name)
                    : new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public ClassNode getClassNode(String name) throws IOException {
            return getClassNode(name, true);
        }

        @Override
        public ClassNode getClassNode(String name, boolean transformed) throws IOException {
            return getClassNode(name, transformed, 0);
        }

        @Override
        public ClassNode getClassNode(String name, boolean transformed, int flags) throws IOException {
            ClassNode node = new ClassNode();
            new ClassReader(bytes(name)).accept(node, flags);
            return node;
        }

        @Override
        public Class<?> findClass(String name) throws ClassNotFoundException {
            return findClass(name, true);
        }

        @Override
        public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
            return Class.forName(name, initialize, Service.class.getClassLoader());
        }

        @Override
        public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
            return findClass(name, initialize);
        }

        @SuppressWarnings("deprecation")
        @Override
        public URL[] getClassPath() {
            return new URL[0];
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public boolean isValid() {
            return true;
        }

        @Override
        public IClassProvider getClassProvider() {
            return this;
        }

        @Override
        public IClassBytecodeProvider getBytecodeProvider() {
            return this;
        }

        @Override
        public ITransformerProvider getTransformerProvider() {
            return null;
        }

        @Override
        public IClassTracker getClassTracker() {
            return null;
        }

        @Override
        public IMixinAuditTrail getAuditTrail() {
            return null;
        }

        @Override
        public Collection<String> getPlatformAgents() {
            return List.of();
        }

        @Override
        public IContainerHandle getPrimaryContainer() {
            return new ContainerHandleVirtual(getName());
        }

        @Override
        public CompatibilityLevel getMaxCompatibilityLevel() {
            return CompatibilityLevel.JAVA_21;
        }
    }
}
