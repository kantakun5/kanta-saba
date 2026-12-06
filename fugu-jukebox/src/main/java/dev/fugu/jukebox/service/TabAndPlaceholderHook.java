package dev.fugu.jukebox.service;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Zero-compile-dependency PlaceholderAPI expansion hook.
 * Uses Java 25's standard java.lang.classfile API + reflection to synthesize and register a
 * PlaceholderExpansion subclass ONLY when PlaceholderAPI is installed at runtime.
 * Gracefully no-ops when PlaceholderAPI is absent.
 *
 * Exposes:
 * - %fugujukebox_listening%
 * - %fugujukebox_track%
 * - %fugujukebox_artist%
 * - %fugujukebox_owner%
 * - %fugujukebox_tab_badge%
 */
public final class TabAndPlaceholderHook {
    private static volatile ListeningRosterService activeRoster;
    private static volatile String activeVersion = "0.1.0";

    private final Plugin plugin;
    private final ListeningRosterService rosterService;
    private final Logger logger;
    private Object registeredExpansion;

    public TabAndPlaceholderHook(Plugin plugin, ListeningRosterService rosterService, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.rosterService = Objects.requireNonNull(rosterService, "rosterService");
        this.logger = logger;
    }

    public boolean registerIfAvailable() {
        activeRoster = rosterService;
        activeVersion = plugin.getPluginMeta().getVersion();
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) {
            if (logger != null) {
                logger.info("PlaceholderAPI absent - %fugujukebox_*% expansion skipped");
            }
            return false;
        }
        try {
            Class<?> papiBase = Class.forName("me.clip.placeholderapi.expansion.PlaceholderExpansion");
            byte[] bytecode = buildExpansionBytecode();
            BridgeClassLoader cl = new BridgeClassLoader(
                    TabAndPlaceholderHook.class.getClassLoader(),
                    papiBase.getClassLoader()
            );
            Class<?> generated = cl.define("dev.fugu.jukebox.service.FuguJukeboxPapiExpansion", bytecode);
            Object instance = generated.getDeclaredConstructor().newInstance();
            Method registerMethod = papiBase.getMethod("register");
            boolean ok = Boolean.TRUE.equals(registerMethod.invoke(instance));
            if (ok) {
                registeredExpansion = instance;
            }
            if (logger != null) {
                logger.info("PlaceholderAPI expansion fugujukebox registered=" + ok);
            }
            return ok;
        } catch (Throwable t) {
            if (logger != null) {
                logger.warning("PlaceholderAPI expansion registration skipped: " + t.getClass().getSimpleName());
            }
            return false;
        }
    }

    public void unregister() {
        Object exp = registeredExpansion;
        registeredExpansion = null;
        activeRoster = null;
        if (exp == null) {
            return;
        }
        try {
            Method unregisterMethod = exp.getClass().getMethod("unregister");
            unregisterMethod.invoke(exp);
        } catch (Throwable ignored) {
        }
    }

    public static String activeVersion() {
        return activeVersion;
    }

    public static String resolveRequest(OfflinePlayer player, String params) {
        ListeningRosterService r = activeRoster;
        if (r == null || player == null || params == null) {
            return "";
        }
        return r.resolvePlaceholder(player.getUniqueId(), params);
    }

    static byte[] buildExpansionBytecode() {
        ClassDesc thisDesc = ClassDesc.of("dev.fugu.jukebox.service.FuguJukeboxPapiExpansion");
        ClassDesc superDesc = ClassDesc.of("me.clip.placeholderapi.expansion.PlaceholderExpansion");
        ClassDesc hookDesc = ClassDesc.of(TabAndPlaceholderHook.class.getName());
        ClassDesc strDesc = ConstantDescs.CD_String;
        ClassDesc offlinePlayerDesc = ClassDesc.of("org.bukkit.OfflinePlayer");
        ClassDesc playerDesc = ClassDesc.of("org.bukkit.entity.Player");

        MethodTypeDesc retStr = MethodTypeDesc.of(strDesc);
        MethodTypeDesc retBool = MethodTypeDesc.of(ConstantDescs.CD_boolean);
        MethodTypeDesc reqOffline = MethodTypeDesc.of(strDesc, offlinePlayerDesc, strDesc);
        MethodTypeDesc reqPlayer = MethodTypeDesc.of(strDesc, playerDesc, strDesc);

        return ClassFile.of().build(thisDesc, cb -> {
            cb.withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL);
            cb.withSuperclass(superDesc);

            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, cob -> {
                cob.aload(0);
                cob.invokespecial(superDesc, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                cob.return_();
            });

            cb.withMethodBody("getIdentifier", retStr, ClassFile.ACC_PUBLIC, cob -> {
                cob.ldc("fugujukebox");
                cob.areturn();
            });

            cb.withMethodBody("getAuthor", retStr, ClassFile.ACC_PUBLIC, cob -> {
                cob.ldc("Fugu");
                cob.areturn();
            });

            cb.withMethodBody("getVersion", retStr, ClassFile.ACC_PUBLIC, cob -> {
                cob.invokestatic(hookDesc, "activeVersion", retStr);
                cob.areturn();
            });

            cb.withMethodBody("persist", retBool, ClassFile.ACC_PUBLIC, cob -> {
                cob.iconst_1();
                cob.ireturn();
            });

            cb.withMethodBody("onRequest", reqOffline, ClassFile.ACC_PUBLIC, cob -> {
                cob.aload(1);
                cob.aload(2);
                cob.invokestatic(hookDesc, "resolveRequest", reqOffline);
                cob.areturn();
            });

            cb.withMethodBody("onPlaceholderRequest", reqPlayer, ClassFile.ACC_PUBLIC, cob -> {
                cob.aload(1);
                cob.aload(2);
                cob.invokestatic(hookDesc, "resolveRequest", reqOffline);
                cob.areturn();
            });
        });
    }

    private static final class BridgeClassLoader extends ClassLoader {
        private final ClassLoader papiLoader;

        BridgeClassLoader(ClassLoader pluginLoader, ClassLoader papiLoader) {
            super(pluginLoader);
            this.papiLoader = papiLoader;
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (papiLoader != null) {
                return papiLoader.loadClass(name);
            }
            throw new ClassNotFoundException(name);
        }
    }
}
