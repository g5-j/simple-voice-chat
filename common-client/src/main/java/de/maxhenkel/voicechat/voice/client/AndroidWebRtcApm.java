package de.maxhenkel.voicechat.voice.client;

import de.maxhenkel.voicechat.Voicechat;
import de.maxhenkel.voicechat.voice.client.microphone.AndroidMicrophone;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public final class AndroidWebRtcApm implements AutoCloseable {

    private static final int FRAME_SAMPLES = 480;
    private static volatile boolean loaded;
    private static volatile boolean loadAttempted;
    private long handle;

    private AndroidWebRtcApm(long handle) {
        this.handle = handle;
    }

    public static AndroidWebRtcApm create() {
        if (!loadNativeLibraries()) {
            return null;
        }
        try {
            long handle = nativeCreate();
            if (handle == 0L) {
                Voicechat.LOGGER.warn("WebRTC Audio Processing Module failed to initialize");
                return null;
            }
            Voicechat.LOGGER.info("Initialized WebRTC APM on Android (48 kHz, 10 ms frames, noise suppression enabled)");
            AndroidWebRtcApm instance = new AndroidWebRtcApm(handle);
            AndroidPlaybackCapture.start(instance);
            return instance;
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Failed to initialize WebRTC APM on Android", e);
            return null;
        }
    }

    private static synchronized boolean loadNativeLibraries() {
        if (loaded) {
            return true;
        }
        if (loadAttempted) {
            return false;
        }
        loadAttempted = true;

        if (!AndroidMicrophone.isAndroidRuntime()) {
            return false;
        }

        String arch = System.getProperty("os.arch", "").toLowerCase();
        if (!arch.equals("aarch64") && !arch.equals("arm64-v8a")) {
            Voicechat.LOGGER.warn("WebRTC APM native library is not packaged for Android architecture '{}'", arch);
            return false;
        }

        try {
            // Load the WebRTC dependency first so the JNI bridge can resolve its SONAME.
            System.load(extractLibrary("natives/android-aarch64/libwebrtc-audio-processing-3.so").getAbsolutePath());
            System.load(extractLibrary("natives/android-aarch64/libvoicechat_webrtc_apm.so").getAbsolutePath());
            loaded = true;
            return true;
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Failed to load Android WebRTC APM native libraries", e);
            return false;
        }
    }

    private static File extractLibrary(String resource) throws Exception {
        try (InputStream input = AndroidWebRtcApm.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Missing native resource: " + resource);
            }
            String name = resource.substring(resource.lastIndexOf('/') + 1);
            File file = File.createTempFile(name + "-", ".so");
            file.deleteOnExit();
            try (FileOutputStream output = new FileOutputStream(file)) {
                input.transferTo(output);
                output.getFD().sync();
            }
            if (!file.setReadable(true, true) || !file.setExecutable(true, true)) {
                throw new IllegalStateException("Could not set native library permissions: " + file);
            }
            return file;
        }
    }

    public synchronized boolean processCapture(short[] audio) {
        if (handle == 0L || audio == null || audio.length == 0 || audio.length % FRAME_SAMPLES != 0) {
            return false;
        }
        try {
            return nativeProcessCapture(handle, audio);
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("WebRTC APM capture processing failed", e);
            return false;
        }
    }

    public synchronized boolean processRender(short[] audio) {
        if (handle == 0L || audio == null || audio.length == 0 || audio.length % FRAME_SAMPLES != 0) {
            return false;
        }
        try {
            return nativeProcessRender(handle, audio);
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("WebRTC APM render processing failed", e);
            return false;
        }
    }

    public synchronized void enableEchoCancellation(boolean enabled) {
        if (handle != 0L) {
            nativeSetEchoCancellationEnabled(handle, enabled);
        }
    }

    @Override
    public synchronized void close() {
        if (handle == 0L) {
            return;
        }
        AndroidPlaybackCapture.stop(this);
        nativeDestroy(handle);
        handle = 0L;
    }

    private static native long nativeCreate();

    private static native boolean nativeProcessCapture(long handle, short[] audio);

    private static native boolean nativeProcessRender(long handle, short[] audio);

    private static native void nativeSetEchoCancellationEnabled(long handle, boolean enabled);

    private static native void nativeDestroy(long handle);
}
