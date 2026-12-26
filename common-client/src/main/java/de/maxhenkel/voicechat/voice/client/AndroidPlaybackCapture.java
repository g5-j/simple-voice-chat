package de.maxhenkel.voicechat.voice.client;

import de.maxhenkel.voicechat.Voicechat;
import de.maxhenkel.voicechat.voice.client.microphone.AndroidMicrophone;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;

final class AndroidPlaybackCapture {

    private static volatile AndroidPlaybackCapture active;
    private static volatile boolean permissionRequested;

    private final AndroidWebRtcApm apm;
    private Object projection;
    private Object audioRecord;
    private Object launcher;
    private volatile boolean running;
    private Thread captureThread;

    private AndroidPlaybackCapture(AndroidWebRtcApm apm) {
        this.apm = apm;
    }

    static synchronized void start(AndroidWebRtcApm apm) {
        if (active != null || permissionRequested) {
            return;
        }
        permissionRequested = true;

        Object activity = findLauncherActivity();
        if (activity == null) {
            Voicechat.LOGGER.warn("WebRTC AEC3 render capture unavailable: Zalith Launcher activity was not found");
            return;
        }
        if (!supportsMediaProjectionForegroundService(activity)) {
            Voicechat.LOGGER.warn("WebRTC AEC3 render capture unavailable: this launcher does not declare the Android mediaProjection foreground-service type; Android hardware AEC remains active");
            return;
        }

        try {
            Method runOnUiThread = activity.getClass().getMethod("runOnUiThread", Runnable.class);
            runOnUiThread.invoke(activity, (Runnable) () -> requestProjectionPermission(activity, apm));
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Could not request Android playback-capture permission", unwrap(e));
        }
    }


    private static boolean supportsMediaProjectionForegroundService(Object activity) {
        try {
            String packageName = (String) activity.getClass().getMethod("getPackageName").invoke(activity);
            Object packageManager = activity.getClass().getMethod("getPackageManager").invoke(activity);
            Object applicationInfo = packageManager.getClass()
                    .getMethod("getApplicationInfo", String.class, int.class)
                    .invoke(packageManager, packageName, 0);
            int targetSdk = applicationInfo.getClass().getField("targetSdkVersion").getInt(applicationInfo);
            if (targetSdk < 34) {
                return true;
            }

            int permission = (Integer) activity.getClass()
                    .getMethod("checkSelfPermission", String.class)
                    .invoke(activity, "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION");
            if (permission != 0) {
                return false;
            }

            Object packageInfo = packageManager.getClass()
                    .getMethod("getPackageInfo", String.class, int.class)
                    .invoke(packageManager, packageName, 4); // GET_SERVICES
            Object[] services = (Object[]) packageInfo.getClass().getField("services").get(packageInfo);
            if (services == null) {
                return false;
            }
            for (Object service : services) {
                int types = service.getClass().getField("foregroundServiceType").getInt(service);
                if ((types & 32) != 0) { // FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    return true;
                }
            }
            return false;
        } catch (Throwable e) {
            Voicechat.LOGGER.debug("Could not verify launcher MediaProjection foreground-service support", unwrap(e));
            return false;
        }
    }

    private static Object findLauncherActivity() {
        try {
            Class<?> contexts = Class.forName("com.movtery.zalithlauncher.context.ContextsKt");
            Object context = contexts.getMethod("getGlobalContext").invoke(null);
            Class<?> activityClass = Class.forName("android.app.Activity");
            Class<?> wrapperClass = Class.forName("android.content.ContextWrapper");

            while (context != null && !activityClass.isInstance(context)) {
                if (!wrapperClass.isInstance(context)) {
                    return null;
                }
                context = wrapperClass.getMethod("getBaseContext").invoke(context);
            }
            return context;
        } catch (Throwable e) {
            Voicechat.LOGGER.debug("Unable to locate Zalith Launcher activity for playback capture", unwrap(e));
            return null;
        }
    }

    private static void requestProjectionPermission(Object activity, AndroidWebRtcApm apm) {
        try {
            Object registry = activity.getClass().getMethod("getActivityResultRegistry").invoke(activity);
            ClassLoader loader = activity.getClass().getClassLoader();
            Class<?> contractClass = Class.forName(
                    "androidx.activity.result.contract.ActivityResultContracts$StartActivityForResult",
                    true, loader
            );
            Object contract = contractClass.getConstructor().newInstance();
            Class<?> callbackClass = Class.forName("androidx.activity.result.ActivityResultCallback", true, loader);

            AndroidPlaybackCapture capture = new AndroidPlaybackCapture(apm);
            Object callback = Proxy.newProxyInstance(
                    callbackClass.getClassLoader(),
                    new Class<?>[]{callbackClass},
                    new ResultCallback(capture)
            );

            Class<?> registryClass = Class.forName("androidx.activity.result.ActivityResultRegistry", true, loader);
            Method register = registryClass.getMethod(
                    "register",
                    String.class,
                    Class.forName("androidx.activity.result.contract.ActivityResultContract", true, loader),
                    callbackClass
            );

            String key = "simple_voice_chat_playback_capture_" + Integer.toHexString(System.identityHashCode(apm));
            capture.launcher = register.invoke(registry, key, contract, callback);

            Object manager = activity.getClass().getMethod("getSystemService", String.class)
                    .invoke(activity, "media_projection");
            Object intent = manager.getClass().getMethod("createScreenCaptureIntent").invoke(manager);

            Class<?> launcherClass = Class.forName("androidx.activity.result.ActivityResultLauncher", true, loader);
            Method launch = launcherClass.getMethod("launch", Object.class);

            active = capture;
            launch.invoke(capture.launcher, intent);
            Voicechat.LOGGER.info("Requested Android playback-capture permission for WebRTC AEC3");
        } catch (Throwable e) {
            permissionRequested = false;
            Voicechat.LOGGER.warn("Failed to start Android playback-capture permission flow", unwrap(e));
        }
    }

    private static final class ResultCallback implements InvocationHandler {
        private final AndroidPlaybackCapture capture;

        private ResultCallback(AndroidPlaybackCapture capture) {
            this.capture = capture;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("onActivityResult") && args != null && args.length == 1) {
                capture.onPermissionResult(args[0]);
                return null;
            }
            if (method.getName().equals("toString")) {
                return "SimpleVoiceChatPlaybackCaptureCallback";
            }
            if (method.getName().equals("hashCode")) {
                return System.identityHashCode(proxy);
            }
            if (method.getName().equals("equals")) {
                return proxy == (args == null ? null : args[0]);
            }
            return null;
        }
    }

    private void onPermissionResult(Object result) {
        try {
            int resultCode = (Integer) result.getClass().getMethod("getResultCode").invoke(result);
            Object data = result.getClass().getMethod("getData").invoke(result);
            if (resultCode != -1 || data == null) {
                Voicechat.LOGGER.warn("Android playback-capture permission was denied; using the Android hardware AEC path");
                stop();
                return;
            }

            Object activity = findLauncherActivity();
            if (activity == null) {
                throw new IllegalStateException("Zalith Launcher activity is no longer available");
            }

            Object manager = activity.getClass().getMethod("getSystemService", String.class)
                    .invoke(activity, "media_projection");
            Class<?> intentClass = Class.forName("android.content.Intent");
            projection = manager.getClass()
                    .getMethod("getMediaProjection", int.class, intentClass)
                    .invoke(manager, resultCode, data);

            startAudioRecord();
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Could not initialize Android playback capture; hardware AEC remains available", unwrap(e));
            stop();
        }
    }

    private void startAudioRecord() throws Exception {
        ClassLoader loader = projection.getClass().getClassLoader();
        Class<?> projectionClass = projection.getClass();

        Class<?> configBuilderClass = Class.forName(
                "android.media.AudioPlaybackCaptureConfiguration$Builder", true, loader
        );
        Object configBuilder = configBuilderClass.getConstructor(projectionClass).newInstance(projection);
        configBuilderClass.getMethod("addMatchingUsage", int.class).invoke(configBuilder, 14); // USAGE_GAME
        configBuilderClass.getMethod("addMatchingUsage", int.class).invoke(configBuilder, 1);  // USAGE_MEDIA
        Object captureConfig = configBuilderClass.getMethod("build").invoke(configBuilder);

        Class<?> audioFormatBuilderClass = Class.forName("android.media.AudioFormat$Builder", true, loader);
        Object formatBuilder = audioFormatBuilderClass.getConstructor().newInstance();
        formatBuilder = audioFormatBuilderClass.getMethod("setEncoding", int.class).invoke(formatBuilder, 2);
        formatBuilder = audioFormatBuilderClass.getMethod("setSampleRate", int.class).invoke(formatBuilder, 48000);
        formatBuilder = audioFormatBuilderClass.getMethod("setChannelMask", int.class).invoke(formatBuilder, 12);
        Object audioFormat = audioFormatBuilderClass.getMethod("build").invoke(formatBuilder);

        Class<?> audioRecordBuilderClass = Class.forName("android.media.AudioRecord$Builder", true, loader);
        Object recordBuilder = audioRecordBuilderClass.getConstructor().newInstance();
        recordBuilder = audioRecordBuilderClass.getMethod("setAudioFormat", Class.forName("android.media.AudioFormat", true, loader))
                .invoke(recordBuilder, audioFormat);
        recordBuilder = audioRecordBuilderClass.getMethod("setAudioPlaybackCaptureConfig",
                Class.forName("android.media.AudioPlaybackCaptureConfiguration", true, loader))
                .invoke(recordBuilder, captureConfig);
        recordBuilder = audioRecordBuilderClass.getMethod("setBufferSizeInBytes", int.class)
                .invoke(recordBuilder, 8192);
        audioRecord = audioRecordBuilderClass.getMethod("build").invoke(recordBuilder);

        audioRecord.getClass().getMethod("startRecording").invoke(audioRecord);
        int state = (Integer) audioRecord.getClass().getMethod("getRecordingState").invoke(audioRecord);
        if (state != 3) {
            throw new IllegalStateException("Android playback AudioRecord did not enter recording state");
        }

        running = true;
        AndroidMicrophone.setWebRtcAecActive(true);
        apm.enableEchoCancellation(true);
        captureThread = new Thread(this::captureLoop, "VoiceChat-WebRTC-Render");
        captureThread.setDaemon(true);
        captureThread.start();
        Voicechat.LOGGER.info("Android playback capture started; WebRTC AEC3 render reference is active");
    }

    private void captureLoop() {
        short[] stereo = new short[960];
        short[] mono = new short[480];
        Method read;
        try {
            read = audioRecord.getClass().getMethod("read", short[].class, int.class, int.class, int.class);
        } catch (Throwable e) {
            Voicechat.LOGGER.warn("Android playback AudioRecord read method is unavailable", unwrap(e));
            stop();
            return;
        }

        while (running) {
            try {
                int offset = 0;
                while (running && offset < stereo.length) {
                    int count = (Integer) read.invoke(audioRecord, stereo, offset, stereo.length - offset, 0);
                    if (count <= 0) {
                        throw new IllegalStateException("Playback AudioRecord returned " + count);
                    }
                    offset += count;
                }
                if (!running) {
                    break;
                }
                for (int i = 0; i < mono.length; i++) {
                    mono[i] = (short) (((int) stereo[i * 2] + (int) stereo[i * 2 + 1]) / 2);
                }
                if (!apm.processRender(mono)) {
                    throw new IllegalStateException("WebRTC APM rejected the render reference frame");
                }
            } catch (Throwable e) {
                if (running) {
                    Voicechat.LOGGER.warn("Android playback capture stopped unexpectedly", unwrap(e));
                }
                stop();
                break;
            }
        }
    }

    static synchronized void stop(AndroidWebRtcApm apm) {
        AndroidPlaybackCapture capture = active;
        if (capture != null && capture.apm == apm) {
            capture.stop();
        }
    }

    private synchronized void stop() {
        running = false;
        apm.enableEchoCancellation(false);
        AndroidMicrophone.setWebRtcAecActive(false);

        Object record = audioRecord;
        audioRecord = null;
        if (record != null) {
            try {
                record.getClass().getMethod("stop").invoke(record);
            } catch (Throwable ignored) {
            }
            try {
                record.getClass().getMethod("release").invoke(record);
            } catch (Throwable ignored) {
            }
        }

        Object mediaProjection = projection;
        projection = null;
        if (mediaProjection != null) {
            try {
                mediaProjection.getClass().getMethod("stop").invoke(mediaProjection);
            } catch (Throwable ignored) {
            }
        }

        Object activityResultLauncher = launcher;
        launcher = null;
        if (activityResultLauncher != null) {
            try {
                Class<?> launcherClass = Class.forName(
                        "androidx.activity.result.ActivityResultLauncher", true,
                        AndroidPlaybackCapture.class.getClassLoader()
                );
                launcherClass.getMethod("unregister").invoke(activityResultLauncher);
            } catch (Throwable ignored) {
            }
        }

        Thread thread = captureThread;
        captureThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
        if (active == this) {
            active = null;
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
