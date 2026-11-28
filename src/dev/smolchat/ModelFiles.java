package dev.smolchat;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.function.IntConsumer;

final class ModelFiles {
    static final Spec CHAT = new Spec("smollm2-360m-q4.gguf", 270590880,
        "2fa3f013dcdd7b99f9b237717fa0b12d75bbb89984cc1274be1471a465bac9c2");
    static final Spec VISION = new Spec("smolvlm-256m-q5_1.gguf", 133006528,
        "ec96459e92a200067f0498ae8deaf1e208134e2b6b01b3f6c2ab998e4c5c3955");
    static final Spec PROJECTOR = new Spec("smolvlm-projector-q8.gguf", 103769856,
        "7e943f7c53f0382a6fc41b6ee0c2def63ba4fded9ab8ed039cc9e2ab905e0edd");

    static final class Spec {
        final String name, sha;
        final long size;

        Spec(String name, long size, String sha) {
            this.name = name;
            this.size = size;
            this.sha = sha;
        }

        File installed(Context context) {
            return new File(context.getFilesDir(), sha.substring(0, 12) + "-" + name);
        }
    }

    static File prepare(Context context, Spec spec, IntConsumer progress) throws IOException {
        File directory = context.getFilesDir();
        File installed = spec.installed(context);
        File temp = new File(directory, spec.name + ".part");
        if (temp.exists() && !temp.delete()) throw new IOException("Could not clear interrupted model setup.");
        if (installed.length() == spec.size) return installed;
        if (directory.getUsableSpace() < spec.size + 16_000_000L) {
            throw new IOException("Free up more internal storage, then try again.");
        }

        try (InputStream input = context.getAssets().open("models/" + spec.name);
             FileOutputStream output = new FileOutputStream(temp)) {
            copyVerified(input, output, spec, progress);
        } catch (IOException error) {
            temp.delete();
            throw error;
        }
        if (!temp.renameTo(installed)) {
            temp.delete();
            throw new IOException("Could not save the bundled model.");
        }
        File[] stale = directory.listFiles((parent, name) -> name.endsWith("-" + spec.name) && !name.equals(installed.getName()));
        if (stale != null) for (File previous : stale) previous.delete();
        return installed;
    }

    static void copyVerified(InputStream input, FileOutputStream output, Spec spec, IntConsumer progress) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("Could not verify the model.", error);
        }
        byte[] buffer = new byte[65536];
        int lastPercent = -1;
        long count = 0;
        int size;
        while ((size = input.read(buffer)) != -1) {
            count += size;
            if (count > spec.size) throw new IOException("The bundled model has an unexpected size.");
            output.write(buffer, 0, size);
            digest.update(buffer, 0, size);
            int percent = (int)(100 * count / spec.size);
            if (percent != lastPercent) {
                progress.accept(percent);
                lastPercent = percent;
            }
        }
        StringBuilder hash = new StringBuilder();
        for (byte value : digest.digest()) hash.append(String.format(Locale.ROOT, "%02x", value & 255));
        if (count != spec.size || !spec.sha.contentEquals(hash)) throw new IOException("The bundled model did not pass verification.");
        output.getFD().sync();
    }

    private ModelFiles() {}
}
