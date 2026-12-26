package de.maxhenkel.voicechat.voice.client.microphone;

import de.maxhenkel.voicechat.Voicechat;
import de.maxhenkel.voicechat.voice.client.MicrophoneException;
import de.maxhenkel.voicechat.voice.common.AudioUtils;

import javax.annotation.Nullable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;

public class AndroidMicrophone implements Microphone {

    private static final int AUDIO_SOURCE_VOICE_COMMUNICATION = 7;
    private static final int CHANNEL_IN_MONO = 16;
    private static final int ENCODING_PCM_16BIT = 2;
    private static final int AUDIO_MODE_IN_COMMUNICATION = 3;
    private static final int AUDIO_STATE_INITIALIZED = 1;

    private static volatile AndroidMicrophone activeMicrophone;
    private static volatile boolean webRtcAecActive;

    private final int sampleRate;
    private final int frameSize;

    private Object audioRecord;
    private Object audioManager;
    private Object echoCanceler;
    private Object noiseSuppressor;
    private boolean aecAvailable;
    private boolean aecEnabled;
    private boolean noiseSuppressorAvailable;
    private boolean noiseSuppressorEnabled;
    private int previousAudioMode = -1;
    private boolean previousSpeakerphoneState;
    private boolean audioModeChanged;
    private boolean speakerphoneChanged;
    private boolean started;

    public AndroidMicrophone(int sampleRate, int frameSize) {
        this.sampleRate = sampleRate;
        this.frameSize = frameSize;
    }

    public static boolean isAndroidRuntime() {
        String runtimeName = System.getProperty("java.runtime.name", "").toLowerCase(java.util.Locale.ROOT);
        String vmName = System.getProperty("java.vm.name", "").toLowerCase(java.util.Locale.ROOT);
        if (runtimeName.contains("android") || vmName.contains("dalvik") || vmName.contains("art")) {
            return true;
        }

        ClassLoader[] loaders = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                AndroidMicrophone.class.getClassLoader(),
                ClassLoader.getSystemClassLoader(),
                null
        };
        for (ClassLoader loader : loaders) {
            try {
                Class.forName("android.media.AudioRecord", false, loader);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @Override
    public void open() throws MicrophoneException {
        if (isOpen()) {
            throw new MicrophoneException("Microphone already open");
        }
        try {
            enterCommunicationMode();

            Class<?> audioRecordClass = Class.forName("android.media.AudioRecord");
            Method getMinBufferSize = audioRecordClass.getMethod(
                    "getMinBufferSize", int.class, int.class, int.class
            );
            int minBufferSize = (Integer) getMinBufferSize.invoke(
                    null, sampleRate, CHANNEL_IN_MONO, ENCODING_PCM_16BIT
            );
            if (minBufferSize <= 0) {
                throw new IllegalStateException("Android rejected the microphone audio format: " + minBufferSize);
            }

            int bufferBytes = Math.max(minBufferSize * 2, frameSize * 2);
            Constructor<?> constructor = audioRecordClass.getConstructor(
                    int.class, int.class, int.class, int.class, int.class
            );
            audioRecord = constructor.newInstance(
                    AUDIO_SOURCE_VOICE_COMMUNICATION,
                    sampleRate,
                    CHANNEL_IN_MONO,
                    ENCODING_PCM_16BIT,
                    bufferBytes
            );

            int state = (Integer) audioRecordClass.getMethod("getState").invoke(audioRecord);
            if (state != AUDIO_STATE_INITIALIZED) {
                throw new IllegalStateException("Android AudioRecord failed to initialize");
            }

            int sessionId = (Integer) audioRecordClass.getMethod("getAudioSessionId").invoke(audioRecord);
            aecEnabled = enableEffect("android.media.audiofx.AcousticEchoCanceler", sessionId, true);
            noiseSuppressorEnabled = enableEffect("android.media.audiofx.NoiseSuppressor", sessionId, false);
            activeMicrophone = this;
            if (webRtcAecActive) {
                setHardwareAecEnabled(false);
            }

            Voicechat.LOGGER.info(
                    "Using Android VOICE_COMMUNICATION microphone (AEC available: {}, enabled: {}; NS available: {}, enabled: {})",
                    aecAvailable,
                    aecEnabled,
                    noiseSuppressorAvailable,
                    noiseSuppressorEnabled
            );
        } catch (Throwable e) {
            close();
            throw new MicrophoneException(new Exception("Failed to initialize Android communication microphone", unwrap(e)));
        }
    }

    private void enterCommunicationMode() throws Exception {
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object application = activityThread.getMethod("currentApplication").invoke(null);
        if (application == null) {
            throw new IllegalStateException("Android application context is unavailable");
        }

        audioManager = application.getClass()
                .getMethod("getSystemService", String.class)
                .invoke(application, "audio");
        if (audioManager == null) {
            throw new IllegalStateException("Android AudioManager is unavailable");
        }

        Class<?> managerClass = Class.forName("android.media.AudioManager");
        Method getMode = managerClass.getMethod("getMode");
        Method setMode = managerClass.getMethod("setMode", int.class);
        Method isSpeakerphoneOn = managerClass.getMethod("isSpeakerphoneOn");
        Method setSpeakerphoneOn = managerClass.getMethod("setSpeakerphoneOn", boolean.class);

        previousAudioMode = (Integer) getMode.invoke(audioManager);
        previousSpeakerphoneState = (Boolean) isSpeakerphoneOn.invoke(audioManager);

        setMode.invoke(audioManager, AUDIO_MODE_IN_COMMUNICATION);
        audioModeChanged = true;

        setSpeakerphoneOn.invoke(audioManager, true);
        speakerphoneChanged = true;
    }

    public static void setWebRtcAecActive(boolean enabled) {
        webRtcAecActive = enabled;
        AndroidMicrophone microphone = activeMicrophone;
        if (microphone != null) {
            microphone.setHardwareAecEnabled(!enabled);
        }
    }

    private void setHardwareAecEnabled(boolean enabled) {
        if (echoCanceler == null) {
            return;
        }
        try {
            echoCanceler.getClass().getMethod("setEnabled", boolean.class).invoke(echoCanceler, enabled);
            aecEnabled = (Boolean) echoCanceler.getClass().getMethod("getEnabled").invoke(echoCanceler);
            Voicechat.LOGGER.info("Android hardware AEC {}", aecEnabled ? "enabled" : "disabled");
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Failed to change Android hardware AEC state", unwrap(e));
        }
    }

    private boolean enableEffect(String className, int sessionId, boolean required) {
        boolean isAec = className.endsWith("AcousticEchoCanceler");
        try {
            Class<?> effectClass = Class.forName(className);
            boolean available = (Boolean) effectClass.getMethod("isAvailable").invoke(null);
            if (isAec) {
                aecAvailable = available;
            } else {
                noiseSuppressorAvailable = available;
            }
            if (!available) {
                return false;
            }

            Object effect = effectClass.getMethod("create", int.class).invoke(null, sessionId);
            if (effect == null) {
                return false;
            }

            if (isAec) {
                echoCanceler = effect;
            } else {
                noiseSuppressor = effect;
            }

            effectClass.getMethod("setEnabled", boolean.class).invoke(effect, true);
            return (Boolean) effectClass.getMethod("getEnabled").invoke(effect);
        } catch (Throwable e) {
            if (required) {
                Voicechat.LOGGER.warn("Failed to enable Android audio effect {}", className, unwrap(e));
            } else {
                Voicechat.LOGGER.debug("Android audio effect {} is unavailable", className);
            }
            return false;
        }
    }

    @Override
    public void start() {
        if (!isOpen() || started) {
            return;
        }
        try {
            audioRecord.getClass().getMethod("startRecording").invoke(audioRecord);
            started = true;
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to start Android microphone", unwrap(e));
        }
    }

    @Override
    public void stop() {
        if (!isOpen() || !started) {
            return;
        }
        try {
            audioRecord.getClass().getMethod("stop").invoke(audioRecord);
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Failed to stop Android microphone", unwrap(e));
        } finally {
            started = false;
        }
    }

    @Override
    public void close() {
        stop();
        releaseEffect(echoCanceler);
        releaseEffect(noiseSuppressor);
        echoCanceler = null;
        noiseSuppressor = null;
        aecAvailable = false;
        aecEnabled = false;
        noiseSuppressorAvailable = false;
        noiseSuppressorEnabled = false;

        if (audioRecord != null) {
            try {
                audioRecord.getClass().getMethod("release").invoke(audioRecord);
            } catch (Throwable e) {
                Voicechat.LOGGER.warn("Failed to release Android microphone", unwrap(e));
            }
            audioRecord = null;
        }

        if (activeMicrophone == this) {
            activeMicrophone = null;
        }
        restoreCommunicationMode();
    }

    private void restoreCommunicationMode() {
        if (audioManager == null) {
            return;
        }
        try {
            Class<?> managerClass = Class.forName("android.media.AudioManager");
            if (speakerphoneChanged) {
                managerClass.getMethod("setSpeakerphoneOn", boolean.class)
                        .invoke(audioManager, previousSpeakerphoneState);
            }
            if (audioModeChanged) {
                int currentMode = (Integer) managerClass.getMethod("getMode").invoke(audioManager);
                if (currentMode == AUDIO_MODE_IN_COMMUNICATION) {
                    managerClass.getMethod("setMode", int.class).invoke(audioManager, previousAudioMode);
                }
            }
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Failed to restore Android audio mode", unwrap(e));
        } finally {
            audioManager = null;
            audioModeChanged = false;
            speakerphoneChanged = false;
            previousAudioMode = -1;
        }
    }

    private static void releaseEffect(@Nullable Object effect) {
        if (effect == null) {
            return;
        }
        try {
            effect.getClass().getMethod("release").invoke(effect);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean isOpen() {
        return audioRecord != null;
    }

    @Override
    public boolean isStarted() {
        return started;
    }

    @Nullable
    @Override
    public String getDeviceName() {
        return "Android communication microphone";
    }

    @Override
    public boolean isDisconnected() {
        return !isOpen();
    }

    @Override
    public int available() {
        return isOpen() && started ? frameSize : 0;
    }

    @Override
    public short[] read() {
        if (!isOpen() || !started) {
            throw new IllegalStateException("Android microphone is not recording");
        }

        byte[] bytes = new byte[frameSize * 2];
        int offset = 0;
        try {
            Method read = audioRecord.getClass().getMethod("read", byte[].class, int.class, int.class);
            while (offset < bytes.length) {
                int count = (Integer) read.invoke(audioRecord, bytes, offset, bytes.length - offset);
                if (count <= 0) {
                    throw new IllegalStateException("Android AudioRecord returned " + count);
                }
                offset += count;
            }
            if ((offset & 1) != 0) {
                bytes = Arrays.copyOf(bytes, offset - 1);
            }
            return AudioUtils.bytesToShorts(bytes);
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to read Android microphone", unwrap(e));
        }
    }

    private static Throwable unwrap(Throwable throwable) {
        if (throwable instanceof java.lang.reflect.InvocationTargetException
                && ((java.lang.reflect.InvocationTargetException) throwable).getCause() != null) {
            return ((java.lang.reflect.InvocationTargetException) throwable).getCause();
        }
        return throwable;
    }
}
