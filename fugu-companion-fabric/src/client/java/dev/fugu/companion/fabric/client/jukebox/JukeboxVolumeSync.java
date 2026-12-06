package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.fabric.jukebox.JukeboxVolumeController;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;

/**
 * Bridges {@link JukeboxVolumeController} with Minecraft 26.2 native {@link OptionInstance} sliders
 * injected into SoundOptionsScreen, JukeboxSettingsScreen, volume keybindings, and OpenAL gains (JB-10).
 */
public final class JukeboxVolumeSync {
    private static final String OWN_OPTION_KEY = "options.fugu-companion.jukebox_own_volume";
    private static final String OTHERS_OPTION_KEY = "options.fugu-companion.jukebox_others_volume";

    @FunctionalInterface
    public interface UiOptionSink {
        void apply(double ownVolume, double othersVolume);
    }

    private static volatile boolean syncingOptions;
    private static volatile JukeboxVolumeController boundController;
    private static final AtomicBoolean uiSyncPending = new AtomicBoolean(false);
    private static volatile Consumer<Runnable> deferredExecutorOverride;
    private static volatile UiOptionSink optionSinkOverride;

    /** Lazy holder avoids loading Minecraft OptionInstance/Component classes during headless unit tests. */
    private static final class OptionHolder {
        private static final OptionInstance<Double> OWN_OPTION =
                new OptionInstance<>(
                        OWN_OPTION_KEY,
                        OptionInstance.noTooltip(),
                        OptionHolder::formatVolumeCaption,
                        OptionInstance.UnitDouble.INSTANCE,
                        PlayerJukeboxSettings.DEFAULT_OWN_VOLUME,
                        value -> onOptionSliderChanged(true, value));

        private static final OptionInstance<Double> OTHERS_OPTION =
                new OptionInstance<>(
                        OTHERS_OPTION_KEY,
                        OptionInstance.noTooltip(),
                        OptionHolder::formatVolumeCaption,
                        OptionInstance.UnitDouble.INSTANCE,
                        PlayerJukeboxSettings.DEFAULT_OTHERS_VOLUME,
                        value -> onOptionSliderChanged(false, value));

        private static Component formatVolumeCaption(Component caption, Double value) {
            double v = value == null || !Double.isFinite(value) ? 0.0 : Math.max(0.0, Math.min(1.0, value));
            Component valueLabel =
                    v <= 0.0001
                            ? Component.translatable("options.off")
                            : Component.literal(Math.round(v * 100.0) + "%");
            return Options.genericValueLabel(caption, valueLabel);
        }
    }

    private JukeboxVolumeSync() {}

    public static void bind(JukeboxVolumeController controller, Runnable onAudioGainChanged) {
        boundController = controller;
        if (optionSinkOverride == null && deferredExecutorOverride == null) {
            controller.setSender(JukeboxNetworking::sendVolumeUpdate);
        }
        controller.addListener(
                (own, others, fromServer) -> {
                    scheduleOptionSync();
                    if (onAudioGainChanged != null) {
                        onAudioGainChanged.run();
                    }
                });
        scheduleOptionSync();
    }

    /** Test hook for deterministic deferred UI-thread execution in headless unit tests. */
    public static void setTestHooks(Consumer<Runnable> deferredExecutor, UiOptionSink optionSink) {
        deferredExecutorOverride = deferredExecutor;
        optionSinkOverride = optionSink;
        uiSyncPending.set(false);
    }

    public static OptionInstance<Double> ownVolumeOption() {
        return OptionHolder.OWN_OPTION;
    }

    public static OptionInstance<Double> othersVolumeOption() {
        return OptionHolder.OTHERS_OPTION;
    }

    public static double ownVolume() {
        JukeboxVolumeController c = boundController;
        return c != null ? c.ownVolume() : OptionHolder.OWN_OPTION.get();
    }

    public static double othersVolume() {
        JukeboxVolumeController c = boundController;
        return c != null ? c.othersVolume() : OptionHolder.OTHERS_OPTION.get();
    }

    public static void setOwnVolumeFromUi(double value) {
        JukeboxVolumeController c = boundController;
        if (c != null) {
            c.setLocalOwnVolume(value, System.currentTimeMillis());
        }
    }

    public static void setOthersVolumeFromUi(double value) {
        JukeboxVolumeController c = boundController;
        if (c != null) {
            c.setLocalOthersVolume(value, System.currentTimeMillis());
        }
    }

    public static void adjustOwnVolume(double delta) {
        JukeboxVolumeController c = boundController;
        if (c != null) {
            c.adjustOwnVolume(delta, System.currentTimeMillis());
        }
    }

    public static void tickFlush() {
        JukeboxVolumeController c = boundController;
        if (c != null) {
            c.tickFlush(System.currentTimeMillis());
        }
    }

    public static void forceFlush() {
        JukeboxVolumeController c = boundController;
        if (c != null) {
            c.forceFlush(System.currentTimeMillis());
        }
    }

    private static void onOptionSliderChanged(boolean isOwn, Double rawValue) {
        if (syncingOptions || rawValue == null || !Double.isFinite(rawValue)) {
            return;
        }
        JukeboxVolumeController c = boundController;
        if (c == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (isOwn) {
            c.setLocalOwnVolume(rawValue, now);
        } else {
            c.setLocalOthersVolume(rawValue, now);
        }
    }

    private static void scheduleOptionSync() {
        Consumer<Runnable> testExec = deferredExecutorOverride;
        if (testExec != null) {
            if (uiSyncPending.compareAndSet(false, true)) {
                try {
                    testExec.accept(JukeboxVolumeSync::flushOptionsFromController);
                } catch (RuntimeException ex) {
                    uiSyncPending.set(false);
                    throw ex;
                }
            }
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.isSameThread()) {
            flushOptionsFromController();
            return;
        }
        if (!uiSyncPending.compareAndSet(false, true)) {
            return;
        }
        try {
            client.execute(JukeboxVolumeSync::flushOptionsFromController);
        } catch (RuntimeException ex) {
            uiSyncPending.set(false);
            throw ex;
        }
    }

    private static void flushOptionsFromController() {
        uiSyncPending.set(false);
        JukeboxVolumeController c = boundController;
        if (c == null) {
            return;
        }
        double own = c.ownVolume();
        double others = c.othersVolume();
        syncingOptions = true;
        try {
            UiOptionSink customSink = optionSinkOverride;
            if (customSink != null) {
                customSink.apply(own, others);
                return;
            }
            if (Minecraft.getInstance() == null) {
                return;
            }
            if (Math.abs(OptionHolder.OWN_OPTION.get() - own) > 1e-6) {
                OptionHolder.OWN_OPTION.set(own);
            }
            if (Math.abs(OptionHolder.OTHERS_OPTION.get() - others) > 1e-6) {
                OptionHolder.OTHERS_OPTION.set(others);
            }
        } finally {
            syncingOptions = false;
        }
    }

}
