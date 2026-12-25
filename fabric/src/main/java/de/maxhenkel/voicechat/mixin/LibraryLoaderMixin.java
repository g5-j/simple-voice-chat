package de.maxhenkel.voicechat.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.util.Locale;

@Mixin(targets = {
        "de.maxhenkel.lame4j.LibraryLoader",
        "de.maxhenkel.opus4j.LibraryLoader",
        "de.maxhenkel.rnnoise4j.LibraryLoader",
        "de.maxhenkel.speex4j.LibraryLoader"
})
public class LibraryLoaderMixin {

    @Inject(method = "getResource", at = @At("HEAD"), cancellable = true, remap = false)
    private static void voicechat$redirectAndroidArm64(String path, CallbackInfoReturnable<InputStream> cir) {
        if (path == null || !path.startsWith("natives/linux-aarch64/") || !isAndroidRuntime()) {
            return;
        }

        String androidPath = path.replaceFirst("^natives/linux-aarch64/", "natives/android-aarch64/");
        InputStream resource = LibraryLoaderMixin.class.getClassLoader().getResourceAsStream(androidPath);
        if (resource != null) {
            cir.setReturnValue(resource);
        }
    }

    @Unique
    private static boolean isAndroidRuntime() {
        String runtimeName = System.getProperty("java.runtime.name", "").toLowerCase(Locale.ROOT);
        String vmName = System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT);

        if (runtimeName.contains("android") || vmName.contains("dalvik") || vmName.contains("art")) {
            return true;
        }

        try {
            Class.forName("android.os.Build", false, LibraryLoaderMixin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
}
